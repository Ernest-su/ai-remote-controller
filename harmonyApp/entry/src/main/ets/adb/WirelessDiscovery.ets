import { common } from '@kit.AbilityKit'
import { mdns } from '@kit.NetworkKit'
import { cryptoFramework } from '@kit.CryptoArchitectureKit'

export interface WirelessEndpoint {
  host: string
  port: number
}

export class WirelessDiscovery {
  private context: common.UIAbilityContext
  private abortSearch?: () => void

  constructor(context: common.UIAbilityContext) {
    this.context = context
  }

  cancel(): void {
    this.abortSearch?.()
  }

  async secret(length: number): Promise<string> {
    const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    const random = cryptoFramework.createRandom()
    let result = ''
    while (result.length < length) {
      const bytes = (await random.generateRandom(length)).data
      for (let index = 0; index < bytes.length && result.length < length; index++) {
        const value = bytes[index]
        if (value < Math.floor(256 / alphabet.length) * alphabet.length) {
          result += alphabet.charAt(value % alphabet.length)
        }
      }
    }
    return result
  }

  find(type: string, matches: (name: string) => boolean, timeout: number, expectedHost?: string,
    accept?: (endpoint: WirelessEndpoint) => Promise<void>): Promise<WirelessEndpoint> {
    this.cancel()
    let discovery = mdns.createDiscoveryService(this.context, type)
    return new Promise<WirelessEndpoint>((resolve, reject) => {
      let done = false
      let attempts: Promise<void> = Promise.resolve()
      let lastFailure: Error | undefined
      let remaining = 0
      let rescanned = false
      let rescanTimer: number | undefined
      const seen = new Set<string>()
      const stop = (): void => {
        try { discovery.off('serviceFound', found) } catch {}
        try { discovery.stopSearchingMDNS() } catch {}
      }
      const finish = (result?: WirelessEndpoint, error?: Error): void => {
        if (done) return
        done = true
        clearTimeout(timer)
        if (rescanTimer !== undefined) clearTimeout(rescanTimer)
        this.abortSearch = undefined
        stop()
        if (result) resolve(result)
        else reject(error ?? new Error('未发现无线调试端口'))
      }
      const timer = setTimeout(() => finish(undefined, lastFailure), timeout)
      const rescan = (): void => {
        if (done || rescanned || remaining !== 0 || rescanTimer !== undefined) return
        rescanTimer = setTimeout(() => {
          rescanTimer = undefined
          if (done || remaining !== 0) return
          rescanned = true
          stop()
          try {
            discovery = mdns.createDiscoveryService(this.context, type)
            discovery.on('serviceFound', found)
            discovery.startSearchingMDNS()
          } catch (_) {
            finish(undefined, lastFailure)
          }
        }, 500)
      }
      const found = (service: mdns.LocalServiceInfo): void => {
        if (done || !matches(service.serviceName)) return
        mdns.resolveLocalService(this.context, service).then((resolved: mdns.LocalServiceInfo) => {
          const host = resolved.host?.address
          const port = resolved.port
          if (!done && host && host.includes('.') && !host.includes(':') && port && port <= 65535 &&
            (!expectedHost || host === expectedHost)) {
            const endpoint: WirelessEndpoint = { host: host, port: port }
            if (!accept) {
              finish(endpoint)
              return
            }
            const key = host + ':' + port
            if (seen.has(key)) return
            seen.add(key)
            remaining++
            attempts = attempts.then(async () => {
              if (done) return
              try {
                await accept(endpoint)
                finish(endpoint)
              } catch (error) {
                lastFailure = error as Error
              } finally {
                remaining--
                if (lastFailure) rescan()
              }
            })
          }
        }).catch(() => {})
      }
      this.abortSearch = () => finish(undefined, new Error('已取消无线配对'))
      try {
        discovery.on('serviceFound', found)
        discovery.startSearchingMDNS()
      } catch (error) {
        finish(undefined, new Error((error as Error).message || '无线调试服务发现失败'))
      }
    })
  }
}
