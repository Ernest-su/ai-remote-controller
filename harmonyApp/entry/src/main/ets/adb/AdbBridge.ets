import native from 'libentry.so'
import { WirelessDiscovery, WirelessEndpoint } from './WirelessDiscovery'
import { common } from '@kit.AbilityKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { util } from '@kit.ArkTS'
import { AdbIdentity } from './AdbIdentity'
import { TcpAdbClient } from './TcpAdbClient'
import { http } from '@kit.NetworkKit'

interface Endpoint {
  host: string
  port?: number
  wireless?: boolean
  guid?: string
}

const MIRROR_IDLE_TIMEOUT_MS = 24 * 60 * 60 * 1000
const MIRROR_INPUT_RELEASE_TIMEOUT_MS = 150

export interface MirrorRequest extends Endpoint {
  serverPath: string
  launchCommand: string
  adbService: string
}

interface WirelessRequest {
  host?: string
  pairPort?: number
  connectionPort?: number
  code?: string
}

interface PairedTarget {
  host: string
  port: number
  guid: string
}

interface ImeAsset {
  abi: string
  file: string
  size: number
  sha256: string
}

interface Push {
  path: string
  asset?: string
  digest?: string
  size?: number
  url?: string
  text?: string
}

export class AdbBridge {
  private client?: TcpAdbClient
  private identity?: Promise<AdbIdentity>
  private wireless: WirelessDiscovery
  private pairingHandle?: number
  private generation: number = 0
  private runtimeDownload?: http.HttpRequest
  private context: common.UIAbilityContext
  private mirrorControl?: TcpAdbClient
  private mirrorWrite?: (data: Uint8Array) => Promise<void>
  private mirrorTouches: Uint8Array[] = []
  private mirrorPointers: Map<string, Uint8Array> = new Map()
  private mirrorFinishingInput: boolean = false
  private mirrorWriting: boolean = false
  private mirrorVideo?: TcpAdbClient
  private mirrorServer?: TcpAdbClient
  private mirrorDiscovery: WirelessDiscovery
  private mirrorGeneration: number = 0

  constructor(context: common.UIAbilityContext) {
    this.context = context
    this.wireless = new WirelessDiscovery(context)
    this.mirrorDiscovery = new WirelessDiscovery(context)
  }

  private async resolvePort(endpoint: Endpoint, discovery: WirelessDiscovery, report: (text: string) => void): Promise<number> {
    const guid = endpoint.guid?.toLowerCase()
    if (endpoint.wireless && guid) {
      report('正在按已保存的设备标识发现无线调试端口')
      const discovered = await discovery.find('_adb-tls-connect._tcp',
        (name: string) => name.toLowerCase().includes(guid), 3500, endpoint.host).catch(() => undefined)
      if (discovered) return discovered.port
    }
    const port = endpoint.port
    if (!port) throw new Error(endpoint.wireless ? '未发现已配对设备的无线调试端口' : 'ADB 端口无效')
    return port
  }

  async mirror(request: MirrorRequest, consume: (chunk: Uint8Array) => Promise<void>,
    report: (text: string) => void): Promise<void> {
    if (this.mirrorServer) throw new Error('已有镜像连接')
    if (!/^\/data\/local\/tmp\/airc-scrcpy-[A-Za-z0-9-]+\.jar$/.test(request.serverPath) ||
      !/^localabstract:scrcpy_[a-f0-9]{8}$/.test(request.adbService) ||
      !request.launchCommand.startsWith('CLASSPATH=' + request.serverPath + ' ') ||
      !request.launchCommand.endsWith(' clipboard_autosync=false')) {
      throw new Error('镜像会话参数无效')
    }
    const server = new TcpAdbClient()
    const video = new TcpAdbClient()
    const control = new TcpAdbClient()
    this.mirrorControl = control
    this.mirrorServer = server
    this.mirrorVideo = video
    const generation = this.mirrorGeneration
    let uploaded = false
    let port = 0
    const connect = async (client: TcpAdbClient): Promise<void> => {
      if (request.wireless) {
        const identity = await this.getIdentity()
        if ((client === server || client === video || client === control) && generation !== this.mirrorGeneration) {
          throw new Error('已取消镜像连接')
        }
        await client.connectWireless(request.host, port, identity.privateKey())
        return
      }
      await client.connect(request.host, port, () => this.getIdentity(),
        () => report('请在电视上确认鸿蒙 App 的 ADB 授权'))
    }
    try {
      port = await this.resolvePort(request, this.mirrorDiscovery, report)
      if (generation !== this.mirrorGeneration) throw new Error('已取消镜像连接')
      await connect(server)
      await connect(video)
      await connect(control)
      const bytes = await this.context.resourceManager.getRawFileContent('runtime/scrcpy-server-v4.0')
      uploaded = true
      await server.push(request.serverPath, bytes)
      const serverStream = server.readStream('shell:' + request.launchCommand, async (_: Uint8Array): Promise<void> => {},
        undefined, 1, MIRROR_IDLE_TIMEOUT_MS)
      try {
        await Promise.race([
          video.readStream(request.adbService, consume, undefined, 40, MIRROR_IDLE_TIMEOUT_MS, async (): Promise<void> => {
            const write = await control.openWriter(request.adbService)
            if (generation === this.mirrorGeneration) this.mirrorWrite = write
          }),
          serverStream.then((): void => { throw new Error('电视镜像服务已退出') }),
        ])
      } finally {
        this.stopMirror()
        await serverStream.catch(() => {})
      }
    } finally {
      this.stopMirror()
      if (uploaded) {
        const cleanup = new TcpAdbClient()
        try {
          await connect(cleanup)
          await cleanup.shell('rm -f -- ' + request.serverPath)
        } catch (_) {
          // The target may have disconnected before cleanup.
        } finally {
          cleanup.close()
        }
      }
      this.mirrorServer = undefined
      this.mirrorVideo = undefined
      this.mirrorControl = undefined
    }
  }

  mirrorTouch(packet: Uint8Array): void {
    if (packet.length !== 32 || packet[0] !== 2 || !this.mirrorWrite || this.mirrorFinishingInput) return
    if (this.mirrorTouches.length >= 32 && packet[1] === 2) return
    if (this.mirrorTouches.length >= 128) {
      this.stopMirror()
      return
    }
    const pointer = packet.slice(2, 10).join(',')
    const action = packet[1]
    if (action === 0 || (action === 2 && this.mirrorPointers.has(pointer))) {
      this.mirrorPointers.set(pointer, packet)
    } else if (action === 1) {
      this.mirrorPointers.delete(pointer)
    }
    this.mirrorTouches.push(packet)
    this.startMirrorTouchWriter()
  }

  private startMirrorTouchWriter(): void {
    if (!this.mirrorWriting) {
      this.mirrorWriting = true
      this.flushMirrorTouches(this.mirrorGeneration).catch(() => this.stopMirror())
    }
  }

  async finishMirrorInput(): Promise<void> {
    if (!this.mirrorWrite || this.mirrorFinishingInput) return
    this.mirrorFinishingInput = true
    const generation = this.mirrorGeneration
    this.mirrorTouches = this.mirrorTouches.filter((packet: Uint8Array): boolean => packet[1] !== 2)
    this.mirrorPointers.forEach((packet: Uint8Array): void => {
      const release = packet.slice()
      release[1] = 1
      release[22] = 0
      release[23] = 0
      this.mirrorTouches.push(release)
    })
    this.mirrorPointers.clear()
    if (this.mirrorTouches.length > 0) this.startMirrorTouchWriter()
    const deadline = Date.now() + MIRROR_INPUT_RELEASE_TIMEOUT_MS
    while (generation === this.mirrorGeneration && this.mirrorWriting && Date.now() < deadline) {
      await new Promise<void>((resolve): void => { setTimeout(resolve, 10) })
    }
  }

  private async flushMirrorTouches(generation: number): Promise<void> {
    try {
      while (generation === this.mirrorGeneration && this.mirrorTouches.length > 0) {
        const packet = this.mirrorTouches.shift()
        if (packet && this.mirrorWrite) await this.mirrorWrite(packet)
      }
    } catch (error) {
      if (generation === this.mirrorGeneration) throw new Error((error as Error).message)
    } finally {
      if (generation === this.mirrorGeneration) this.mirrorWriting = false
    }
  }

  stopMirror(): void {
    this.mirrorGeneration++
    this.mirrorDiscovery.cancel()
    this.mirrorWrite = undefined
    this.mirrorTouches = []
    this.mirrorPointers.clear()
    this.mirrorFinishingInput = false
    this.mirrorWriting = false
    this.mirrorControl?.close()
    this.mirrorVideo?.close()
    this.mirrorServer?.close()
  }

  async handle(kind: string, data: string, progress: (text: string) => void): Promise<string> {
    if (kind === 'adb-close') {
      this.close()
      return ''
    }
    if (kind === 'adb-manifest') {
      const raw = await this.context.resourceManager.getRawFileContent('runtime/manifest.json')
      return util.TextDecoder.create('utf-8').decodeToString(raw)
    }
    if (kind === 'adb-wireless-code' || kind === 'adb-wireless-qr') {
      return this.pairWireless(kind === 'adb-wireless-qr', JSON.parse(data) as WirelessRequest, progress)
    }
    if (kind === 'adb-connect') {
      this.close()
      const endpoint = JSON.parse(data) as Endpoint
      const client = new TcpAdbClient()
      this.client = client
      try {
        const port = await this.resolvePort(endpoint, this.wireless, progress)
        if (this.client !== client) throw new Error('已取消 ADB 连接')
        if (endpoint.wireless) {
          const identity = await this.getIdentity()
          if (this.client !== client) throw new Error('已取消 ADB 连接')
          await client.connectWireless(endpoint.host, port, identity.privateKey())
        } else {
          await client.connect(endpoint.host, port, () => this.getIdentity(),
            () => progress('请在电视上确认鸿蒙 App 的 ADB 授权'))
        }
        return String(port)
      } catch (error) {
        if (this.client === client) {
          this.close()
        }
        throw new Error((error as Error).message || '连接 ADB 失败')
      }
    }

    if (kind === 'adb-ime-info') {
      const file = 'airc-input-method.apk'
      const bytes = await this.context.resourceManager.getRawFileContent('runtime/' + file)
      const digest = cryptoFramework.createMd('SHA256')
      await digest.update({ data: bytes })
      const sha256 = Array.from((await digest.digest()).data).map((value: number) => value.toString(16).padStart(2, '0')).join('')
      const asset: ImeAsset = { abi: 'apk', file, size: bytes.length, sha256 }
      return JSON.stringify(asset)
    }

    const client = this.client
    if (!client) {
      throw new Error('ADB 未连接')
    }
    if (kind === 'adb-shell') {
      return client.shell(data)
    }
    if (kind === 'adb-push') {
      const push = JSON.parse(data) as Push
      let bytes: Uint8Array
      if (push.asset) {
        if (!/^[a-zA-Z0-9_-][a-zA-Z0-9_.-]*$/.test(push.asset)) {
          throw new Error('设备端资产名称无效')
        }
        bytes = push.url === undefined
          ? await this.context.resourceManager.getRawFileContent('runtime/' + push.asset)
          : await this.downloadRuntime(push.url, push.size, progress)
        const digest = cryptoFramework.createMd('SHA256')
        await digest.update({ data: bytes })
        const hash = Array.from((await digest.digest()).data, (value: number) => value.toString(16).padStart(2, '0')).join('')
        if (bytes.length !== push.size || hash !== push.digest) {
          throw new Error('设备端二进制摘要校验失败')
        }
      } else {
        bytes = new util.TextEncoder().encodeInto(push.text ?? '')
      }
      await client.push(push.path, bytes)
      return ''
    }
    throw new Error('未知的 ADB 操作')
  }

  private async pairWireless(qr: boolean, request: WirelessRequest, report: (text: string) => void): Promise<string> {
    this.close()
    const generation = this.generation
    let endpoint: WirelessEndpoint
    let secret: string
    const current = (): void => {
      if (generation !== this.generation) throw new Error('已取消无线配对')
    }
    if (qr) {
      const name = 'studio-' + await this.wireless.secret(10)
      secret = await this.wireless.secret(16)
      current()
      report('WIFI:T:ADB;S:' + name + ';P:' + secret + ';;')
      endpoint = await this.wireless.find('_adb-tls-pairing._tcp', (service: string) => service === name, 180000)
    } else {
      if (!request.host || !request.pairPort || !request.code || !/^\d{6}$/.test(request.code)) {
        throw new Error('请输入电视地址、配对端口和六位配对码')
      }
      endpoint = { host: request.host, port: request.pairPort }
      secret = request.code
    }
    current()
    report('正在进行无线 ADB 配对')
    const identity = await this.getIdentity()
    current()
    const pairing = native.pairWireless(endpoint.host, endpoint.port, identity.privateKey(),
      new Uint8Array(identity.publicKey()).buffer, secret)
    secret = ''
    this.pairingHandle = pairing.handle
    let guid: string
    try {
      guid = await pairing.result
    } finally {
      if (this.pairingHandle === pairing.handle) this.pairingHandle = undefined
    }
    current()
    report('配对成功，正在连接无线调试端口')
    const connect = async (candidate: WirelessEndpoint): Promise<void> => {
      current()
      const client = new TcpAdbClient()
      this.client = client
      try {
        await client.connectWireless(candidate.host, candidate.port, identity.privateKey())
        current()
      } catch (error) {
        if (this.client === client) this.client = undefined
        client.close()
        throw error as Error
      }
    }
    const target: WirelessEndpoint = request.connectionPort ?
      { host: endpoint.host, port: request.connectionPort } :
      await this.wireless.find('_adb-tls-connect._tcp',
        (service: string) => service.toLowerCase().includes(guid.toLowerCase()), 20000, undefined, connect)
    if (request.connectionPort) await connect(target)
    current()
    const paired: PairedTarget = { host: target.host, port: target.port, guid: guid }
    return JSON.stringify(paired)
  }

  close(): void {
    this.generation++
    this.runtimeDownload?.destroy()
    this.runtimeDownload = undefined
    if (this.pairingHandle !== undefined) {
      native.cancelWirelessPairing(this.pairingHandle)
      this.pairingHandle = undefined
    }
    this.wireless.cancel()
    this.client?.close()
    this.client = undefined
  }

  private async downloadRuntime(url: string, size: number | undefined, report: (text: string) => void): Promise<Uint8Array> {
    if (!/^https:\/\/[a-zA-Z0-9.-]+(?::[0-9]+)?\/[^\s#\\]*$/.test(url) ||
      size === undefined || !Number.isSafeInteger(size) || size < 1 || size > 128 * 1024 * 1024) {
      throw new Error('在线资产地址或大小无效')
    }
    const bytes = new Uint8Array(size)
    const request = http.createHttp()
    this.runtimeDownload = request
    let count = 0
    let last = 0
    let rejectDownload: ((error: Error) => void) | undefined
    const failed = new Promise<number>((_resolve, reject) => {
      rejectDownload = (error: Error) => reject(error)
    })
    try {
      request.on('dataReceive', (chunk: ArrayBuffer) => {
        if (this.runtimeDownload !== request) return
        if (chunk.byteLength > bytes.length - count) {
          rejectDownload?.(new Error('在线资产下载超过发布清单大小'))
          return
        }
        bytes.set(new Uint8Array(chunk), count)
        count += chunk.byteLength
        if (Date.now() - last >= 200) {
          last = Date.now()
          report('下载设备端程序 ' + Math.floor(count * 100 / bytes.length) + '%')
        }
      })
      const status = await Promise.race([failed, request.requestInStream(url, {
        connectTimeout: 10000, readTimeout: 30000, usingCache: false,
      })])
      if (this.runtimeDownload !== request) throw new Error('已取消在线资产下载')
      if (status !== 200 || count !== bytes.length) throw new Error('在线资产下载失败或长度不符')
      report('正在核对下载摘要并推送设备端程序')
      return bytes
    } finally {
      if (this.runtimeDownload === request) {
        this.runtimeDownload = undefined
        request.destroy()
      }
    }
  }

  private async getIdentity(): Promise<AdbIdentity> {
    if (!this.identity) {
      this.identity = AdbIdentity.load(this.context.filesDir)
    }
    try {
      return await this.identity
    } catch (error) {
      this.identity = undefined
      throw new Error((error as Error).message || '无法读取 ADB 身份')
    }
  }
}
