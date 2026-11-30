import { http, webSocket } from '@kit.NetworkKit'
import { util } from '@kit.ArkTS'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { image } from '@kit.ImageKit'
import { media } from '@kit.MediaKit'
import { fileIo } from '@kit.CoreFileKit'

interface MediaThumbnailSource {
  path: string
  size: number
}

interface FilePreviewRead {
  path: string
  size: number
  length: number
  limit: number
  text: boolean
}

interface DecodedPreviewText {
  text: string
  encoding: string
  bom: number
  sha256: string | null
}

function decodePreviewText(bytes: Uint8Array, truncated: boolean): DecodedPreviewText {
  let encoding = 'UTF-8'
  let offset = 0
  if (bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    offset = 3
  } else if (bytes[0] === 0xff && bytes[1] === 0xfe) {
    encoding = 'UTF-16LE'
    offset = 2
  } else if (bytes[0] === 0xfe && bytes[1] === 0xff) {
    encoding = 'UTF-16BE'
    offset = 2
  }
  let text: string
  try {
    text = util.TextDecoder.create(encoding, { fatal: true })
      .decodeWithStream(bytes.subarray(offset), { stream: truncated })
  } catch (_) {
    if (offset !== 0) throw new Error('无法解码此文本文件')
    encoding = 'GB18030'
    text = util.TextDecoder.create(encoding, { fatal: true }).decodeWithStream(bytes, { stream: truncated })
  }
  const controls = text.match(/[\x01-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]/g)
  if (text.includes('\x00') || (controls?.length ?? 0) > text.length / 50) throw new Error('文件包含二进制内容')
  let sha256: string | null = null
  if (!truncated) {
    const digest = cryptoFramework.createMd('SHA256')
    digest.updateSync({ data: bytes })
    sha256 = Array.from(digest.digestSync().data).map((byte: number) => byte.toString(16).padStart(2, '0')).join('')
  }
  return { text, encoding, bom: offset, sha256 }
}

export class RuntimeClient {
  private address?: string
  private session?: string
  private previewRequests: Map<string, http.HttpRequest> = new Map()
  private screenshotRequests: Map<string, http.HttpRequest> = new Map()
  private videoThumbnails: Set<string> = new Set()
  private socket?: webSocket.WebSocket
  private request?: http.HttpRequest
  private openTimeout: number = -1
  private generation: number = 0

  async connect(address: string, notify: (kind: string, data: string) => void,
    onStatus?: (payload: string) => void, session?: string): Promise<void> {
    this.close()
    this.session = session
    const generation = this.generation
    const request = http.createHttp()
    this.request = request
    try {
      const response = await request.request('http://' + address + '/status', {
        expectDataType: http.HttpDataType.STRING,
        connectTimeout: 5000,
        readTimeout: 5000,
        usingProxy: false,
        header: { 'Accept-Language': 'zh-CN' }
      })
      if (this.generation !== generation) {
        return
      }
      if (response.responseCode !== 200 || typeof response.result !== 'string') {
        throw new Error('设备状态请求失败（HTTP ' + response.responseCode + '）')
      }
      onStatus?.(response.result)
      if (this.generation !== generation) return
      this.open(address, response.result, notify)
    } catch (error) {
      if (this.generation === generation) {
        notify('error', (error as Error).message || '无法读取设备状态')
      }
    } finally {
      if (this.request === request) {
        this.request = undefined
        request.destroy()
      }
    }
  }

  connectedAddress(): string {
    if (!this.address) throw new Error('请先连接设备')
    return this.address
  }

  async send(session: string, data: string): Promise<void> {
    if (session !== this.session) throw new Error('设备连接已改变')
    const socket = this.socket
    if (!socket || !(await socket.send(data))) {
      throw new Error('发送失败')
    }
  }

  async screenshot(id: string, path: string): Promise<string> {
    const address = this.address
    if (!address || !/^\/artifacts\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(path)) {
      throw new Error('无效截图资源')
    }
    const request = http.createHttp()
    const generation = this.generation
    this.screenshotRequests.set(id, request)
    try {
      const response = await request.request('http://' + address + path, {
        expectDataType: http.HttpDataType.ARRAY_BUFFER,
        maxLimit: 16 * 1024 * 1024,
        connectTimeout: 5000,
        readTimeout: 30000,
        usingCache: false,
        usingProxy: false,
      })
      if (generation !== this.generation || this.screenshotRequests.get(id) !== request) throw new Error('设备连接已改变')
      if (response.responseCode !== 200 || !(response.result instanceof ArrayBuffer)) {
        throw new Error('截图下载失败，请重新获取')
      }
      return new util.Base64Helper().encodeToStringSync(new Uint8Array(response.result))
    } finally {
      this.cancelScreenshot(id)
    }
  }

  async readFilePreview(id: string, payload: string): Promise<string> {
    const spec = JSON.parse(payload) as FilePreviewRead
    const limit = spec.limit
    if (spec.text ? limit !== 2048 && limit !== 256 * 1024 && limit !== 2 * 1024 * 1024 : limit !== 16 * 1024 * 1024) {
      throw new Error('预览长度上限无效')
    }
    if (!/^\/media\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(spec.path) ||
      !Number.isSafeInteger(spec.size) || spec.size > 1099511627776 ||
      !Number.isSafeInteger(spec.length) || spec.length < 1 || spec.length !== Math.min(limit, spec.size)) {
      throw new Error('预览范围无效')
    }
    const bytes = await this.readPreviewRange(id, spec.path, spec.size, spec.length, limit)
    return spec.text ? JSON.stringify(decodePreviewText(bytes, spec.length < spec.size)) :
      new util.Base64Helper().encodeToStringSync(bytes)
  }

  async readAlbumCover(id: string, payload: string): Promise<string> {
    const spec = JSON.parse(payload) as MediaThumbnailSource
    if (!/^\/media\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(spec.path) ||
      !Number.isSafeInteger(spec.size) || spec.size < 1 || spec.size > 1099511627776) {
      throw new Error('封面资源地址无效')
    }
    const generation = this.generation
    const coverReadLimit = 1024 * 1024
    const prefix = await this.readPreviewRange(id, spec.path, spec.size, Math.min(spec.size, coverReadLimit), coverReadLimit)
    const extractor = await media.createAVMetadataExtractor()
    let cover: image.PixelMap | undefined
    try {
      if (generation !== this.generation) throw new Error('设备连接已改变')
      extractor.dataSrc = {
        fileSize: spec.size,
        callback: (buffer: ArrayBuffer, length: number, pos?: number): number => {
          const offset = pos ?? 0
          if (offset < 0 || offset >= prefix.length || generation !== this.generation) return -1
          const count = Math.min(length, buffer.byteLength, prefix.length - offset)
          new Uint8Array(buffer).set(prefix.subarray(offset, offset + count))
          return count
        }
      }
      cover = await extractor.fetchAlbumCover()
      const encoded = await this.encodeThumbnail(cover)
      if (generation !== this.generation) throw new Error('设备连接已改变')
      return encoded
    } finally {
      try {
        await cover?.release()
      } finally {
        await extractor.release()
      }
    }
  }

  async readVideoThumbnail(id: string, payload: string, cacheDir: string): Promise<string> {
    const spec = JSON.parse(payload) as MediaThumbnailSource
    if (!/^\/media\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(spec.path) ||
      !Number.isSafeInteger(spec.size) || spec.size < 1 || spec.size > 1099511627776) {
      throw new Error('视频预览资源无效')
    }
    const maxRead = 8 * 1024 * 1024
    const tailLength = spec.size > maxRead ? 2 * 1024 * 1024 : 0
    const headLength = Math.min(spec.size, maxRead - tailLength)
    const generation = this.generation
    this.videoThumbnails.add(id)
    const checkCurrent = (): void => {
      if (!this.videoThumbnails.has(id) || generation !== this.generation) throw new Error('视频预览已取消')
    }
    let directory: string | undefined
    let file: fileIo.File | undefined
    let frame: image.PixelMap | undefined
    let generator: media.AVImageGenerator | undefined
    try {
      const head = await this.readPreviewRange(id, spec.path, spec.size, headLength, maxRead)
      checkCurrent()
      directory = await fileIo.mkdtemp(cacheDir + '/airc-frame-XXXXXX')
      const path = directory + '/video'
      file = await fileIo.open(path, fileIo.OpenMode.READ_WRITE | fileIo.OpenMode.CREATE)
      await fileIo.unlink(path)
      await fileIo.rmdir(directory)
      directory = undefined
      if (await fileIo.write(file.fd, head.buffer) !== headLength) throw new Error('视频开头写入不完整')
      if (tailLength > 0) {
        checkCurrent()
        const tailOffset = spec.size - tailLength
        const tail = await this.readPreviewRange(id, spec.path, spec.size, tailLength, maxRead, tailOffset)
        checkCurrent()
        // Keep the original offsets for containers with their metadata at the end of the file.
        fileIo.lseek(file.fd, tailOffset)
        if (await fileIo.write(file.fd, tail.buffer) !== tailLength) throw new Error('视频末尾写入不完整')
      }
      checkCurrent()
      generator = await media.createAVImageGenerator()
      checkCurrent()
      generator.fdSrc = { fd: file.fd, offset: 0, length: spec.size }
      frame = await generator.fetchFrameByTime(0, media.AVImageQueryOptions.AV_IMAGE_QUERY_CLOSEST_SYNC,
        { width: 160, height: 160 })
      const encoded = await this.encodeThumbnail(frame)
      checkCurrent()
      return encoded
    } finally {
      this.videoThumbnails.delete(id)
      try {
        await frame?.release()
      } finally {
        try {
          await generator?.release()
        } finally {
          try {
            if (file) await fileIo.close(file)
          } finally {
            if (directory) await fileIo.rmdir(directory)
          }
        }
      }
    }
  }

  private async encodeThumbnail(pixelMap: image.PixelMap): Promise<string> {
    const info = await pixelMap.getImageInfo()
    const scale = Math.min(1, 160 / Math.max(info.size.width, info.size.height))
    if (scale < 1) await pixelMap.scale(scale, scale)
    const packer = image.createImagePacker()
    try {
      const encoded = await packer.packing(pixelMap, { format: 'image/png', quality: 100 })
      return new util.Base64Helper().encodeToStringSync(new Uint8Array(encoded))
    } finally {
      await packer.release()
    }
  }

  private async readPreviewRange(id: string, path: string, size: number, length: number, limit: number,
    offset: number = 0): Promise<Uint8Array> {
    const address = this.connectedAddress()
    const request = http.createHttp()
    const generation = this.generation
    this.screenshotRequests.set(id, request)
    const range = offset.toString() + '-' + (offset + length - 1).toString()
    try {
      const response = await request.request('http://' + address + path, {
        header: { Range: 'bytes=' + range },
        expectDataType: http.HttpDataType.ARRAY_BUFFER,
        maxLimit: limit,
        connectTimeout: 5000,
        readTimeout: 15000,
        usingCache: false,
        usingProxy: false,
      })
      if (generation !== this.generation || this.screenshotRequests.get(id) !== request) throw new Error('设备连接已改变')
      const contentRange = JSON.stringify(response.header).toLowerCase().match(/"content-range"\s*:\s*"([^"]+)"/)
      if (response.responseCode !== 206 || contentRange?.[1] !== 'bytes ' + range + '/' + size.toString() ||
        !(response.result instanceof ArrayBuffer) || response.result.byteLength !== length) {
        throw new Error('预览范围响应不匹配')
      }
      return new Uint8Array(response.result)
    } finally {
      if (this.screenshotRequests.get(id) === request) {
        this.screenshotRequests.delete(id)
        request.destroy()
      }
    }
  }

  cancelScreenshot(id: string): void {
    this.videoThumbnails.delete(id)
    const request = this.screenshotRequests.get(id)
    this.screenshotRequests.delete(id)
    request?.destroy()
  }

  async readPreview(id: string, path: string, onChunk: (chunk: string) => void): Promise<void> {
    const address = this.address
    if (!address || !/^\/preview\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(path)) {
      throw new Error('无效预览路径')
    }
    const request = http.createHttp()
    this.previewRequests.set(id, request)
    const base64 = new util.Base64Helper()
    let compatible: boolean = false
    request.on('headersReceive', (headers: Object) => {
      compatible = /"content-type"\s*:\s*"application\/x-airc-preview"/i.test(JSON.stringify(headers))
    })
    request.on('dataReceive', (data: ArrayBuffer) => {
      if (!compatible || this.previewRequests.get(id) !== request) return
      const bytes = new Uint8Array(data)
      for (let start = 0; start < bytes.length; start += 32768) {
        onChunk(base64.encodeToStringSync(bytes.subarray(start, start + 32768)))
      }
    })
    try {
      const status = await request.requestInStream('http://' + address + path, {
        connectTimeout: 5000,
        readTimeout: 95000,
        usingCache: false,
        usingProxy: false,
        header: { 'Accept': 'application/x-airc-preview' },
      })
      if (status !== 200 || !compatible) throw new Error('预览 HTTP 响应不匹配')
    } finally {
      this.cancelPreview(id)
    }
  }

  cancelPreview(id: string): void {
    const request = this.previewRequests.get(id)
    this.previewRequests.delete(id)
    request?.destroy()
  }

  private open(address: string, status: string, notify: (kind: string, data: string) => void): void {
    const socket = webSocket.createWebSocket()
    this.socket = socket
    let online = false
    const fail = (message: string): void => {
      if (this.socket === socket) {
        this.close()
        notify(online ? 'lost' : 'error', message)
      }
    }
    this.openTimeout = setTimeout(() => fail('连接超时'), 5000)
    socket.on('open', (error) => {
      if (this.socket !== socket) {
        return
      }
      if (error && error.code) {
        fail('WebSocket 连接失败（' + error.code + '）')
        return
      }
      clearTimeout(this.openTimeout)
      online = true
      this.address = address
      notify('connected', status)
    })
    socket.on('message', (error, value) => {
      if (this.socket === socket && (!error || !error.code) && typeof value === 'string') {
        notify('message', value)
      }
    })
    socket.on('close', () => fail('设备连接已断开'))
    socket.on('error', () => fail('设备连接已断开'))
    socket.connect('ws://' + address + '/ws', {
      header: { 'Accept-Language': 'zh-CN' }
    }).then((started: boolean) => {
      if (!started) {
        fail('无法启动 WebSocket 连接')
      }
    }).catch(() => fail('无法启动 WebSocket 连接'))
  }

  close(): void {
    this.generation++
    this.videoThumbnails.clear()
    this.address = undefined
    this.session = undefined
    this.screenshotRequests.forEach((request) => request.destroy())
    this.screenshotRequests.clear()
    this.previewRequests.forEach((request) => request.destroy())
    this.previewRequests.clear()
    clearTimeout(this.openTimeout)
    const request = this.request
    this.request = undefined
    request?.destroy()
    const socket = this.socket
    this.socket = undefined
    socket?.close().catch(() => {})
  }
}
