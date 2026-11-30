import { common } from '@kit.AbilityKit'
import { fileIo, picker } from '@kit.CoreFileKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'
import { http } from '@kit.NetworkKit'
import zlib from '@ohos.zlib'
import native from 'libentry.so'
import { util } from '@kit.ArkTS'

interface DownloadSpec {
  dataPath: string
  sizeBytes: number
  sha256: string
}

interface RangeDownloadSpec extends DownloadSpec {
  cacheId: string
}

interface RangeCache {
  path: string
  offset: number
}

interface DownloadRangeHeaders {
  Range: string
}

interface ArchiveEntry {
  id: string
  name: string
}

interface ExportFile {
  fd: number
  name: string
}

export class VerifiedDownload {
  private requests: Map<string, http.HttpRequest> = new Map()
  private archives: Set<string> = new Set()
  private rangeRuns: Set<string> = new Set()
  private partial: Map<string, RangeCache> = new Map()
  private verified: Map<string, string> = new Map()

  async fetch(context: common.UIAbilityContext, address: string, id: string, payload: string,
    progress: (bytes: number) => void): Promise<void> {
    const spec = JSON.parse(payload) as DownloadSpec
    if (!/^hos-\d+$/.test(id) || !/^\/transfers\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\/data$/.test(spec.dataPath) ||
      !Number.isSafeInteger(spec.sizeBytes) || spec.sizeBytes < 0 || spec.sizeBytes > 1099511627776 ||
      !/^[a-f0-9]{64}$/.test(spec.sha256)) throw new Error('下载任务描述无效')
    const directory = context.cacheDir + '/airc-download-' + Date.now() + '-' + id
    const destination = directory + '/content.part'
    const digest = cryptoFramework.createMd('SHA256')
    const request = http.createHttp()
    try { fileIo.mkdirSync(directory) }
    catch (error) { request.destroy(); throw new Error('无法创建下载缓存目录') }
    let file: fileIo.File
    try { file = fileIo.openSync(destination, fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.CREATE) }
    catch (error) { request.destroy(); this.remove(destination); throw new Error('无法打开下载缓存文件') }
    this.requests.set(id, request)
    let count = 0
    let validHeader = false
    let retained = false
    let fail: ((error: Error) => void) | undefined
    const failed = new Promise<number>((resolve, reject) => {
      fail = (error: Error) => reject(error)
    })
    let last = 0
    try {
      request.on('headersReceive', (headers: Object) => {
        validHeader = /"content-type"\s*:\s*"application\/octet-stream"/i.test(JSON.stringify(headers))
      })
      request.on('dataReceive', (chunk: ArrayBuffer) => {
        if (this.requests.get(id) !== request || !validHeader) return
        try {
          if (count + chunk.byteLength > spec.sizeBytes) throw new Error('下载长度超出声明')
          let offset = 0
          while (offset < chunk.byteLength) {
            const size = fileIo.writeSync(file.fd, chunk.slice(offset))
            if (size <= 0 || size > chunk.byteLength - offset) throw new Error('无法写入下载缓存')
            offset += size
          }
          digest.updateSync({ data: new Uint8Array(chunk) })
          count += chunk.byteLength
          if (Date.now() - last >= 200) {
            last = Date.now()
            progress(count)
          }
        } catch (error) {
          fail?.(new Error((error as Error).message || '无法处理下载数据'))
        }
      })
      const download = request.requestInStream('http://' + address + spec.dataPath, {
        connectTimeout: 5000, readTimeout: 30000, usingCache: false, usingProxy: false,
      })
      const status = await Promise.race([download, failed])
      if (this.requests.get(id) !== request) throw new Error('下载已取消')
      const sha = Array.from(digest.digestSync().data).map((byte: number) => byte.toString(16).padStart(2, '0')).join('')
      if (status !== 200 || !validHeader || count !== spec.sizeBytes || sha !== spec.sha256) {
        throw new Error('文件长度或 SHA-256 校验失败')
      }
      this.verified.set(id, destination)
      retained = true
      progress(count)
    } finally {
      this.cancel(id)
      try { fileIo.closeSync(file) }
      finally { if (!retained) this.remove(destination) }
    }
  }

  async fetchRanges(context: common.UIAbilityContext, address: string, id: string, payload: string,
    progress: (bytes: number) => void): Promise<void> {
    const spec = JSON.parse(payload) as RangeDownloadSpec
    if (!/^hos-\d+$/.test(id) || !/^hos-\d+$/.test(spec.cacheId) ||
      !/^\/transfers\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\/data$/.test(spec.dataPath) ||
      !Number.isSafeInteger(spec.sizeBytes) || spec.sizeBytes < 0 || spec.sizeBytes > 1099511627776 ||
      !/^[a-f0-9]{64}$/.test(spec.sha256)) throw new Error('下载任务描述无效')
    if (this.verified.has(spec.cacheId)) {
      progress(spec.sizeBytes)
      return
    }
    let cached = this.partial.get(spec.cacheId)
    if (!cached) {
      const directory = context.cacheDir + '/airc-range-' + Date.now() + '-' + spec.cacheId
      fileIo.mkdirSync(directory)
      cached = { path: directory + '/content.part', offset: 0 }
      this.partial.set(spec.cacheId, cached)
    }
    this.rangeRuns.add(id)
    try {
      const file = await fileIo.open(cached.path, fileIo.OpenMode.READ_WRITE | fileIo.OpenMode.CREATE)
      try {
        progress(cached.offset)
        const path = spec.dataPath.slice(0, -4) + 'range'
        while (cached.offset < spec.sizeBytes) {
          if (!this.rangeRuns.has(id)) throw new Error('下载已暂停')
          const start = cached.offset
          const end = Math.min(start + 4 * 1024 * 1024, spec.sizeBytes) - 1
          const header: DownloadRangeHeaders = { Range: 'bytes=' + start + '-' + end }
          const request = http.createHttp()
          this.requests.set(id, request)
          let response: http.HttpResponse
          try {
            response = await request.request('http://' + address + path, {
              header, expectDataType: http.HttpDataType.ARRAY_BUFFER, maxLimit: 4 * 1024 * 1024,
              connectTimeout: 5000, readTimeout: 30000, usingCache: false, usingProxy: false,
            })
          } finally {
            if (this.requests.get(id) === request) {
              this.requests.delete(id)
              request.destroy()
            }
          }
          if (!this.rangeRuns.has(id) || this.partial.get(spec.cacheId) !== cached) throw new Error('下载已暂停')
          const expected = 'bytes ' + start + '-' + end + '/' + spec.sizeBytes
          const range = JSON.stringify(response.header).toLowerCase().match(/"content-range"\s*:\s*"([^"]+)"/)
          if (response.responseCode !== 206 || range?.[1] !== expected ||
            !(response.result instanceof ArrayBuffer) || response.result.byteLength !== end - start + 1) {
            throw new Error('分块下载范围或长度不匹配')
          }
          fileIo.lseek(file.fd, start, fileIo.WhenceType.SEEK_SET)
          let written = 0
          while (written < response.result.byteLength) {
            const count = fileIo.writeSync(file.fd, response.result.slice(written, written + 64 * 1024))
            if (count <= 0) throw new Error('无法写入下载缓存')
            written += count
          }
          fileIo.fsyncSync(file.fd)
          cached.offset = end + 1
          progress(cached.offset)
        }
        fileIo.lseek(file.fd, 0, fileIo.WhenceType.SEEK_SET)
        const hash = cryptoFramework.createMd('SHA256')
        const buffer = new ArrayBuffer(64 * 1024)
        let length = 0
        while (this.rangeRuns.has(id)) {
          const read = await fileIo.read(file.fd, buffer)
          if (!read) break
          length += read
          hash.updateSync({ data: new Uint8Array(buffer, 0, read) })
        }
        if (!this.rangeRuns.has(id)) throw new Error('下载已暂停')
        const digest = Array.from(hash.digestSync().data).map((byte: number) => byte.toString(16).padStart(2, '0')).join('')
        if (length !== spec.sizeBytes || digest !== spec.sha256) {
          this.drop(spec.cacheId)
          throw new Error('下载摘要不匹配，继续时会重新下载当前文件')
        }
        this.verified.set(spec.cacheId, cached.path)
        this.partial.delete(spec.cacheId)
      } finally {
        await fileIo.close(file)
      }
    } finally {
      this.cancel(id)
    }
  }

  async zip(context: common.UIAbilityContext, id: string, payload: string): Promise<void> {
    const entries = JSON.parse(payload) as ArchiveEntry[]
    if (!/^hos-\d+$/.test(id) || entries.length < 1 || entries.length > 32 ||
      new Set(entries.map((entry: ArchiveEntry) => entry.name)).size !== entries.length) {
      throw new Error('压缩文件清单无效')
    }
    const directory = context.cacheDir + '/airc-archive-' + Date.now() + '-' + id
    const sourceDirectory = directory + '/files'
    const destination = directory + '/archive.zip'
    const paths: string[] = []
    let retained = false
    fileIo.mkdirSync(directory)
    this.archives.add(id)
    try {
      fileIo.mkdirSync(sourceDirectory)
      for (const entry of entries) {
        const source = this.verified.get(entry.id)
        if (!this.archives.has(id) || !source || !entry.name || entry.name === '.' || entry.name === '..' ||
          /[/\\:\x00-\x1f\x7f]/.test(entry.name)) throw new Error('无法归档所选文件')
        const path = sourceDirectory + '/' + entry.name
        paths.push(path)
        await fileIo.copyFile(source, path)
      }
      if (!this.archives.has(id)) throw new Error('打包已取消')
      await zlib.compressFiles(paths, destination, {})
      if (!this.archives.has(id)) throw new Error('打包已取消')
      this.verified.set(id, destination)
      retained = true
    } finally {
      this.archives.delete(id)
      for (const path of paths) {
        try { fileIo.unlinkSync(path) } catch (_) { /* Copy may have been cancelled. */ }
      }
      try { fileIo.rmdirSync(sourceDirectory) } catch (_) { /* Cache can be reclaimed by the system. */ }
      if (!retained) this.remove(destination)
    }
  }

  async export(context: common.UIAbilityContext, id: string, name: string): Promise<boolean> {
    const source = this.verified.get(id)
    if (!source) throw new Error('已下载文件不可用')
    const options = new picker.DocumentSaveOptions()
    options.newFileNames = [name]
    const uris = await new picker.DocumentViewPicker(context).save(options)
    if (!uris.length) return false
    if (this.verified.get(id) !== source) throw new Error('下载缓存已清除')
    const input = await fileIo.open(source, fileIo.OpenMode.READ_ONLY)
    try {
      const output = await fileIo.open(uris[0], fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC)
      try { await fileIo.copyFile(input.fd, output.fd) }
      finally { await fileIo.close(output) }
    } finally {
      await fileIo.close(input)
    }
    this.drop(id)
    return true
  }

  async exportFolder(context: common.UIAbilityContext, payload: string, saved: (count: number) => void): Promise<void> {
    const entries = JSON.parse(payload) as ArchiveEntry[]
    if (!Array.isArray(entries) || entries.length < 1 || entries.length > 32 ||
      entries.some((entry: ArchiveEntry) => !this.verified.has(entry.id))) {
      throw new Error('已下载文件不可用')
    }
    const options = new picker.DocumentSelectOptions()
    options.selectMode = picker.DocumentSelectMode.FOLDER
    options.maxSelectNumber = 1
    const uris = await new picker.DocumentViewPicker(context).select(options)
    if (!uris.length) return
    const folder = await fileIo.open(uris[0], fileIo.OpenMode.READ_ONLY | fileIo.OpenMode.DIR)
    try {
      for (let index = 0; index < entries.length; index++) {
        const entry = entries[index]
        const source = this.verified.get(entry.id)
        if (!source) throw new Error('下载缓存已清除')
        const input = await fileIo.open(source, fileIo.OpenMode.READ_ONLY)
        try {
          if (this.verified.get(entry.id) !== source) throw new Error('下载缓存已清除')
          const output = this.createUniqueFile(folder.fd, entry.name)
          try {
            await fileIo.copyFile(input.fd, output.fd)
            if (this.verified.get(entry.id) !== source) throw new Error('下载缓存已清除')
          } catch (error) {
            native.discardExportFile(folder.fd, output.name, output.fd)
            throw new Error("无法写入目标文件")
          } finally {
            await fileIo.close(output.fd)
          }
        } finally {
          await fileIo.close(input)
        }
        this.drop(entry.id)
        saved(index + 1)
      }
    } finally {
      await fileIo.close(folder)
    }
  }

  private createUniqueFile(directory: number, name: string): ExportFile {
    let fd = native.createExportFile(directory, name)
    if (fd >= 0) return { fd, name }
    const encoder = new util.TextEncoder()
    const foundDot = name.lastIndexOf('.')
    const dot = foundDot > 0 && encoder.encodeInto(name.slice(foundDot)).length < 240 ? foundDot : -1
    const stem = dot > 0 ? name.slice(0, dot) : name
    const extension = dot > 0 ? name.slice(dot) : ''
    for (let index = 1; fd === -1 && index <= 9999; index++) {
      const suffix = ' (' + index.toString() + ')' + extension
      let prefix = stem
      while (encoder.encodeInto(prefix + suffix).length > 255) {
        const end = prefix.charCodeAt(prefix.length - 1)
        prefix = prefix.slice(0, end >= 0xDC00 && end <= 0xDFFF ? -2 : -1)
      }
      const candidate = prefix + suffix
      fd = native.createExportFile(directory, candidate)
      if (fd >= 0) return { fd, name: candidate }
    }
    throw new Error('无法创建目标文件')
  }

  cancel(id: string): void {
    this.rangeRuns.delete(id)
    const request = this.requests.get(id)
    if (request) {
      this.requests.delete(id)
      request.destroy()
    }
  }

  drop(id: string): void {
    this.cancel(id)
    this.archives.delete(id)
    const path = this.verified.get(id) ?? this.partial.get(id)?.path
    this.partial.delete(id)
    this.verified.delete(id)
    if (path) this.remove(path)
  }

  cancelRequests(): void {
    Array.from(this.rangeRuns).forEach((id: string) => this.cancel(id))
    Array.from(this.requests.keys()).forEach((id: string) => this.cancel(id))
  }

  clear(): void {
    this.archives.clear()
    this.cancelRequests()
    Array.from(this.verified.keys()).forEach((id: string) => this.drop(id))
    Array.from(this.partial.keys()).forEach((id: string) => this.drop(id))
  }

  private remove(path: string): void {
    try { fileIo.unlinkSync(path) } catch (_) { /* The cache may already be gone. */ }
    try { fileIo.rmdirSync(path.substring(0, path.lastIndexOf('/'))) } catch (_) { /* The system can reclaim the private cache. */ }
  }
}
