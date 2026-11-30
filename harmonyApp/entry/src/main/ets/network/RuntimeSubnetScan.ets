import { connection, http } from '@kit.NetworkKit'
import { AdbProbeResult, TcpAdbClient } from '../adb/TcpAdbClient'

export interface RuntimeAdvertisement {
  name: string
  host: string
  port: number
  attributes: Record<string, string>
}

interface ProbeStatus {
  deviceId?: string
  name?: string
  protocol?: number
  version?: string
  tools?: string[]
}

export interface SubnetScanOptions {
  port: number
  protocol: number
  adbPort: number
  savedAdbPorts: Record<string, number[]>
  savedRuntimePorts: Record<string, number[]>
}

export class RuntimeSubnetScan {
  private requests: Set<http.HttpRequest> = new Set()
  private adbClients: Set<TcpAdbClient> = new Set()
  private generation: number = 0

  stop(): void {
    this.generation++
    for (const request of this.requests) request.destroy()
    this.requests.clear()
    for (const client of this.adbClients) client.close()
    this.adbClients.clear()
  }

  async scan(options: SubnetScanOptions, found: (value: RuntimeAdvertisement) => void,
    foundAdb: (value: AdbProbeResult) => void, describeScope: (hostCount: number) => void): Promise<string> {
    this.stop()
    const generation = this.generation
    const network = await connection.getDefaultNet()
    const capabilities = await connection.getNetCapabilities(network)
    if (!capabilities.bearerTypes.some((type: connection.NetBearType) =>
      type === connection.NetBearType.BEARER_WIFI || type === connection.NetBearType.BEARER_ETHERNET) ||
      capabilities.bearerTypes.includes(connection.NetBearType.BEARER_VPN)) return '当前网络不支持网段扫描'
    const properties = await connection.getConnectionProperties(network)
    const hosts = subnetHosts(properties)
    // Probe saved addresses first without leaving the active subnet.
    const saved = new Set<string>(Object.keys(options.savedRuntimePorts).concat(Object.keys(options.savedAdbPorts)))
    const priority = Array.from(saved).filter((host: string) => hosts.delete(host))
    const addresses = priority.concat(Array.from(hosts))
    if (generation !== this.generation) return ''
    if (addresses.length === 0) return '当前网络没有可扫描的 IPv4 地址'
    describeScope(addresses.length)
    const scanHosts = async (probe: (host: string) => Promise<void>): Promise<void> => {
      let next = 0
      const worker = async (): Promise<void> => {
        while (next < addresses.length && generation === this.generation) await probe(addresses[next++])
      }
      const workers: Promise<void>[] = []
      for (let i = 0; i < Math.min(12, addresses.length); i++) workers.push(worker())
      await Promise.all(workers)
    }
    await Promise.all([
      scanHosts(async (host: string): Promise<void> => {
        await this.probeAdb(host, options, generation, foundAdb)
      }),
      scanHosts(async (host: string): Promise<void> => {
        const ports = new Set<number>(options.savedRuntimePorts[host] ?? [])
        ports.add(options.port)
        for (const port of ports) {
          if (generation !== this.generation) return
          if (!Number.isInteger(port) || port < 1 || port > 65535) continue
          await this.probeRuntime(host, port, options.protocol, generation, found)
        }
      }),
    ])
    return ''
  }

  private async probeRuntime(host: string, port: number, protocol: number, generation: number,
    found: (value: RuntimeAdvertisement) => void): Promise<void> {
    const request = http.createHttp()
    this.requests.add(request)
    try {
      const response = await request.request('http://' + host + ':' + port + '/status', {
        expectDataType: http.HttpDataType.STRING, connectTimeout: 500, readTimeout: 700, usingProxy: false
      })
      if (response.responseCode !== 200 || typeof response.result !== 'string' || response.result.length > 65536) return
      const status = JSON.parse(response.result) as ProbeStatus
      if (generation !== this.generation || status.protocol !== protocol || !status.deviceId ||
        typeof status.deviceId !== 'string' || typeof status.version !== 'string' || !Array.isArray(status.tools)) return
      const name = typeof status.name === 'string' && status.name.trim() ? status.name.trim().slice(0, 128) : host
      const attributes: Record<string, string> = {}
      attributes['protocol'] = String(protocol)
      attributes['id'] = status.deviceId
      attributes['name'] = name
      const advertisement: RuntimeAdvertisement = { name: name, host: host, port: port, attributes: attributes }
      found(advertisement)
    } catch (_) {
      // Devices that do not expose the AIRC status endpoint are skipped.
    } finally {
      if (this.requests.delete(request)) request.destroy()
    }
  }

  private async probeAdb(host: string, options: SubnetScanOptions, generation: number,
    found: (result: AdbProbeResult) => void): Promise<void> {
    const remembered = new Set<number>(options.savedAdbPorts[host] ?? [])
    const ports = new Set<number>(remembered)
    let foundSaved = false
    ports.add(options.adbPort)
    ports.add(5555)
    for (const port of ports) {
      if (generation !== this.generation) return
      if (foundSaved && !remembered.has(port)) return
      if (!Number.isInteger(port) || port <= 0 || port > 65535) continue
      const client = new TcpAdbClient()
      this.adbClients.add(client)
      try {
        const device = await client.probe(host, port)
        if (device && generation === this.generation) {
          found(device)
          if (!remembered.has(port) || remembered.size <= 1) return
          foundSaved = true
        }
      } catch (_) {
        // A probe ends before authorization and never opens a shell channel.
      } finally {
        if (this.adbClients.delete(client)) client.close()
      }
    }
  }
}

export function subnetHosts(properties: connection.ConnectionProperties): Set<string> {
  const hosts = new Set<string>()
  for (const link of properties.linkAddresses) addHosts(link.address.address, link.prefixLength, hosts)
  return hosts
}

function addHosts(address: string, prefix: number, hosts: Set<string>): void {
  const parts = address.split('.').map((part: string) => Number(part))
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(address) || parts.some((part: number) => part < 0 || part > 255) ||
    prefix < 1 || prefix >= 31 || parts[0] === 127 || parts[0] === 0 || parts[0] >= 224) return
  const bits = prefix < 22 ? 24 : prefix
  const size = Math.pow(2, 32 - bits)
  const ipv4 = parts.reduce((value: number, part: number) => value * 256 + part, 0)
  const base = Math.floor(ipv4 / size) * size
  for (let value = base + 1; value < base + size - 1 && hosts.size < 1024; value++) {
    if (value !== ipv4) {
      hosts.add([24, 16, 8, 0].map((shift: number) => String((value >>> shift) & 255)).join('.'))
    }
  }
}
