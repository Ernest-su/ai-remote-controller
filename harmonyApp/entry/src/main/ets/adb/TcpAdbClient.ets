import native from 'libentry.so'
import { connection, socket } from '@kit.NetworkKit'
import { util } from '@kit.ArkTS'
import { AdbIdentity } from './AdbIdentity'

const CNXN = 0x4e584e43
const AUTH = 0x48545541
const OPEN = 0x4e45504f
const OKAY = 0x59414b4f
const CLSE = 0x45534c43
const WRTE = 0x45545257
const HEADER = 24
const MAX_DATA = 256 * 1024
const IO_TIMEOUT = 15000

class Packet {
  command: number
  local: number
  remote: number
  data: Uint8Array

  constructor(command: number, local: number, remote: number, data: Uint8Array = new Uint8Array(0)) {
    this.command = command
    this.local = local
    this.remote = remote
    this.data = data
  }
}

export interface AdbProbeResult {
  host: string
  port: number
  model?: string
  product?: string
  device?: string
}

export class TcpAdbClient {
  private tcp = socket.constructTCPSocketInstance()
  private input = new Uint8Array(0)
  private wake?: () => void
  private failed?: Error
  private nextStream = 1
  private lastClosed = 0
  private wirelessHandle?: number
  private maxData = 4096
  private encoder = new util.TextEncoder()

  private async openTcp(host: string, port: number, timeout: number): Promise<void> {
    const address = /^\d+(\.\d+){3}$/.test(host) ? host :
      (await connection.getAddressesByName(host)).find(candidate => candidate.family === 1)?.address
    this.checkTcpOpen()
    if (!address) throw new Error('主机名没有可用的 IPv4 地址')
    this.tcp.on('message', (message) => {
      const bytes = new Uint8Array(message.message)
      if (this.input.length + bytes.length > 4 * MAX_DATA) {
        this.fail(new Error('ADB 接收缓冲区超出限制'))
        return
      }
      const buffer = new Uint8Array(this.input.length + bytes.length)
      buffer.set(this.input)
      buffer.set(bytes, this.input.length)
      this.input = buffer
      this.wake?.()
    })
    this.tcp.on('error', (error) => this.fail(new Error('ADB 连接错误（' + error.code + '）')))
    this.tcp.on('close', () => this.fail(new Error('ADB 连接已断开')))
    await this.tcp.bind({ address: '0.0.0.0', port: 0, family: 1 })
    this.checkTcpOpen()
    await this.tcp.connect({ address: { address: address, port: port, family: 1 }, timeout: timeout })
    this.checkTcpOpen()
  }

  private checkTcpOpen(): void {
    if (this.failed) throw new Error(this.failed.message)
  }

  async probe(host: string, port: number): Promise<AdbProbeResult | undefined> {
    await this.openTcp(host, port, 450)
    await this.send(new Packet(CNXN, 0x01000000, 4096, this.encoder.encodeInto('host::\u0000')))
    const packet = await this.receive(Date.now() + 450)
    if (packet.command === AUTH && packet.local === 1 && packet.data.length === 20) {
      return { host: host, port: port }
    }
    if (packet.command !== CNXN || packet.remote <= 0 || packet.local < 0x01000000 || packet.data.length > 4096) return undefined
    const banner = util.TextDecoder.create('utf-8').decodeToString(packet.data).split('\u0000')[0]
    if (!banner.startsWith('device::')) return undefined
    const result: AdbProbeResult = { host: host, port: port }
    for (const item of banner.slice(8).split(';')) {
      const separator = item.indexOf('=')
      if (separator < 0) continue
      const value = item.slice(separator + 1).replace(/[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2060-\u206f]/g, '').trim().slice(0, 80)
      if (!value || value.toLowerCase() === 'unknown') continue
      const name = item.slice(0, separator)
      if (name === 'ro.product.model') result.model = value
      else if (name === 'ro.product.name') result.product = value
      else if (name === 'ro.product.device') result.device = value
    }
    return result
  }

  async connect(host: string, port: number, identity: () => Promise<AdbIdentity>, awaiting: () => void): Promise<void> {
    await this.openTcp(host, port, 5000)
    await this.send(new Packet(CNXN, 0x01000001, MAX_DATA, this.encoder.encodeInto('host::\u0000')))

    let signatures = 0
    const deadline = Date.now() + 60000
    while (true) {
      const packet = await this.receive(deadline)
      if (packet.command === CNXN && packet.remote >= 4096) {
        this.maxData = Math.min(MAX_DATA, packet.remote)
        return
      }
      if (packet.command !== AUTH || packet.local !== 1 || packet.data.length !== 20 || signatures >= 2) {
        throw new Error('目标没有接受 TCP ADB 授权')
      }
      if (signatures++ === 0) {
        await this.send(new Packet(AUTH, 2, 0, await (await identity()).sign(packet.data)))
      } else {
        awaiting()
        await this.send(new Packet(AUTH, 3, 0, (await identity()).publicKey()))
      }
    }
  }

  async connectWireless(host: string, port: number, key: ArrayBuffer): Promise<void> {
    const connection = await native.connectWireless(host, port, key)
    if (this.failed) {
      native.closeWireless(connection.handle)
      throw this.failed
    }
    this.wirelessHandle = connection.handle
    this.maxData = connection.maxData
  }

  async shell(command: string): Promise<string> {
    const decoder = util.TextDecoder.create('utf-8', { ignoreBOM: true })
    let output = ''
    await this.readStream('shell:' + command, async (chunk: Uint8Array): Promise<void> => {
      if (output.length + chunk.length > MAX_DATA) {
        throw new Error('ADB shell 响应超出限制')
      }
      output += decoder.decodeToString(chunk, { stream: true })
    }, 85000)
    return output + decoder.decodeToString(new Uint8Array(0))
  }

  // A streaming service uses one dedicated client until it closes. Consumers
  // finish processing each packet before the next ADB write is acknowledged.
  async readStream(service: string, consume: (chunk: Uint8Array) => Promise<void>, durationMs?: number,
    openAttempts: number = 1, idleTimeoutMs: number = IO_TIMEOUT, opened?: () => Promise<void>): Promise<void> {
    let local = 0
    let remote = 0
    for (let attempt = 0; attempt < openAttempts; attempt++) {
      local = this.nextStream++
      try {
        remote = await this.open(local, service)
        break
      } catch (error) {
        if (this.failed || attempt + 1 === openAttempts) throw new Error((error as Error).message)
        await new Promise<void>((resolve) => setTimeout(resolve, 100))
      }
    }
    if (!remote) throw new Error('无法开启 ADB 流')
    if (opened) await opened()
    const deadline = durationMs === undefined ? undefined : Date.now() + durationMs
    while (true) {
      const packet = await this.receive(deadline ?? Date.now() + idleTimeoutMs, idleTimeoutMs)
      this.checkStream(packet, local, remote)
      if (packet.command === CLSE) {
        this.lastClosed = local
        await this.send(new Packet(CLSE, local, remote))
        return
      }
      if (packet.command !== WRTE) {
        throw new Error('ADB 流响应无效')
      }
      await consume(packet.data)
      await this.send(new Packet(OKAY, local, remote))
    }
  }

  async openWriter(service: string): Promise<(data: Uint8Array) => Promise<void>> {
    const local = this.nextStream++
    const remote = await this.open(local, service)
    return async (data: Uint8Array): Promise<void> => {
      await this.send(new Packet(WRTE, local, remote, data))
      while (true) {
        const reply = await this.receive()
        this.checkStream(reply, local, remote)
        if (reply.command === OKAY) return
        if (reply.command !== WRTE) throw new Error('镜像控制通道已关闭')
        // Acknowledge unsolicited device messages while waiting for the write.
        await this.send(new Packet(OKAY, local, remote))
      }
    }
  }

  async push(path: string, file: Uint8Array): Promise<void> {
    const local = this.nextStream++
    const remote = await this.open(local, 'sync:')
    const destination = this.encoder.encodeInto(path + ',33216')
    await this.writeSync(local, remote, 0x444e4553, destination, destination.length)
    let offset = 0
    while (offset < file.length) {
      const end = Math.min(offset + this.maxData - 8, offset + 65536, file.length)
      await this.writeSync(local, remote, 0x41544144, file.subarray(offset, end), end - offset)
      offset = end
    }
    await this.writeSync(local, remote, 0x454e4f44, new Uint8Array(0), Math.floor(Date.now() / 1000))
    const response = await this.receive()
    this.checkStream(response, local, remote)
    if (response.command !== WRTE || response.data.length < 8 ||
      new DataView(response.data.buffer, response.data.byteOffset).getUint32(0, true) !== 0x59414b4f) {
      throw new Error('ADB 文件推送失败')
    }
    await this.send(new Packet(OKAY, local, remote))
    await this.send(new Packet(CLSE, local, remote))
    const closed = await this.receive()
    this.checkStream(closed, local, remote)
    if (closed.command !== CLSE) {
      throw new Error('ADB 文件通道未关闭')
    }
    this.lastClosed = local
  }

  close(): void {
    this.fail(new Error('ADB 连接已关闭'))
    if (this.wirelessHandle !== undefined) {
      native.closeWireless(this.wirelessHandle)
      this.wirelessHandle = undefined
    }
    this.tcp.close().catch(() => {})
  }

  private fail(error: Error): void {
    this.failed = error
    this.wake?.()
  }

  private async open(local: number, service: string): Promise<number> {
    const request = this.encoder.encodeInto(service + '\u0000')
    if (request.length > this.maxData) {
      throw new Error('ADB 服务请求超出长度限制')
    }
    await this.send(new Packet(OPEN, local, 0, request))
    const response = await this.receive()
    if (response.command !== OKAY || response.remote !== local || response.local === 0) {
      throw new Error('目标拒绝打开 ADB 服务')
    }
    return response.local
  }

  private checkStream(packet: Packet, local: number, remote: number): void {
    if (packet.remote !== local || (packet.local !== remote && !(packet.local === 0 && packet.command === CLSE))) {
      throw new Error('ADB 通道标识不匹配')
    }
  }

  private async writeSync(local: number, remote: number, kind: number, data: Uint8Array, value: number): Promise<void> {
    const frame = new Uint8Array(8 + data.length)
    const view = new DataView(frame.buffer)
    view.setUint32(0, kind, true)
    view.setUint32(4, value, true)
    frame.set(data, 8)
    await this.send(new Packet(WRTE, local, remote, frame))
    const reply = await this.receive()
    this.checkStream(reply, local, remote)
    if (reply.command !== OKAY) {
      throw new Error('目标未确认 ADB 文件数据')
    }
  }

  private async send(packet: Packet): Promise<void> {
    if (this.failed) {
      throw this.failed
    }
    const frame = new Uint8Array(HEADER + packet.data.length)
    const header = new DataView(frame.buffer)
    header.setUint32(0, packet.command, true)
    header.setUint32(4, packet.local, true)
    header.setUint32(8, packet.remote, true)
    header.setUint32(12, packet.data.length, true)
    header.setUint32(16, this.checksum(packet.data), true)
    header.setUint32(20, packet.command ^ -1, true)
    frame.set(packet.data, HEADER)
    if (this.wirelessHandle !== undefined) {
      await native.writeWireless(this.wirelessHandle, frame.buffer)
    } else {
      await this.tcp.send({ data: frame.buffer })
    }
  }

  private async receive(deadline: number = Date.now() + IO_TIMEOUT, idleTimeoutMs: number = IO_TIMEOUT): Promise<Packet> {
    while (true) {
      const packet = await this.readPacket(deadline, idleTimeoutMs)
      // Some adbd builds repeat CLSE after the host acknowledges a remote close.
      if (packet.command !== CLSE || packet.remote !== this.lastClosed || this.lastClosed === 0) {
        return packet
      }
    }
  }

  private async readPacket(deadline: number, idleTimeoutMs: number): Promise<Packet> {
    const raw = await this.readBytes(HEADER, deadline, idleTimeoutMs)
    const header = new DataView(raw.buffer, raw.byteOffset)
    const command = header.getUint32(0, true)
    const local = header.getUint32(4, true)
    const remote = header.getUint32(8, true)
    const size = header.getUint32(12, true)
    const checksum = header.getUint32(16, true)
    if (header.getUint32(20, true) !== ((command ^ -1) >>> 0) || size > MAX_DATA) {
      throw new Error('ADB 数据包头无效')
    }
    const data = await this.readBytes(size, deadline, idleTimeoutMs)
    if (checksum !== 0 && checksum !== this.checksum(data)) {
      throw new Error('ADB 数据包校验失败')
    }
    return new Packet(command, local, remote, data)
  }

  private async readBytes(size: number, deadline: number, idleTimeoutMs: number): Promise<Uint8Array> {
    const remaining = deadline - Date.now()
    if (remaining <= 0) {
      throw new Error('ADB 响应超时')
    }
    if (this.wirelessHandle !== undefined) {
      return size === 0 ? new Uint8Array(0) :
        new Uint8Array(await native.readWireless(this.wirelessHandle, size, Math.min(remaining, idleTimeoutMs)))
    }
    await this.waitFor(size, deadline)
    const result = this.input.slice(0, size)
    this.input = this.input.slice(size)
    return result
  }

  private async waitFor(size: number, deadline: number): Promise<void> {
    while (this.input.length < size) {
      if (this.failed) {
        throw this.failed
      }
      if (deadline <= Date.now()) {
        throw new Error('ADB 响应超时，请检查网络及电视授权')
      }
      await new Promise<void>((resolve) => {
        const timer = setTimeout(() => wake(), deadline - Date.now())
        const wake = (): void => {
          clearTimeout(timer)
          this.wake = undefined
          resolve()
        }
        this.wake = wake
      })
    }
  }

  private checksum(data: Uint8Array): number {
    let sum = 0
    data.forEach((value: number) => { sum += value })
    return sum >>> 0
  }
}
