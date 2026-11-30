import { huks } from '@kit.UniversalKeystoreKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { fileIo } from '@kit.CoreFileKit'
import { util } from '@kit.ArkTS'
import { BusinessError } from '@kit.BasicServicesKit'

const ALIAS = 'airc-model-profiles-v1'
const NONCE_SIZE = 12
const TAG_SIZE = 16
const LIMIT = 512 * 1024
const CHUNK = 8192

export class ModelProfileVault {
  private path: string

  constructor(directory: string) {
    this.path = directory + '/model-profiles-v1'
  }

  async read(): Promise<string> {
    if (!fileIo.accessSync(this.path)) return '{}'
    if (fileIo.statSync(this.path).size > (LIMIT + 64) * 2) throw new Error('配置文件过大')
    const base64 = new util.Base64Helper()
    const sealed = base64.decodeSync(fileIo.readTextSync(this.path))
    if (sealed.length <= NONCE_SIZE + TAG_SIZE || sealed.length > LIMIT + NONCE_SIZE + TAG_SIZE) {
      throw new Error('配置文件格式无效')
    }
    const nonce = sealed.slice(0, NONCE_SIZE)
    const tag = sealed.slice(sealed.length - TAG_SIZE)
    const decoded = await this.transform(sealed.slice(NONCE_SIZE, sealed.length - TAG_SIZE), nonce, tag)
    return util.TextDecoder.create('utf-8', { fatal: true }).decodeToString(decoded)
  }

  async write(value: string): Promise<void> {
    const clear = new util.TextEncoder().encodeInto(value)
    if (clear.length > LIMIT) throw new Error('配置容量已满')
    const exists = await huks.isKeyItemExist(ALIAS, { properties: [] }).catch((error: BusinessError) => {
      if (error.code === huks.HuksExceptionErrCode.HUKS_ERR_CODE_ITEM_NOT_EXIST) return false
      throw new Error('无法检查配置密钥')
    })
    if (!exists) {
      if (fileIo.accessSync(this.path)) throw new Error('无法读取原配置密钥')
      await huks.generateKeyItem(ALIAS, { properties: [
        { tag: huks.HuksTag.HUKS_TAG_ALGORITHM, value: huks.HuksKeyAlg.HUKS_ALG_AES },
        { tag: huks.HuksTag.HUKS_TAG_KEY_SIZE, value: huks.HuksKeySize.HUKS_AES_KEY_SIZE_256 },
        { tag: huks.HuksTag.HUKS_TAG_PURPOSE, value: huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_ENCRYPT |
          huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_DECRYPT },
      ] })
    }
    const nonce = cryptoFramework.createRandom().generateRandomSync(NONCE_SIZE).data
    const ciphertext = await this.transform(clear, nonce)
    if (ciphertext.length !== clear.length + TAG_SIZE) throw new Error('加密配置长度无效')
    const envelope = new Uint8Array(nonce.length + ciphertext.length)
    envelope.set(nonce)
    envelope.set(ciphertext, nonce.length)
    const encoded = new util.Base64Helper().encodeToStringSync(envelope)
    const file = fileIo.openSync(this.path + '.next',
      fileIo.OpenMode.CREATE | fileIo.OpenMode.TRUNC | fileIo.OpenMode.WRITE_ONLY)
    try {
      if (fileIo.writeSync(file.fd, encoded) !== encoded.length) throw new Error('配置写入未完成')
      fileIo.fsyncSync(file.fd)
    } finally {
      fileIo.closeSync(file)
    }
    fileIo.renameSync(this.path + '.next', this.path)
  }

  private async transform(input: Uint8Array, nonce: Uint8Array, tag?: Uint8Array): Promise<Uint8Array> {
    const properties: huks.HuksParam[] = [
      { tag: huks.HuksTag.HUKS_TAG_ALGORITHM, value: huks.HuksKeyAlg.HUKS_ALG_AES },
      { tag: huks.HuksTag.HUKS_TAG_KEY_SIZE, value: huks.HuksKeySize.HUKS_AES_KEY_SIZE_256 },
      { tag: huks.HuksTag.HUKS_TAG_PURPOSE, value: tag ?
        huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_DECRYPT : huks.HuksKeyPurpose.HUKS_KEY_PURPOSE_ENCRYPT },
      { tag: huks.HuksTag.HUKS_TAG_PADDING, value: huks.HuksKeyPadding.HUKS_PADDING_NONE },
      { tag: huks.HuksTag.HUKS_TAG_BLOCK_MODE, value: huks.HuksCipherMode.HUKS_MODE_GCM },
      { tag: huks.HuksTag.HUKS_TAG_NONCE, value: nonce },
      { tag: huks.HuksTag.HUKS_TAG_ASSOCIATED_DATA, value: new util.TextEncoder().encodeInto(ALIAS) },
    ]
    if (tag) properties.push({ tag: huks.HuksTag.HUKS_TAG_AE_TAG, value: tag })
    const session = await huks.initSession(ALIAS, { properties })
    const parts: Uint8Array[] = []
    let offset = 0
    try {
      while (input.length - offset > CHUNK) {
        const result = await huks.updateSession(session.handle, { properties, inData: input.slice(offset, offset + CHUNK) })
        if (result.outData) parts.push(result.outData)
        offset += CHUNK
      }
      const result = await huks.finishSession(session.handle, { properties, inData: input.slice(offset) })
      if (result.outData) parts.push(result.outData)
    } catch (_) {
      await huks.abortSession(session.handle, { properties: [] }).catch(() => {})
      throw new Error('配置加解密失败')
    }
    const output = new Uint8Array(parts.reduce((size: number, part: Uint8Array) => size + part.length, 0))
    offset = 0
    for (const part of parts) {
      output.set(part, offset)
      offset += part.length
    }
    return output
  }
}
