import { connection } from '@kit.NetworkKit'

export class RuntimeNetworkMonitor {
  private watcher?: connection.NetConnection
  private update?: () => void
  private previous?: string
  private timer: number = -1
  private revision: number = 0

  start(update: () => void): void {
    this.update = update
    if (this.watcher) return
    let watcher: connection.NetConnection
    try {
      watcher = connection.createNetConnection()
    } catch (_) {
      this.update = undefined
      return
    }
    this.watcher = watcher
    const changed = (): void => {
      if (this.watcher !== watcher) return
      if (this.timer !== -1) clearTimeout(this.timer)
      const revision = ++this.revision
      this.timer = setTimeout(() => {
        this.timer = -1
        this.compare(watcher, revision)
      }, 350)
    }
    try {
      watcher.on('netAvailable', changed)
      watcher.on('netLost', changed)
      watcher.on('netConnectionPropertiesChange', changed)
      watcher.on('netCapabilitiesChange', changed)
      watcher.register((error): void => {
        if (error && this.watcher === watcher) this.stop()
      })
      changed()
    } catch (_) {
      this.stop()
    }
  }

  stop(): void {
    const watcher = this.watcher
    this.watcher = undefined
    this.update = undefined
    this.previous = undefined
    this.revision++
    if (this.timer !== -1) clearTimeout(this.timer)
    this.timer = -1
    try { watcher?.unregister((): void => {}) } catch {}
  }

  private async compare(watcher: connection.NetConnection, revision: number): Promise<void> {
    let signature = ''
    try {
      const network = await connection.getDefaultNet()
      const properties = await connection.getConnectionProperties(network)
      const capabilities = await connection.getNetCapabilities(network)
      const addresses = properties.linkAddresses.map((link: connection.LinkAddress) =>
        link.address.address + '/' + link.prefixLength).sort()
      signature = network.netId + ':' + properties.interfaceName + ':' +
        capabilities.bearerTypes.slice().sort().join(',') + ':' + addresses.join(',')
    } catch (_) {
      // An absent default network is also a change.
    }
    if (this.watcher !== watcher || this.revision !== revision) return
    const old = this.previous
    this.previous = signature
    if (old !== undefined && old !== signature) this.update?.()
  }
}
