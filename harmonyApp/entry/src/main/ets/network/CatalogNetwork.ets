import { url, util } from '@kit.ArkTS'
import { http } from '@kit.NetworkKit'

interface CatalogLinks {
  icon: string
  url: string
}

interface CatalogGroup {
  apps: CatalogLinks[]
}

interface CatalogDocument {
  categories: CatalogGroup[]
}

interface CatalogLoadResult {
  address: string
  document?: string
}

export class CatalogNetwork {
  private requests: Map<string, http.HttpRequest> = new Map()

  private address(value: string, base?: url.URL): url.URL {
    if (!value.trim()) throw new Error('地址不能为空')
    const parsed = new url.URL(value.trim(), base)
    if (!['http:', 'https:'].includes(parsed.protocol) || !parsed.hostname || parsed.username || parsed.password) {
      throw new Error('请输入不含用户名或密码的 HTTP 或 HTTPS 地址')
    }
    return parsed
  }

  async load(id: string, value: string): Promise<string> {
    const address = this.address(value)
    const request = http.createHttp()
    this.requests.set(id, request)
    const limit = 2 * 1024 * 1024
    const bytes = new Uint8Array(limit)
    let length = 0
    const early = new Promise<number>((resolve) => {
      request.on('dataReceive', (data: ArrayBuffer) => {
        if (this.requests.get(id) !== request || length > limit) return
        const count = Math.min(data.byteLength, limit - length)
        bytes.set(new Uint8Array(data, 0, count), length)
        length += data.byteLength
        if (length >= 4 && bytes[0] === 0x50 && bytes[1] === 0x4b && bytes[2] === 3 && bytes[3] === 4) {
          resolve(-1)
        } else if (length > limit) {
          resolve(-2)
        }
      })
    })
    try {
      const status = await Promise.race([early, request.requestInStream(address.href, {
        connectTimeout: 5000,
        readTimeout: 15000,
        usingCache: false,
        usingProxy: false,
      })])
      if (this.requests.get(id) !== request) throw new Error('已取消读取地址')
      if (status === -1) {
        const apk: CatalogLoadResult = { address: address.href }
        return JSON.stringify(apk)
      }
      if (status !== 200 || length > limit) throw new Error('无法读取地址或应用列表超过 2 MiB')
      const utf8 = util.TextDecoder.create('UTF-8', { fatal: true })
        .decodeWithStream(bytes.subarray(0, length), { stream: false }).replace(/^\uFEFF/, '')
      return this.document(utf8, address)
    } finally {
      request.off('dataReceive')
      if (this.requests.get(id) === request) this.cancel(id)
    }
  }

  document(content: string, address?: url.URL): string {
    const document = JSON.parse(content) as CatalogDocument
    if (!Array.isArray(document.categories) || document.categories.length > 100) {
      throw new Error('应用列表格式无效或分类过多')
    }
    let count = 0
    for (const group of document.categories) {
      if (!Array.isArray(group.apps)) throw new Error('应用列表缺少分类内容')
      count += group.apps.length
      if (count > 5000) throw new Error('应用列表最多包含 5000 个应用')
      for (const app of group.apps) {
        app.icon = this.address(app.icon, address).href
        app.url = this.address(app.url, address).href
      }
    }
    const payload: CatalogLoadResult = { address: address?.href ?? "", document: JSON.stringify(document) }
    return JSON.stringify(payload)
  }

  async icon(id: string, value: string): Promise<string> {
    const bytes = await this.read(id, this.address(value), 512 * 1024)
    return new util.Base64Helper().encodeToStringSync(new Uint8Array(bytes))
  }

  private async read(id: string, address: url.URL, limit: number): Promise<ArrayBuffer> {
    const request = http.createHttp()
    this.requests.set(id, request)
    try {
      const response = await request.request(address.href, {
        expectDataType: http.HttpDataType.ARRAY_BUFFER,
        maxLimit: limit,
        connectTimeout: 5000,
        readTimeout: 15000,
        usingCache: false,
        usingProxy: false,
      })
      if (this.requests.get(id) !== request || response.responseCode !== 200 || !(response.result instanceof ArrayBuffer)
        || response.result.byteLength > limit) throw new Error('无法读取地址或响应超过大小上限')
      return response.result
    } finally {
      this.cancel(id)
    }
  }

  cancel(id: string): void {
    const request = this.requests.get(id)
    this.requests.delete(id)
    request?.destroy()
  }

  close(): void {
    Array.from(this.requests.keys()).forEach((id: string) => this.cancel(id))
  }
}
