import native from 'libentry.so'

const TRY_AGAIN_LATER = 5410006

export class MirrorVideoReader {
  private buffer: Uint8Array = new Uint8Array(4)
  private used: number = 0
  private width: number = 0
  private height: number = 0
  private packet?: number[]
  private active: boolean = true
  private onSize: (width: number, height: number) => void

  constructor(onSize: (width: number, height: number) => void) {
    this.onSize = onSize
  }

  close(): void {
    this.active = false
  }

  async consume(chunk: Uint8Array): Promise<void> {
    let offset = 0
    while (this.active && offset < chunk.length) {
      const size = Math.min(chunk.length - offset, this.buffer.length - this.used)
      this.buffer.set(chunk.subarray(offset, offset + size), this.used)
      this.used += size
      offset += size
      if (this.used === this.buffer.length) {
        if (this.packet) {
          await this.push(this.packet)
          this.packet = undefined
          this.buffer = new Uint8Array(12)
        } else {
          this.readHeader()
        }
        this.used = 0
      }
    }
  }

  private readHeader(): void {
    const header = native.mirrorReadHeader(this.buffer.buffer)
    if (header[0] === 1 && this.buffer.length === 4) {
      this.buffer = new Uint8Array(12)
      return
    }
    if (header[0] === 2) {
      if (header[1] !== this.width || header[2] !== this.height) {
        const status = native.mirrorDecodeStart(header[1], header[2])
        if (status !== 0) throw new Error('无法启动 H.264 解码器（' + status + '）')
        this.width = header[1]
        this.height = header[2]
        this.onSize(this.width, this.height)
      }
      return
    }
    if (header[0] !== 3 || this.width === 0) throw new Error('电视视频流格式无效')
    this.packet = header
    this.buffer = new Uint8Array(header[1])
  }

  private async push(header: number[]): Promise<void> {
    const deadline = Date.now() + 5000
    while (this.active) {
      const status = native.mirrorDecodePush(this.buffer.buffer, header[2], header[3] === 1, header[4] === 1)
      if (status === 0) return
      if (status !== TRY_AGAIN_LATER || Date.now() >= deadline) {
        throw new Error('无法提交 H.264 数据（' + status + '）')
      }
      await new Promise<void>((resolve) => setTimeout(resolve, 5))
    }
  }
}
