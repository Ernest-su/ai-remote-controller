import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { fileIo } from '@kit.CoreFileKit'
import { util } from '@kit.ArkTS'

// adbd uses a little-endian RSA public-key record and signs a prehashed SHA-1 token.
export class AdbIdentity {
  private pair: cryptoFramework.KeyPair
  private constructor(pair: cryptoFramework.KeyPair) {
    this.pair = pair
  }

  static async load(directory: string): Promise<AdbIdentity> {
    const generator = cryptoFramework.createAsyKeyGenerator('RSA2048|PRIMES_2')
    const base64 = new util.Base64Helper()
    const path = directory + '/adb-identity'
    if (fileIo.accessSync(path)) {
      const records = fileIo.readTextSync(path).trim().split('\n')
      if (records.length !== 2) {
        throw new Error('ADB 身份文件无效')
      }
      return new AdbIdentity(await generator.convertKey(
        { data: base64.decodeSync(records[0]) }, { data: base64.decodeSync(records[1]) }))
    }

    const pair = await generator.generateKeyPair()
    const file = fileIo.openSync(path + '.next', fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.CREATE |
      fileIo.OpenMode.TRUNC)
    try {
      fileIo.writeSync(file.fd, base64.encodeToStringSync(pair.pubKey.getEncoded().data) + '\n' +
        base64.encodeToStringSync(pair.priKey.getEncoded().data) + '\n')
      fileIo.fsyncSync(file.fd)
    } finally {
      fileIo.closeSync(file)
    }
    fileIo.renameSync(path + '.next', path)
    return new AdbIdentity(pair)
  }

  privateKey(): ArrayBuffer {
    return new Uint8Array(this.pair.priKey.getEncoded().data).buffer
  }

  async sign(token: Uint8Array): Promise<Uint8Array> {
    if (token.length !== 20) {
      throw new Error('ADB 授权挑战长度无效')
    }
    const signer = cryptoFramework.createSign('RSA2048|PKCS1|SHA1|OnlySign')
    await signer.init(this.pair.priKey)
    return (await signer.sign({ data: token })).data
  }

  publicKey(): Uint8Array {
    const key = this.pair.pubKey
    const modulus = BigInt(key.getAsyKeySpec(cryptoFramework.AsyKeySpecItem.RSA_N_BN))
    const exponent = Number(key.getAsyKeySpec(cryptoFramework.AsyKeySpecItem.RSA_PK_BN))
    const mask = 0xffffffffn
    const low = modulus & mask
    let inverse = 1n
    for (let index = 0; index < 5; index++) {
      inverse = (inverse * (2n - low * inverse)) & mask
    }
    const record = new Uint8Array(524)
    const view = new DataView(record.buffer)
    view.setUint32(0, 64, true)
    view.setUint32(4, Number((-inverse) & mask), true)
    this.putWords(view, 8, modulus)
    this.putWords(view, 264, (1n << 4096n) % modulus)
    view.setUint32(520, exponent, true)
    return new util.TextEncoder().encodeInto(new util.Base64Helper().encodeToStringSync(record) + ' airc@harmony\u0000')
  }

  private putWords(view: DataView, offset: number, value: bigint): void {
    for (let index = 0; index < 64; index++) {
      view.setUint32(offset + index * 4, Number(value & 0xffffffffn), true)
      value >>= 32n
    }
  }
}
