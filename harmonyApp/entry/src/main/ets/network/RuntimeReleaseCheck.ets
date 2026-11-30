import { http } from '@kit.NetworkKit'
import { util } from '@kit.ArkTS'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { fileIo } from '@kit.CoreFileKit'
import { bundleManager } from '@kit.AbilityKit'

interface ReleaseSource {
  deviceId?: string
  manifestUrl: string
  publicKey: string
  manifestLimit: number
  signatureLimit: number
}

interface SignedManifest {
  manifest: string
  signature: string
}

interface ReleaseStorage {
  deviceId: string
  signed?: SignedManifest
}

interface VerifiedRelease {
  signed: SignedManifest
  appVersionCode: number
}

class ReleaseRequest {
  httpRequest?: http.HttpRequest
  cancelled: boolean = false

  cancel(): void {
    this.cancelled = true
    this.httpRequest?.destroy()
  }

  async download(url: string, limit: number): Promise<Uint8Array> {
    if (this.cancelled) throw new Error('已取消版本检查')
    const request = http.createHttp()
    this.httpRequest = request
    try {
      const response = await request.request(url, {
        expectDataType: http.HttpDataType.ARRAY_BUFFER,
        connectTimeout: 10000,
        readTimeout: 30000,
        maxLimit: limit,
        usingCache: false,
      })
      if (this.cancelled) throw new Error('已取消版本检查')
      if (response.responseCode !== 200) throw new Error('发布查询失败 HTTP ' + response.responseCode)
      if (!(response.result instanceof ArrayBuffer) || response.result.byteLength < 1 ||
        response.result.byteLength > limit) throw new Error('发布文件大小无效')
      return new Uint8Array(response.result)
    } finally {
      this.httpRequest = undefined
      if (!this.cancelled) request.destroy()
    }
  }
}

export class RuntimeReleaseCheck {
  private pending: Map<string, ReleaseRequest> = new Map()

  cancel(id: string): void {
    this.pending.get(id)?.cancel()
  }

  async check(id: string, payload: string): Promise<string> {
    const source = JSON.parse(payload) as ReleaseSource
    const operation = new ReleaseRequest()
    this.pending.set(id, operation)
    try {
      const manifest = await operation.download(source.manifestUrl, source.manifestLimit)
      const signature = await operation.download(source.manifestUrl + '.sig', source.signatureLimit)
      const base64 = new util.Base64Helper()
      const signed: SignedManifest = {
        manifest: base64.encodeToStringSync(manifest),
        signature: base64.encodeToStringSync(signature),
      }
      const result = await this.verify(source, signed)
      if (operation.cancelled) throw new Error('已取消版本检查')
      return result
    } finally {
      this.pending.delete(id)
    }
  }

  private filesDir: string

  constructor(filesDir: string) {
    this.filesDir = filesDir
  }

  private storagePath(deviceId: string): string {
    const data = new util.TextEncoder().encodeInto(deviceId)
    if (data.length < 1 || data.length > 256) throw new Error('目标设备标识无效')
    const digest = cryptoFramework.createMd('SHA256')
    digest.updateSync({ data: data })
    const key = Array.from(digest.digestSync().data, (byte: number) => byte.toString(16).padStart(2, '0')).join('')
    return this.filesDir + '/runtime-release-' + key
  }

  save(payload: string): void {
    const entry = JSON.parse(payload) as ReleaseStorage
    const path = this.storagePath(entry.deviceId)
    if (entry.signed === undefined) {
      if (fileIo.accessSync(path)) fileIo.unlinkSync(path)
      return
    }
    const encoded = JSON.stringify(entry.signed)
    if (encoded.length > 368640) throw new Error('发布清单过大')
    const temporary = path + '.next'
    try {
      const file = fileIo.openSync(temporary, fileIo.OpenMode.CREATE | fileIo.OpenMode.TRUNC | fileIo.OpenMode.WRITE_ONLY)
      try {
        if (fileIo.writeSync(file.fd, encoded) !== encoded.length) throw new Error('无法保存在线发布清单')
        fileIo.fsyncSync(file.fd)
      } finally {
        fileIo.closeSync(file)
      }
      fileIo.renameSync(temporary, path)
    } finally {
      if (fileIo.accessSync(temporary)) fileIo.unlinkSync(temporary)
    }
  }

  async load(payload: string): Promise<string> {
    const source = JSON.parse(payload) as ReleaseSource
    const path = this.storagePath(source.deviceId ?? '')
    if (!fileIo.accessSync(path)) return ''
    if (fileIo.statSync(path).size > 368640) throw new Error('发布清单过大')
    const signed = JSON.parse(fileIo.readTextSync(path)) as SignedManifest
    return this.verify(source, signed)
  }

  private async verify(source: ReleaseSource, signed: SignedManifest): Promise<string> {
    const base64 = new util.Base64Helper()
    const manifest = base64.decodeSync(signed.manifest)
    const signature = base64.decodeSync(signed.signature)
    if (manifest.length < 1 || manifest.length > source.manifestLimit ||
      signature.length < 1 || signature.length > source.signatureLimit) throw new Error('发布文件大小无效')
    const key = await cryptoFramework.createAsyKeyGenerator('RSA3072|PRIMES_2')
      .convertKey({ data: base64.decodeSync(source.publicKey) }, null)
    const verifier = cryptoFramework.createVerify('RSA3072|PKCS1|SHA256')
    await verifier.init(key.pubKey)
    if (!await verifier.verify({ data: manifest }, { data: signature })) throw new Error('发布清单签名验证失败')
    const bundle = bundleManager.getBundleInfoForSelfSync(bundleManager.BundleFlag.GET_BUNDLE_INFO_DEFAULT)
    const result: VerifiedRelease = { signed: signed, appVersionCode: bundle.versionCode }
    return JSON.stringify(result)
  }

}
