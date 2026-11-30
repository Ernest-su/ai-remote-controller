import { BusinessError, deviceInfo } from '@kit.BasicServicesKit'
import { http } from '@kit.NetworkKit'

interface ModelCatalogOptions {
  url: string
  apiKey: string
  maxBytes: number
}

export async function requestModelCatalog(payload: string): Promise<string> {
  if (!(deviceInfo.sdkApiVersion >= 23)) {
    throw new Error('拉取模型列表需要系统 API 23 或更高版本')
  }
  const options = JSON.parse(payload) as ModelCatalogOptions
  const request = http.createHttp()
  try {
    const response = await request.request(options.url, {
      method: http.RequestMethod.GET,
      header: { 'Authorization': 'Bearer ' + options.apiKey },
      connectTimeout: 10000,
      readTimeout: 30000,
      maxLimit: options.maxBytes,
      maxRedirects: 0,
      usingCache: false,
      expectDataType: http.HttpDataType.STRING,
    }).catch((error: BusinessError) => {
      if (error.code === 2300047) throw new Error('模型列表请求遇到重定向，请使用最终 API 地址')
      throw new Error('模型列表网络请求失败（' + error.code + '）')
    })
    if (response.responseCode < 200 || response.responseCode >= 300) {
      throw new Error('模型列表请求失败 HTTP ' + response.responseCode)
    }
    if (typeof response.result !== 'string' || response.result.length === 0) {
      throw new Error('模型列表响应为空')
    }
    return response.result
  } finally {
    request.destroy()
  }
}
