import { common } from '@kit.AbilityKit'
import { fileIo, fileUri, picker } from '@kit.CoreFileKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { util } from '@kit.ArkTS'
import { http } from '@kit.NetworkKit'

interface UploadSource {
  key: string
  name: string
  size: number
}

interface UploadHeaders {
  'Content-Type': string
  Range?: string
}

interface UploadChunk {
  key: string
  path: string
  size: number
  offset: number
}

interface TextDraft {
  text: string
  encoding: string
  bom: number
}

export class FileUpload {
  private drafts: Map<string, ArrayBuffer> = new Map()
  private sources: Map<string, string> = new Map()
  private retainedSources: Map<string, string> = new Map()
  private active: Set<string> = new Set()
  private requests: Map<string, http.HttpRequest> = new Map()
  private selectionGeneration: number = 0

  async select(context: common.UIAbilityContext, id: string): Promise<string> {
    const generation = ++this.selectionGeneration
    const options = new picker.DocumentSelectOptions()
    options.maxSelectNumber = 32
    const uris = await new picker.DocumentViewPicker(context).select(options)
    return this.selectUris(uris, id, generation)
  }

  async selectShared(uri: string, id: string): Promise<string> {
    return this.selectUris([uri], id, ++this.selectionGeneration)
  }

  private async selectUris(uris: string[], id: string, generation: number): Promise<string> {
    if (uris.length === 0 || this.selectionGeneration !== generation) return ''
    if (uris.length > 32) throw new Error('最多选择 32 个文件')
    const selected: UploadSource[] = []
    const sources = new Map<string, string>()
    for (let index = 0; index < uris.length; index++) {
      const uri = uris[index]
      const file = await fileIo.open(uri, fileIo.OpenMode.READ_ONLY)
      try {
        const stat = await fileIo.stat(file.fd)
        if (!stat.isFile() || !Number.isSafeInteger(stat.size) || stat.size < 0 || stat.size > 1099511627776) {
          throw new Error('无法读取所选文件')
        }
        const key = id + '-' + index.toString()
        selected.push({ key, name: new fileUri.FileUri(uri).name, size: stat.size })
        sources.set(key, uri)
      } finally {
        await fileIo.close(file)
      }
    }
    if (this.selectionGeneration !== generation) return ''
    this.sources = sources
    return JSON.stringify(selected)
  }

  async hash(id: string, key: string, progress: (bytes: number) => void): Promise<string> {
    const uri = this.sources.get(key) ?? this.retainedSources.get(key)
    if (!uri) throw new Error('请重新选择文件')
    this.active.add(id)
    let file: fileIo.File | undefined
    try {
      file = await fileIo.open(uri, fileIo.OpenMode.READ_ONLY)
      const digest = cryptoFramework.createMd('SHA256')
      const buffer = new ArrayBuffer(64 * 1024)
      let size = 0
      let last = 0
      while (this.active.has(id)) {
        const count = await fileIo.read(file.fd, buffer)
        if (count === 0) break
        size += count
        if (size > 1099511627776) throw new Error('文件过大')
        digest.updateSync({ data: new Uint8Array(buffer, 0, count) })
        if (Date.now() - last >= 200) {
          progress(size)
          last = Date.now()
        }
      }
      if (!this.active.has(id)) throw new Error('上传已取消')
      const sha256 = Array.from(digest.digestSync().data).map((byte: number) => byte.toString(16).padStart(2, '0')).join('')
      return JSON.stringify({ size, sha256 })
    } finally {
      this.active.delete(id)
      if (file) await fileIo.close(file)
    }
  }

  async send(address: string, id: string, payload: string): Promise<string> {
    const spec = JSON.parse(payload) as UploadChunk
    const uri = this.sources.get(spec.key) ?? this.retainedSources.get(spec.key)
    if (!uri || !/^\/transfers\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\/data$/.test(spec.path) ||
      !Number.isSafeInteger(spec.size) || spec.size < 0 || spec.size > 1099511627776 ||
      !Number.isSafeInteger(spec.offset) || spec.offset < 0 || (spec.size === 0 ? spec.offset !== 0 : spec.offset >= spec.size)) {
      throw new Error('上传分块描述无效')
    }
    this.active.add(id)
    let file: fileIo.File | undefined
    try {
      const amount = Math.min(spec.size - spec.offset, 4 * 1024 * 1024)
      const bytes = new Uint8Array(amount)
      file = await fileIo.open(uri, fileIo.OpenMode.READ_ONLY)
      if ((await fileIo.stat(file.fd)).size !== spec.size) throw new Error('源文件大小已变化')
      let copied = 0
      const buffer = new ArrayBuffer(64 * 1024)
      if (amount > 0) fileIo.lseek(file.fd, spec.offset, fileIo.WhenceType.SEEK_SET)
      while (copied < amount && this.active.has(id)) {
        const read = await fileIo.read(file.fd, buffer, { length: Math.min(buffer.byteLength, amount - copied) })
        if (read <= 0) throw new Error('源文件大小已变化')
        bytes.set(new Uint8Array(buffer, 0, read), copied)
        copied += read
      }
      if (!this.active.has(id)) throw new Error('上传已取消')
      const request = http.createHttp()
      this.requests.set(id, request)
      const path = spec.path.slice(0, -4) + 'range'
      const header: UploadHeaders = { 'Content-Type': 'application/octet-stream' }
      if (amount > 0) header.Range = 'bytes=' + spec.offset + '-' + (spec.offset + amount - 1)
      const options: http.HttpRequestOptions = {
        method: http.RequestMethod.PUT,
        header,
        extraData: bytes.buffer,
        expectDataType: http.HttpDataType.STRING,
        maxLimit: 16384,
        connectTimeout: 5000,
        readTimeout: 30000,
        usingCache: false,
        usingProxy: false,
      }
      const response = await request.request('http://' + address + path, options)
      if (!this.active.has(id) || response.responseCode !== 200 || typeof response.result !== 'string') {
        throw new Error('上传分块失败')
      }
      return response.result
    } finally {
      this.cancel(id)
      if (file) await fileIo.close(file)
    }
  }

  encodeText(id: string, payload: string): string {
    const draft = JSON.parse(payload) as TextDraft
    if (!['UTF-8', 'UTF-16LE', 'UTF-16BE', 'GB18030'].includes(draft.encoding) || draft.text.length > 2 * 1024 * 1024) {
      throw new Error('文本编码或大小无效')
    }
    const bytes = draft.text.length === 0 ? new Uint8Array(0) : util.TextEncoder.create(draft.encoding).encodeInto(draft.text)
    const roundTrip = bytes.length === 0 ? '' :
      util.TextDecoder.create(draft.encoding, { fatal: true, ignoreBOM: true }).decodeWithStream(bytes, { stream: false })
    if (roundTrip !== draft.text) throw new Error('草稿含有原编码无法表示的字符')
    let prefix = new Uint8Array(0)
    if (draft.bom === 3 && draft.encoding === 'UTF-8') prefix = new Uint8Array([0xef, 0xbb, 0xbf])
    if (draft.bom === 2 && draft.encoding === 'UTF-16LE') prefix = new Uint8Array([0xff, 0xfe])
    if (draft.bom === 2 && draft.encoding === 'UTF-16BE') prefix = new Uint8Array([0xfe, 0xff])
    if (draft.bom !== prefix.length || bytes.length + prefix.length > 2 * 1024 * 1024) throw new Error('草稿大小超出编辑上限')
    const body = new ArrayBuffer(prefix.length + bytes.length)
    const data = new Uint8Array(body)
    data.set(prefix)
    data.set(bytes, prefix.length)
    const digest = cryptoFramework.createMd('SHA256')
    if (data.length > 0) digest.updateSync({ data })
    const sha256 = Array.from(digest.digestSync().data).map((byte: number) => byte.toString(16).padStart(2, '0')).join('')
    this.drafts.set(id, body)
    return JSON.stringify({ size: data.length, sha256 })
  }

  async saveText(address: string, id: string, path: string): Promise<string> {
    const draft = this.drafts.get(id)
    if (!draft || !/^\/transfers\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\/data$/.test(path)) {
      throw new Error('无效文本保存任务')
    }
    const request = http.createHttp()
    this.requests.set(id, request)
    try {
      const response = await request.request('http://' + address + path, {
        method: http.RequestMethod.PUT,
        header: { 'Content-Type': 'application/octet-stream' },
        extraData: draft,
        expectDataType: http.HttpDataType.STRING,
        maxLimit: 16384,
        connectTimeout: 5000,
        readTimeout: 30000,
        usingCache: false,
        usingProxy: false,
      })
      if (this.requests.get(id) !== request || response.responseCode !== 200 || typeof response.result !== 'string') {
        throw new Error('无法保存文本文件')
      }
      return response.result
    } finally {
      this.cancel(id)
    }
  }

  cancel(id: string): void {
    this.active.delete(id)
    this.drafts.delete(id)
    const request = this.requests.get(id)
    this.requests.delete(id)
    request?.destroy()
  }

  retainSources(payload: string): void {
    const keys = JSON.parse(payload) as string[]
    const retained = new Map<string, string>()
    for (const key of keys) {
      const uri = this.sources.get(key)
      if (uri) retained.set(key, uri)
    }
    this.retainedSources = retained
  }

  cancelRequests(): void {
    Array.from(this.requests.keys()).forEach((id: string) => this.cancel(id))
    Array.from(this.active).forEach((id: string) => this.cancel(id))
  }

  clear(): void {
    this.selectionGeneration++
    this.sources.clear()
    this.retainedSources.clear()
    this.drafts.clear()
    this.cancelRequests()
  }
}
