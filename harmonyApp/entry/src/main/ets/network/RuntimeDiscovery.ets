import { common } from '@kit.AbilityKit'
import { connection, mdns } from '@kit.NetworkKit'
import { util } from '@kit.ArkTS'
import { RuntimeAdvertisement, subnetHosts } from './RuntimeSubnetScan'
import { TcpAdbClient } from '../adb/TcpAdbClient'

async function localAdbHosts(): Promise<Set<string>> {
  const network = await connection.getDefaultNet()
  const capabilities = await connection.getNetCapabilities(network)
  const allowed = capabilities.bearerTypes.includes(connection.NetBearType.BEARER_WIFI) ||
    capabilities.bearerTypes.includes(connection.NetBearType.BEARER_ETHERNET)
  if (!allowed || capabilities.bearerTypes.includes(connection.NetBearType.BEARER_VPN)) return new Set<string>()
  const properties = await connection.getConnectionProperties(network)
  return subnetHosts(properties)
}

export class RuntimeDiscovery {
  private stopSearch?: () => void

  stop(): void {
    this.stopSearch?.()
    this.stopSearch = undefined
  }

  start(context: common.UIAbilityContext, type: string, update: (payload: string) => void, verifyAdb: boolean = false): void {
    this.stop()
    const discovery = mdns.createDiscoveryService(context, type)
    const services = new Map<string, RuntimeAdvertisement>()
    const pending = new Map<string, mdns.LocalServiceInfo>()
    const probes = new Map<string, TcpAdbClient>()
    const adbHosts = verifyAdb ? localAdbHosts().catch((): Set<string> => new Set<string>()) : undefined
    let active = true
    const publish = (): void => update(JSON.stringify(Array.from(services.values())))
    const found = (service: mdns.LocalServiceInfo): void => {
      if (!active || pending.has(service.serviceName) || services.has(service.serviceName)) return
      pending.set(service.serviceName, service)
      mdns.resolveLocalService(context, service).then(async (resolved: mdns.LocalServiceInfo): Promise<void> => {
        if (!active || pending.get(service.serviceName) !== service) return
        const host = resolved.host?.address
        const port = resolved.port
        if (!host || !/^\d{1,3}(\.\d{1,3}){3}$/.test(host) || !port || port < 1 || port > 65535) return
        const attributes: Record<string, string> = {}
        for (const item of resolved.serviceAttribute ?? []) {
          if (['id', 'name', 'protocol', 'version', 'path'].includes(item.key)) {
            attributes[item.key] = util.TextDecoder.create('utf-8').decodeToString(Uint8Array.from(item.value))
          }
        }
        if (adbHosts) {
          const allowedHosts = await adbHosts
          if (!allowedHosts.has(host) || !active || pending.get(service.serviceName) !== service) return
          const client = new TcpAdbClient()
          probes.set(service.serviceName, client)
          try {
            const endpoint = await client.probe(host, port)
            if (!endpoint || !active || pending.get(service.serviceName) !== service) return
            attributes['model'] = endpoint.model ?? ''
            attributes['product'] = endpoint.product ?? ''
            attributes['device'] = endpoint.device ?? ''
          } finally {
            if (probes.get(service.serviceName) === client) probes.delete(service.serviceName)
            client.close()
          }
        }
        services.set(service.serviceName, { name: service.serviceName, host: host, port: port, attributes: attributes })
        publish()
      }).catch(() => {}).finally(() => {
        if (pending.get(service.serviceName) === service) pending.delete(service.serviceName)
      })
    }
    const lost = (service: mdns.LocalServiceInfo): void => {
      pending.delete(service.serviceName)
      probes.get(service.serviceName)?.close()
      probes.delete(service.serviceName)
      if (active && services.delete(service.serviceName)) publish()
    }
    this.stopSearch = (): void => {
      active = false
      for (const client of probes.values()) client.close()
      probes.clear()
      try { discovery.off('serviceFound', found) } catch {}
      try { discovery.off('serviceLost', lost) } catch {}
      try { discovery.stopSearchingMDNS() } catch {}
    }
    try {
      discovery.on('serviceFound', found)
      discovery.on('serviceLost', lost)
      discovery.startSearchingMDNS()
    } catch (error) {
      this.stop()
      throw new Error((error as Error).message || '无法发现局域网服务')
    }
  }
}
