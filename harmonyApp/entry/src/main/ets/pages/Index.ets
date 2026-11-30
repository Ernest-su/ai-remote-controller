import { connection } from '@kit.NetworkKit'
import { bundleManager, common, ConfigurationConstant } from '@kit.AbilityKit'
import { webview } from '@kit.ArkWeb'
import { preferences, uniformTypeDescriptor } from '@kit.ArkData'
import { systemShare } from '@kit.ShareKit'
import { generateBarcode, scanBarcode, scanCore } from '@kit.ScanKit'
import { image } from '@kit.ImageKit'
import { fileIo, fileUri, picker } from '@kit.CoreFileKit'
import { util, xml } from '@kit.ArkTS'
import { BusinessError, deviceInfo, pasteboard } from '@kit.BasicServicesKit'
import { Action, inputConsumer, KeyCode, KeyEvent } from '@kit.InputKit'
import { hilog } from '@kit.PerformanceAnalysisKit'
import { window } from '@kit.ArkUI'
import { vibrator } from '@kit.SensorServiceKit'
import { VoiceInput } from '../input/VoiceInput'
import { MouseMotion } from '../input/MouseMotion'
import { AdbBridge, MirrorRequest } from '../adb/AdbBridge'
import { MirrorVideoReader } from '../adb/MirrorVideoReader'
import { ArkUIViewController, Compose } from '@cpf-kmp-cmp/compose'
import native from 'libentry.so'
import { CatalogNetwork } from '../network/CatalogNetwork'
import { requestModelCatalog } from '../network/ModelCatalogRequest'
import { FileUpload } from '../network/FileUpload'
import { VerifiedDownload } from '../network/VerifiedDownload'
import { RuntimeClient } from '../network/RuntimeClient'
import { RuntimeReleaseCheck } from '../network/RuntimeReleaseCheck'
import { RuntimeDiscovery } from '../network/RuntimeDiscovery'
import { RuntimeNetworkMonitor } from '../network/RuntimeNetworkMonitor'
import { RuntimeAdvertisement, RuntimeSubnetScan, SubnetScanOptions } from '../network/RuntimeSubnetScan'
import { AdbProbeResult } from '../adb/TcpAdbClient'
import { MirrorVideoSurface } from './MirrorVideoSurface'
import { ProjectDocumentationView } from './ProjectDocumentationView'
import { ModelProfileVault } from '../security/ModelProfileVault'
import { incomingShare } from '../entryability/IncomingShare'

interface SessionRequest {
  session: string
  payload: string
}

interface RoutineEvidence {
  xml: string
  query: string
}

interface FilePlayerSource {
  path: string
}

interface FilePlayerFrame {
  x: number
  y: number
  width: number
  height: number
}

interface FilePlayerStatus {
  ready: boolean
  playing: boolean
  position: number
  duration: number
  error?: string
}

@Entry
@Component
struct Index {
  @State private phonePasteId: string = ''
  @State private phonePasteReading: boolean = false
  private controller?: ArkUIViewController
  private adb?: AdbBridge
  private exportingScreenshot: boolean = false
  private settings?: preferences.Preferences
  private catalog: CatalogNetwork = new CatalogNetwork()
  private uploads: FileUpload = new FileUpload()
  private downloads: VerifiedDownload = new VerifiedDownload()
  private runtime: RuntimeClient = new RuntimeClient()
  private diagnosticRuntime: RuntimeClient = new RuntimeClient()
  private runtimeDiscovery: RuntimeDiscovery = new RuntimeDiscovery()
  private tcpAdbDiscovery: RuntimeDiscovery = new RuntimeDiscovery()
  private adbDiscovery: RuntimeDiscovery = new RuntimeDiscovery()
  private runtimeNetworkMonitor: RuntimeNetworkMonitor = new RuntimeNetworkMonitor()
  private runtimeSubnetScan: RuntimeSubnetScan = new RuntimeSubnetScan()
  private routineWrites: Promise<void> = Promise.resolve()
  private screenOnWrites: Promise<void> = Promise.resolve()
  private screenOnApplied: boolean = false
  private screenOnRequested: boolean = false
  private pageVisible: boolean = true
  private voice?: VoiceInput
  private mouseMotion: MouseMotion = new MouseMotion()
  private mainWindow?: window.Window
  @State private filePlayerId: string = ''
  private filePlayerController: VideoController = new VideoController()
  private filePlayback: FilePlayerStatus = { ready: false, playing: false, position: 0, duration: 0 }
  private documentationController?: webview.WebviewController
  @State private documentationTitle: string = '项目文档'
  @State private documentationUrl: string = ''
  @State private documentationDark: boolean = false
  @State filePlayerUrl: string = ''
  @State private filePlayerFrame: FilePlayerFrame = { x: 0, y: 0, width: 0, height: 0 }
  @State mirrorSurfaceId: string = ''
  @State private mirrorFullscreen: boolean = false
  @State private mirrorFrame: FilePlayerFrame = { x: 0, y: 0, width: 0, height: 0 }
  @State mirrorWidth: number = 0
  @State mirrorHeight: number = 0
  @State mirrorAreaWidth: number = 0
  @State mirrorAreaHeight: number = 0
  private mirrorRequest?: MirrorRequest
  private mirrorReader?: MirrorVideoReader
  private pairingQrRequest: string = ''
  @State errorMessage: string = '正在启动遥控器'

  aboutToAppear(): void {
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext
      try {
        this.mainWindow = context.windowStage.getMainWindowSync()
      } catch (_) {
        hilog.warn(0x0100, 'AIRC', 'Main window is unavailable')
      }
      const voice = new VoiceInput(context, (id, event, value) => native.receive(id, event, value))
      this.voice = voice
      const vault = new ModelProfileVault(context.filesDir)
      const adb = new AdbBridge(context)
      const releases = new RuntimeReleaseCheck(context.filesDir)
      this.adb = adb
      this.controller = native.createController((id: string, kind: string, data: string) => {
        if (kind === 'voice-receiver-save') {
          this.saveSetting('voice_receiver', data)
        } else if (kind.startsWith('voice-')) {
          voice.handle(id, kind, data)
        } else if (kind === 'model-profiles-read' || kind === 'model-profiles-write') {
          const operation = kind === 'model-profiles-read' ? vault.read() : vault.write(data).then(() => '')
          operation.then((value: string) => native.receive(id, 'file-result', value))
            .catch(() => native.receive(id, 'file-error', '无法访问加密模型配置'))
        } else if (kind === 'model-catalog') {
          requestModelCatalog(data).then((value: string) => native.receive(id, 'file-result', value))
            .catch((error: Error) => native.receive(id, 'file-error', error.message ?? '模型列表请求失败'))
        } else if (kind === 'runtime-release-check') {
          releases.check(id, data).then((value: string) => native.receive(id, 'file-result', value))
            .catch((error: Error) => native.receive(id, 'file-error', error.message || '在线版本检查失败'))
        } else if (kind === 'runtime-release-cancel') {
          releases.cancel(id)
        } else if (kind === 'runtime-release-load') {
          releases.load(data).then((value: string) => native.receive(id, 'file-result', value))
            .catch(() => native.receive(id, 'file-error', '无法验证已保存的在线发布清单'))
        } else if (kind === 'runtime-release-save') {
          try {
            releases.save(data)
            native.receive(id, 'file-result', '')
          } catch (_) {
            native.receive(id, 'file-error', '无法保存在线发布清单')
          }
        } else if (kind.startsWith('adb-')) {
          if (kind === 'adb-wireless-qr') this.pairingQrRequest = id
          if (kind === 'adb-close') this.clearPairingQr(this.pairingQrRequest)
          adb.handle(kind, data, (message: string) => {
            if (kind === 'adb-wireless-qr' && message.startsWith('WIFI:T:ADB;')) {
              if (this.pairingQrRequest !== id) return
              this.showPairingQr(id, message)
              native.receive(id, 'adb-progress', '请在电视的无线调试页面扫描二维码')
            } else {
              this.clearPairingQr(id)
              native.receive(id, 'adb-progress', message)
            }
          }).then((result: string) => {
            this.clearPairingQr(id)
            native.receive(id, 'adb-result', result)
          }).catch((error: Error) => {
            this.clearPairingQr(id)
            native.receive(id, 'adb-error', error.message ?? 'ADB 操作失败')
          })
        } else if (kind === 'open-documentation') {
          this.openDocumentation(context, data)
        } else if (kind === 'open-release-repository') {
          this.openDocumentation(context, data, 'GitHub 在线版本')
        } else if (kind === 'remote-layout-save') {
          this.saveSetting('layout_' + id, data)
        } else if (kind === 'remote-layout-load') {
          try {
            const layout = this.settings?.getSync('layout_' + id, '{}')
            if (typeof layout === 'string') native.receive(id, 'remote-layout-loaded', layout)
          } catch (_) {
            hilog.warn(0x0100, 'AIRC', 'Could not load remote layout')
          }
        } else if (kind === 'app-shortcuts-save') {
          this.saveSetting('apps_' + id, data)
        } else if (kind === 'app-shortcuts-load') {
          try {
            const shortcuts = this.settings?.getSync('apps_' + id, '{}')
            if (typeof shortcuts === 'string') native.receive(id, 'app-shortcuts-loaded', shortcuts)
          } catch (_) {
            hilog.warn(0x0100, 'AIRC', 'Could not load app shortcuts')
          }
        } else if (kind === 'theme-save') {
          this.saveTheme(data)
        } else if (kind === 'mouse-gyro-start') {
          if (this.pageVisible) this.mouseMotion.start(id, (sample: string) => native.receive(id, 'mouse-gyro-sample', sample))
        } else if (kind === 'mouse-gyro-stop') {
          this.mouseMotion.stop(id)
        } else if (kind === 'volume-keys-save') {
          this.saveSetting('remote_volume_keys', data === 'true' ? 'true' : 'false')
        } else if (kind === 'volume-keys-listen') {
          this.setVolumeKeySubscription(data === 'true')
        } else if (kind === 'key-haptics-save') {
          this.saveSetting('remote_key_haptics', data === 'true' ? 'true' : 'false')
        } else if (kind === 'key-haptics-pulse') {
          this.pulseRemoteKey(Number(data))
        } else if (kind === 'key-haptics-stop') {
          this.stopRemoteKeyVibration()
        } else if (kind === 'keep-awake-save') {
          this.saveSetting('remote_keep_awake', data === 'true' ? 'true' : 'false')
        } else if (kind === 'keep-screen-on') {
          this.screenOnRequested = data === 'true'
          this.updateKeepScreenOn()
        } else if (kind === 'tv-input-paste-open') {
          if (this.pageVisible && !this.phonePasteId) this.phonePasteId = id
          else native.receive(id, 'tv-input-paste-cancelled', '')
        } else if (kind === 'tv-input-modes-save') {
          this.saveSetting('tv_input_ime_devices', data)
        } else if (kind === 'prefer-root-save') {
          this.saveRootPreference(id, data)
        } else if (kind === 'device-history-save') {
          this.saveSetting('device_history', data)
        } else if (kind === 'device-discovery-start' || kind === 'device-discovery-recovery-start') {
          this.runtimeNetworkMonitor.start((): void => {
            native.receive(id, 'device-discovery-network-changed', '')
          })
          try {
            this.runtimeDiscovery.start(context, data, (payload: string): void => {
              native.receive(id, 'device-discovery-results', payload)
            })
          } catch (_) {
            native.receive(id, 'device-discovery-error', '无法发现局域网服务')
          }
          if (kind === 'device-discovery-start') {
            try {
              this.adbDiscovery.start(context, '_adb-tls-connect._tcp', (payload: string): void => {
                native.receive(id, 'device-discovery-wireless-adb', payload)
              })
            } catch (_) {
              native.receive(id, 'device-discovery-wireless-adb-error', '无法发现无线调试设备')
            }
            try {
              this.tcpAdbDiscovery.start(context, '_adb._tcp', (payload: string): void => {
                native.receive(id, 'device-discovery-tcp-adb', payload)
              }, true)
            } catch (_) {
              native.receive(id, 'device-discovery-tcp-adb-error', '无法发现 TCP ADB 公告')
            }
          }
        } else if (kind === 'device-discovery-stop') {
          this.runtimeNetworkMonitor.stop()
          this.runtimeDiscovery.stop()
          this.adbDiscovery.stop()
          this.tcpAdbDiscovery.stop()
          this.runtimeSubnetScan.stop()
        } else if (kind === 'device-subnet-scan') {
          const options = JSON.parse(data) as SubnetScanOptions
          this.runtimeSubnetScan.scan(options, (result: RuntimeAdvertisement): void => {
            native.receive(id, 'device-discovery-probe', JSON.stringify(result))
          }, (result: AdbProbeResult): void => {
            native.receive(id, 'device-discovery-adb', JSON.stringify(result))
          }, (hostCount: number): void => {
            native.receive(id, 'device-discovery-scan-scope', String(hostCount))
          }).then((status: string) => native.receive(id, 'device-discovery-scan-ended', status))
            .catch(() => native.receive(id, 'device-discovery-scan-ended', '无法扫描当前局域网'))
        } else if (kind === 'mirror-quality-save') {
          if (['FLUENT', 'BALANCED', 'CLEAR'].includes(data)) this.saveSetting('mirror_quality', data)
        } else if (kind === 'mirror-transparency-save') {
          this.saveSetting('mirror_transparency', data)
        } else if (kind === 'connect') {
          this.runtime.connect(data, (event: string, payload: string) => native.receive(id, event, payload), undefined, id)
        } else if (kind === 'device-diagnostic-start') {
          const diagnostic = this.diagnosticRuntime
          const host = data.slice(0, data.lastIndexOf(':'))
          if (!/^\d+(\.\d+){3}$/.test(host)) {
            connection.getAddressesByName(host).then((addresses: connection.NetAddress[]): void => {
              native.receive(id, 'device-diagnostic-addresses', JSON.stringify(addresses.map(address => address.address)))
            }).catch(() => {})
          }
          diagnostic.connect(data, (event: string, payload: string): void => {
            if (event === 'connected' || event === 'error') {
              native.receive(id, 'device-diagnostic-' + event, payload)
              diagnostic.close()
            }
          }, (payload: string): void => {
            native.receive(id, 'device-diagnostic-http', payload)
          })
        } else if (kind === 'device-diagnostic-stop') {
          this.diagnosticRuntime.close()
        } else if (kind === 'send') {
          const request = JSON.parse(data) as SessionRequest
          this.runtime.send(request.session, request.payload)
            .catch((error: Error) => native.receive(id, 'error', error.message))
        } else if (kind === 'file-routine-match') {
          try {
            native.receive(id, 'file-result', this.matchesRoutineEvidence(data).toString())
          } catch (error) {
            native.receive(id, 'file-error', (error as Error).message || '无法读取界面条件')
          }
        } else if (kind === 'file-routine-read') {
          this.readRoutineFile(context, data).then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法读取快捷操作'))
        } else if (kind === 'file-routine-save') {
          this.routineWrites = this.routineWrites.then(() => this.saveRoutineFile(context, id, data)).catch(() => {
            hilog.warn(0x0100, 'AIRC', 'Could not persist shortcuts')
          })
        } else if (kind === 'file-catalog-history-read') {
          try {
            const history = this.settings?.getSync('catalog_history', '[]')
            native.receive(id, 'file-result', typeof history === 'string' ? history : '[]')
          } catch (_) {
            native.receive(id, 'file-result', '[]')
          }
        } else if (kind === 'file-catalog-history-save') {
          this.saveSetting('catalog_history', data)
        } else if (kind === 'file-catalog-scan') {
          scanBarcode.startScanForResult(context, { scanTypes: [scanCore.ScanType.QR_CODE] }).then((result: scanBarcode.ScanResult) => {
            native.receive(id, 'file-result', JSON.stringify(result.originalValue))
          }).catch((error: Error) => {
            const code = (error as BusinessError).code
            if (code === 1000500002) native.receive(id, 'file-result', '')
            else native.receive(id, 'file-error', '无法打开扫码或读取二维码')
          })
        } else if (kind === 'file-catalog-document') {
          try {
            native.receive(id, 'file-result', this.catalog.document(data))
          } catch (_) {
            native.receive(id, 'file-error', '二维码应用列表格式无效')
          }
        } else if (kind === 'file-catalog-load') {
          this.catalog.load(id, data).then((result: string) => native.receive(id, 'file-result', result))
            .catch((error: Error) => native.receive(id, 'file-error', error.message || '无法读取应用列表'))
        } else if (kind === 'file-catalog-icon') {
          this.catalog.icon(id, data).then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法读取图标'))
        } else if (kind === 'file-catalog-cancel') {
          this.catalog.cancel(id)
        } else if (kind === 'file-text-encode') {
          try {
            native.receive(id, 'file-result', this.uploads.encodeText(id, data))
          } catch (error) {
            native.receive(id, 'file-error', (error as Error).message || '无法编码草稿')
          }
        } else if (kind === 'file-text-save') {
          this.uploads.saveText(this.runtime.connectedAddress(), id, data)
            .then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法保存文本文件'))
        } else if (kind === 'file-upload-select') {
          this.uploads.select(context, id).then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法读取所选文件'))
        } else if (kind === 'file-upload-shared') {
          this.selectSharedUpload(id, data).then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法读取分享文件，请重新分享。'))
        } else if (kind === 'share-file-remove') {
          incomingShare.removeFile(data)
        } else if (kind === 'file-upload-hash') {
          this.uploads.hash(id, data, (count: number) => native.receive(id, 'file-progress', count.toString()))
            .then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '计算文件摘要失败'))
        } else if (kind === 'file-upload-chunk') {
          this.uploads.send(this.runtime.connectedAddress(), id, data)
            .then((result: string) => native.receive(id, 'file-result', result))
            .catch(() => native.receive(id, 'file-error', '无法推送文件，请检查连接和目标路径'))
        } else if (kind === 'file-upload-cancel') {
          this.uploads.cancel(id)
        } else if (kind === 'file-upload-retain-sources') {
          this.uploads.retainSources(data)
        } else if (kind === 'file-upload-clear') {
          this.uploads.clear()
        } else if (kind === 'file-player-open') {
          try {
            this.openFilePlayer(id, data)
          } catch (error) {
            native.receive(id, 'file-error', (error as Error).message || '无法打开播放器')
          }
        } else if (kind === 'file-player-frame' && id === this.filePlayerId) {
          const frame = JSON.parse(data) as FilePlayerFrame
          const ui = this.getUIContext()
          const next: FilePlayerFrame = {
            x: ui.px2vp(frame.x), y: ui.px2vp(frame.y), width: ui.px2vp(frame.width), height: ui.px2vp(frame.height),
          }
          const current = this.filePlayerFrame
          if (next.x !== current.x || next.y !== current.y ||
            next.width !== current.width || next.height !== current.height) this.filePlayerFrame = next
        } else if (kind === 'file-player-command' && id === this.filePlayerId && this.filePlayback.ready) {
          this.controlFilePlayer(data)
        } else if (kind === 'file-player-seek' && id === this.filePlayerId && this.filePlayback.ready) {
          const millis = Number(data)
          if (Number.isFinite(millis)) this.seekFilePlayer(millis)
        } else if (kind === 'file-player-close') {
          if (id === this.filePlayerId) this.closeFilePlayer()
        } else if (kind === 'file-preview') {
          this.runtime.readFilePreview(id, data).then((result: string) => {
            native.receive(id, 'file-result', result)
          }).catch((error: Error) => native.receive(id, 'file-error', error.message || '无法预览文件'))
        } else if (kind === 'file-album-cover') {
          this.runtime.readAlbumCover(id, data).then((result: string) => {
            native.receive(id, 'file-result', result)
          }).catch(() => native.receive(id, 'file-error', '无法读取音频封面'))
        } else if (kind === 'file-video-thumbnail') {
          this.runtime.readVideoThumbnail(id, data, context.cacheDir).then((result: string) => {
            native.receive(id, 'file-result', result)
          }).catch(() => native.receive(id, 'file-error', '无法读取视频首帧'))
        } else if (kind === 'file-preview-cancel') {
          this.runtime.cancelScreenshot(id)
        } else if (kind === 'file-download') {
          this.downloads.fetch(context, this.runtime.connectedAddress(), id, data, (bytes: number) => {
            native.receive(id, 'file-progress', bytes.toString())
          }).then(() => native.receive(id, 'file-result', '')).catch(() => {
            native.receive(id, 'file-error', '下载失败，未保留未验证的文件')
          })
        } else if (kind === 'file-download-blocks') {
          this.downloads.fetchRanges(context, this.runtime.connectedAddress(), id, data, (bytes: number) => {
            native.receive(id, 'file-progress', bytes.toString())
          }).then(() => native.receive(id, 'file-result', '')).catch((error: Error) => {
            native.receive(id, 'file-error', error.message || '分块下载失败')
          })
        } else if (kind === 'file-download-cancel') {
          this.downloads.cancel(id)
        } else if (kind === 'file-zip') {
          this.downloads.zip(context, id, data).then(() => native.receive(id, 'file-result', '')).catch(() => {
            native.receive(id, 'file-error', '无法打包 ZIP，请检查本机可用空间')
          })
        } else if (kind === 'file-export-folder') {
          this.downloads.exportFolder(context, data, (count: number) => {
            native.receive(id, 'file-progress', count.toString())
          }).then(() => native.receive(id, 'file-result', '')).catch(() => {
            native.receive(id, 'file-error', '无法保存到该目录，可重试剩余文件或逐个保存')
          })
        } else if (kind === 'file-export') {
          this.downloads.export(context, id, data).then((saved: boolean) => {
            native.receive(id, 'file-result', saved ? 'saved' : '')
          }).catch(() => native.receive(id, 'file-error', '无法保存文件'))
        } else if (kind === 'file-drop') {
          this.downloads.drop(id)
        } else if (kind === 'preview-open') {
          this.runtime.readPreview(id, data, (chunk: string) => native.receive(id, 'preview-chunk', chunk)).then(() => {
            native.receive(id, 'preview-end', '')
          }).catch(() => {
            native.receive(id, 'preview-error', '无法读取连续预览')
          })
        } else if (kind === 'preview-cancel') {
          this.runtime.cancelPreview(id)
        } else if (kind === 'mirror-surface-open') {
          if (this.pageVisible && !this.mirrorSurfaceId && !this.mirrorReader) {
            this.mirrorRequest = JSON.parse(data) as MirrorRequest
            this.mirrorWidth = 0
            this.mirrorHeight = 0
            this.mirrorFullscreen = false
            this.mirrorFrame = { x: 0, y: 0, width: 0, height: 0 }
            this.mirrorSurfaceId = id
          } else if (this.mirrorSurfaceId !== id) {
            native.receive(id, 'mirror-surface-closed', '')
          }
        } else if (kind === 'mirror-fullscreen' && id === this.mirrorSurfaceId) {
          this.mirrorFullscreen = data === 'true'
        } else if (kind === 'mirror-frame' && id === this.mirrorSurfaceId) {
          const frame = JSON.parse(data) as FilePlayerFrame
          const ui = this.getUIContext()
          const next: FilePlayerFrame = {
            x: ui.px2vp(frame.x), y: ui.px2vp(frame.y),
            width: ui.px2vp(frame.width), height: ui.px2vp(frame.height),
          }
          const current = this.mirrorFrame
          if (next.x !== current.x || next.y !== current.y ||
            next.width !== current.width || next.height !== current.height) this.mirrorFrame = next
        } else if (kind === 'mirror-touch' && this.mirrorSurfaceId === id && data.length === 44) {
          this.adb?.mirrorTouch(new util.Base64Helper().decodeSync(data))
        } else if (kind === 'mirror-surface-close' && this.mirrorSurfaceId === id) {
          const adb = this.adb
          if (adb) {
            adb.finishMirrorInput().finally(() => {
              if (this.mirrorSurfaceId === id) this.closeMirrorSurface()
            })
          } else {
            this.closeMirrorSurface()
          }
        } else if (kind === 'screenshot') {
          this.runtime.screenshot(id, data).then((result: string) => {
            native.receive(id, 'screenshot-result', result)
          }).catch((error: Error) => {
            native.receive(id, 'screenshot-error', error.message)
          })
        } else if (kind === 'screenshot-save') {
          this.saveScreenshot(context, data).then((saved: boolean) => {
            native.receive(id, 'screenshot-export-result', saved ? '已保存 PNG' : '')
          }).catch(() => {
            native.receive(id, 'screenshot-export-error', '无法保存 PNG')
          })
        } else if (kind === 'screenshot-share') {
          this.shareScreenshot(context, data).then(() => {
            native.receive(id, 'screenshot-export-result', '')
          }).catch(() => {
            native.receive(id, 'screenshot-export-error', '无法打开截图分享面板')
          })
        } else if (kind === 'screenshot-cancel') {
          this.runtime.cancelScreenshot(id)
        } else if (kind === 'close') {
          this.closeFilePlayer()
          this.uploads.cancelRequests()
          this.downloads.cancelRequests()
          this.runtime.close()
        }
      })
      this.loadAppInfo(context)
      incomingShare.bind((kind: string, value: string, token: string) => native.receive(token, kind, value))
    } catch (error) {
      this.errorMessage = '无法启动遥控器：' + (error as Error).message
    }
  }

  private async selectSharedUpload(id: string, token: string): Promise<string> {
    return this.uploads.selectShared(incomingShare.sharedFile(token), id)
  }

  private matchesRoutineEvidence(payload: string): boolean {
    const evidence = JSON.parse(payload) as RoutineEvidence
    if (evidence.xml.length > 128 * 1024 || /<!DOCTYPE|<!ENTITY/i.test(evidence.xml)) {
      throw new Error('界面树过大或包含文档类型和实体声明')
    }
    const bytes = new util.TextEncoder().encodeInto(evidence.xml)
    const buffer = new ArrayBuffer(bytes.byteLength)
    new Uint8Array(buffer).set(bytes)
    const parser = new xml.XmlPullParser(buffer, 'utf-8')
    let matched = false
    parser.parseXml({
      supportDoctype: false,
      attributeWithTagCallbackFunction: (tag: string, key: string, value: string): boolean => {
        if (tag === 'node' && ['text', 'content-desc', 'resource-id'].includes(key) && value.includes(evidence.query)) {
          matched = true
        }
        return true
      },
    })
    return matched
  }

  private routinePath(context: common.UIAbilityContext, key: string): string {
    if (key !== 'routines' && key !== 'history') throw new Error('无效的存储文件')
    return context.filesDir + '/quick-' + key + '.json'
  }

  private async readRoutineFile(context: common.UIAbilityContext, key: string): Promise<string> {
    await this.routineWrites
    const path = this.routinePath(context, key)
    if (!(await fileIo.access(path))) return ''
    return fileIo.readText(path)
  }

  private async saveRoutineFile(context: common.UIAbilityContext, key: string, value: string): Promise<void> {
    const path = this.routinePath(context, key)
    const temp = path + '.tmp'
    const file = await fileIo.open(temp, fileIo.OpenMode.CREATE | fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC)
    try {
      const bytes = new util.TextEncoder().encodeInto(value)
      let offset = 0
      while (offset < bytes.byteLength) {
        const count = await fileIo.write(file.fd, bytes.slice(offset).buffer)
        if (count <= 0) throw new Error('未能保存快捷操作')
        offset += count
      }
    } finally {
      await fileIo.close(file)
    }
    await fileIo.rename(temp, path)
  }

  private async saveScreenshot(context: common.UIAbilityContext, encoded: string): Promise<boolean> {
    if (this.exportingScreenshot) throw new Error('正在保存截图')
    if (encoded.length > Math.ceil(16 * 1024 * 1024 / 3) * 4) throw new Error('截图过大')
    this.exportingScreenshot = true
    try {
      const options = new picker.DocumentSaveOptions()
      options.newFileNames = ['airc-screenshot-' + Date.now() + '.png']
      options.fileSuffixChoices = ['PNG|.png']
      const uris = await new picker.DocumentViewPicker(context).save(options)
      if (uris.length === 0) return false
      await this.writeScreenshot(uris[0], encoded, fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC)
      return true
    } finally {
      this.exportingScreenshot = false
    }
  }

  private async shareScreenshot(context: common.UIAbilityContext, encoded: string): Promise<void> {
    if (this.exportingScreenshot) throw new Error('截图正在导出')
    if (encoded.length > Math.ceil(16 * 1024 * 1024 / 3) * 4) throw new Error('截图过大')
    this.exportingScreenshot = true
    let path: string | undefined
    try {
      const directory = context.cacheDir + '/screenshot-share'
      try {
        await fileIo.mkdir(directory)
      } catch (error) {
        if ((error as BusinessError).code !== 13900015) throw error as Error
      }
      const previous = (await fileIo.listFile(directory))
        .filter(name => /^airc-screenshot-[0-9]+\.png$/.test(name)).sort()
      for (const name of previous.slice(0, Math.max(0, previous.length - 7))) {
        await fileIo.unlink(directory + '/' + name)
      }
      path = directory + '/airc-screenshot-' + Date.now() + '.png'
      await this.writeScreenshot(path, encoded, fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.CREATE | fileIo.OpenMode.TRUNC)
      const data = new systemShare.SharedData({
        utd: uniformTypeDescriptor.UniformDataType.PNG,
        uri: fileUri.getUriFromPath(path),
      })
      await new systemShare.ShareController(data).show(context, {
        previewMode: systemShare.SharePreviewMode.DETAIL,
        selectionMode: systemShare.SelectionMode.SINGLE,
      })
    } catch (error) {
      if (path) {
        try { await fileIo.unlink(path) } catch (_) {}
      }
      throw error as Error
    } finally {
      this.exportingScreenshot = false
    }
  }

  private async writeScreenshot(path: string, encoded: string, flags: number): Promise<void> {
    const png = new util.Base64Helper().decodeSync(encoded)
    const file = await fileIo.open(path, flags)
    try {
      let offset: number = 0
      while (offset < png.length) {
        const chunk = png.slice(offset, offset + 256 * 1024)
        const written = await fileIo.write(file.fd, chunk.buffer)
        if (written <= 0 || written > chunk.length) throw new Error('写入 PNG 失败')
        offset += written
      }
    } finally {
      await fileIo.close(file)
    }
  }

  private volumeKeySubscriptions: ((event: KeyEvent) => void)[] = []

  private setVolumeKeySubscription(enabled: boolean): void {
    if (enabled && this.pageVisible) {
      if (this.volumeKeySubscriptions.length > 0) return
      const hasRelease = deviceInfo.sdkApiVersion >= 21
      try {
        this.subscribeVolumeKey(KeyCode.KEYCODE_VOLUME_UP, 'volume_up', hasRelease)
        this.subscribeVolumeKey(KeyCode.KEYCODE_VOLUME_DOWN, 'volume_down', hasRelease)
      } catch (error) {
        this.setVolumeKeySubscription(false)
        hilog.warn(0x0100, 'AIRC', 'Could not subscribe to volume keys: %{public}d', (error as BusinessError).code)
      }
      return
    }
    const callbacks = this.volumeKeySubscriptions
    this.volumeKeySubscriptions = []
    callbacks.forEach((callback) => {
      try {
        inputConsumer.off('keyPressed', callback)
      } catch (error) {
        hilog.warn(0x0100, 'AIRC', 'Could not unsubscribe from a volume key: %{public}d', (error as BusinessError).code)
      }
    })
  }

  private subscribeVolumeKey(code: KeyCode, remoteKey: string, hasRelease: boolean): void {
    const callback = (event: KeyEvent): void => {
      if (!this.pageVisible || !this.volumeKeySubscriptions.includes(callback)) return
      if (event.action === Action.DOWN) {
        native.receive(remoteKey, 'volume-key-event', hasRelease ? 'down' : 'tap')
      } else if (hasRelease && (event.action === Action.UP || event.action === Action.CANCEL)) {
        native.receive(remoteKey, 'volume-key-event', event.action === Action.UP ? 'up' : 'cancel')
      }
    }
    inputConsumer.on('keyPressed', { key: code, action: hasRelease ? 2 : 1, isRepeat: !hasRelease }, callback)
    this.volumeKeySubscriptions.push(callback)
  }

  private keyVibrationUntil: number = 0

  private pulseRemoteKey(duration: number): void {
    if (!this.pageVisible) return
    try {
      this.keyVibrationUntil = Date.now() + duration
      vibrator.startVibration({ type: 'time', duration }, { usage: 'touch' }).catch(() => {})
    } catch (_) {
      this.keyVibrationUntil = 0
    }
  }

  private stopRemoteKeyVibration(): void {
    if (Date.now() >= this.keyVibrationUntil) return
    this.keyVibrationUntil = 0
    try {
      vibrator.stopVibration(vibrator.VibratorStopMode.VIBRATOR_STOP_MODE_TIME).catch(() => {})
    } catch (_) {
      // Unsupported devices can still send remote key events.
    }
  }

  private loadAppInfo(context: common.UIAbilityContext): void {
    try {
      this.settings = preferences.getPreferencesSync(context, { name: 'airc_settings' })
      const mode = this.settings.getSync('appearance', 'SYSTEM')
      if (typeof mode === 'string') native.receive('', 'theme-loaded', mode)
      const volumeKeys = this.settings.getSync('remote_volume_keys', 'true')
      if (typeof volumeKeys === 'string') native.receive('', 'volume-keys-loaded', volumeKeys)
      const voiceReceiver = this.settings.getSync('voice_receiver', '')
      if (typeof voiceReceiver === 'string' && voiceReceiver) native.receive('', 'voice-receiver-loaded', voiceReceiver)
      const keyHaptics = this.settings.getSync('remote_key_haptics', 'true')
      if (typeof keyHaptics === 'string') native.receive('', 'key-haptics-loaded', keyHaptics)
      native.receive('', 'file-folder-export-capability',
        (deviceInfo.sdkApiVersion >= 26).toString())
      const keepAwake = this.settings.getSync('remote_keep_awake', 'false')
      if (typeof keepAwake === 'string') native.receive('', 'keep-awake-loaded', keepAwake)
      const imeDevices = this.settings.getSync('tv_input_ime_devices', '[]')
      if (typeof imeDevices === 'string') native.receive('', 'tv-input-modes-loaded', imeDevices)
      const history = this.settings.getSync('device_history', '[]')
      if (typeof history === 'string') native.receive('', 'device-history-loaded', history)
      const preferRoot = this.settings.getSync('prefer_root', '')
      if (typeof preferRoot === 'string') native.receive('', 'prefer-root-loaded', preferRoot)
      const mirrorQuality = this.settings.getSync('mirror_quality', '')
      if (typeof mirrorQuality === 'string') native.receive('', 'mirror-quality-loaded', mirrorQuality)
      const mirrorTransparency = this.settings.getSync('mirror_transparency', '')
      if (typeof mirrorTransparency === 'string') native.receive('', 'mirror-transparency-loaded', mirrorTransparency)
    } catch (_) {
      hilog.warn(0x0100, 'AIRC', 'Appearance settings are unavailable')
    }
    try {
      const bundle = bundleManager.getBundleInfoForSelfSync(bundleManager.BundleFlag.GET_BUNDLE_INFO_DEFAULT)
      native.receive('', 'app-version', `${bundle.versionName} (${bundle.versionCode})`)
    } catch (_) {
      hilog.warn(0x0100, 'AIRC', 'Application version is unavailable')
    }
  }

  private saveTheme(mode: string): void {
    if (['SYSTEM', 'LIGHT', 'DARK'].includes(mode)) this.saveSetting('appearance', mode)
  }

  private async saveRootPreference(id: string, value: string): Promise<void> {
    const settings = this.settings
    if (!settings || (value !== 'true' && value !== 'false')) {
      native.receive(id, 'prefer-root-saved', 'false')
      return
    }
    try {
      const previous = settings.getSync('prefer_root', '')
      settings.putSync('prefer_root', value)
      try {
        await settings.flush()
      } catch (_) {
        settings.putSync('prefer_root', previous)
        throw new Error('Could not persist runtime privileges')
      }
      native.receive(id, 'prefer-root-saved', 'true')
    } catch (_) {
      native.receive(id, 'prefer-root-saved', 'false')
    }
  }

  private saveSetting(key: string, value: string): void {
    if (!this.settings) return
    try {
      this.settings.putSync(key, value)
      this.settings.flush().catch(() => {
        hilog.warn(0x0100, 'AIRC', 'Could not persist settings')
      })
    } catch (_) {
      hilog.warn(0x0100, 'AIRC', 'Could not save settings')
    }
  }

  private updateKeepScreenOn(): void {
    this.screenOnWrites = this.screenOnWrites.then(async () => {
      const appWindow = this.mainWindow
      const enabled = this.pageVisible && this.screenOnRequested
      if (!appWindow || this.screenOnApplied === enabled) return
      await appWindow.setWindowKeepScreenOn(enabled)
      this.screenOnApplied = enabled
    }).catch(() => {
      hilog.warn(0x0100, 'AIRC', 'Could not update screen-on preference')
    })
  }

  build() {
    Stack({ alignContent: Alignment.Center }) {
      if (this.controller) {
        Compose({
          controller: this.controller,
          libraryName: 'entry',
          bgColor: Color.Transparent,
          onBackPressed: () => this.handleBack()
        }).visibility(this.documentationUrl ? Visibility.Hidden : Visibility.Visible)
          .accessibilityLevel(this.phonePasteId ? 'no-hide-descendants' : 'auto')
          .zIndex(this.mirrorSurfaceId && this.mirrorFullscreen ? 2 : 0)
      } else {
        Text(this.errorMessage)
      }
      if (this.documentationUrl && this.documentationController) {
        ProjectDocumentationView({
          url: this.documentationUrl,
          title: this.documentationTitle,
          dark: this.documentationDark,
          controller: this.documentationController,
          back: () => this.backDocumentation(),
          close: () => this.closeDocumentation()
        }).zIndex(3)
      }
      if (this.filePlayerUrl) {
        ForEach([this.filePlayerId], (id: string) => {
          this.filePlayerSurface(id)
        }, (id: string) => id)
      }
      if (this.mirrorSurfaceId) {
        ForEach([this.mirrorSurfaceId], (id: string) => {
          Column() {
            Blank().width('100%').height(this.mirrorFullscreen ? 72 : 0)
            Stack() {
              MirrorVideoSurface({ onReady: (ready: boolean): void => {
                if (this.mirrorSurfaceId !== id) return
                if (ready) this.startMirror()
                else this.closeMirrorSurface()
              }, inlineTouch: !this.mirrorFullscreen, onInlineTouch: (packet: string): void => {
                if (this.mirrorSurfaceId === id) native.receive(id, 'mirror-inline-touch', packet)
              } }).width(this.mirrorDisplayWidth()).height(this.mirrorDisplayHeight())
            }.width('100%').layoutWeight(1).onAreaChange((_: Area, area: Area) => {
              if (this.mirrorSurfaceId === id) {
                this.mirrorAreaWidth = Number(area.width)
                this.mirrorAreaHeight = Number(area.height)
              }
            })
          }.width(this.mirrorFullscreen ? '100%' : Math.max(1, this.mirrorFrame.width))
            .height(this.mirrorFullscreen ? '100%' : Math.max(1, this.mirrorFrame.height))
            .position({ x: this.mirrorFullscreen ? 0 : this.mirrorFrame.x, y: this.mirrorFullscreen ? 0 : this.mirrorFrame.y })
            .opacity(this.mirrorFullscreen || (this.mirrorFrame.width > 0 && this.mirrorFrame.height > 0) ? 1 : 0)
            .backgroundColor(Color.Black).hitTestBehavior(this.mirrorFullscreen ? HitTestMode.None : HitTestMode.Transparent)
            .accessibilityLevel('no').zIndex(1)
        }, (id: string) => id)
      }
      if (this.phonePasteId) {
        Stack({ alignContent: Alignment.Center }) {
          Row() {}.width('100%').height('100%').backgroundColor('#66000000').onClick(() => {})
          Column({ space: 16 }) {
            Text('粘贴手机剪贴板').fontSize(20).fontColor(Color.Black)
            Text('粘贴到电视输入草稿').fontColor(Color.Black)
            PasteButton()
              .padding({ top: 12, bottom: 12, left: 24, right: 24 })
              .onClick((_event: ClickEvent, result: PasteButtonOnClickResult) => {
                const id = this.phonePasteId
                if (result === PasteButtonOnClickResult.SUCCESS) this.readPhonePaste(id)
                else this.finishPhonePaste(id, 'tv-input-paste-cancelled')
              })
            Button('取消').height(48).onClick(() => this.finishPhonePaste(this.phonePasteId, 'tv-input-paste-cancelled'))
          }.padding(20).backgroundColor(Color.White).borderRadius(8)
        }.width('100%').height('100%').zIndex(4)
      }

    }.width('100%').height('100%')
  }

  private finishPhonePaste(id: string, result: string, data: string = ''): void {
    if (!id || this.phonePasteId !== id) return
    this.phonePasteId = ''
    this.phonePasteReading = false
    native.receive(id, result, data)
  }

  private async readPhonePaste(id: string): Promise<void> {
    if (!id || id !== this.phonePasteId || this.phonePasteReading) return
    this.phonePasteReading = true
    try {
      const data = await pasteboard.getSystemPasteboard().getData()
      const text = data.getPrimaryText()
      if (!text) this.finishPhonePaste(id, 'tv-input-paste-error', '剪贴板没有可粘贴的文字')
      else this.finishPhonePaste(id, 'tv-input-paste-text', JSON.stringify(text))
    } catch (_) {
      this.finishPhonePaste(id, 'tv-input-paste-error', '无法读取手机剪贴板')
    }
  }

  onPageShow(): void {
    this.pageVisible = true
    this.updateKeepScreenOn()
    this.controller?.onPageShow()
    native.receive('', 'page-active', 'true')
  }

  onPageHide(): void {
    this.pageVisible = false
    this.mouseMotion.stop()
    this.finishPhonePaste(this.phonePasteId, 'tv-input-paste-cancelled')
    this.setVolumeKeySubscription(false)
    this.stopRemoteKeyVibration()
    this.updateKeepScreenOn()
    this.diagnosticRuntime.close()
    this.runtimeNetworkMonitor.stop()
    this.runtimeDiscovery.stop()
    this.adbDiscovery.stop()
    this.tcpAdbDiscovery.stop()
    this.runtimeSubnetScan.stop()
    if (this.filePlayerId) this.filePlayerController.pause()
    this.closeMirrorSurface()
    native.receive('', 'page-active', 'false')
    this.controller?.onPageHide()
  }
  private clearPairingQr(id: string): void {
    if (!id || this.pairingQrRequest !== id) return
    this.pairingQrRequest = ''
    native.receive(id, 'adb-qr-hidden', '')
  }

  private async showPairingQr(id: string, content: string): Promise<void> {
    let packer: image.ImagePacker | undefined
    let pixels: image.PixelMap | undefined
    try {
      packer = image.createImagePacker()
      pixels = await generateBarcode.createBarcode(content, {
        scanType: scanCore.ScanType.QR_CODE, width: 320, height: 320, margin: 10,
        level: generateBarcode.ErrorCorrectionLevel.LEVEL_M,
      })
      const png = await packer.packing(pixels, { format: 'image/png', quality: 100 })
      if (this.pairingQrRequest === id) {
        native.receive(id, 'adb-qr-image', new util.Base64Helper().encodeToStringSync(new Uint8Array(png)))
      }
    } catch (_) {
      if (this.pairingQrRequest !== id) return
      this.clearPairingQr(id)
      native.receive(id, 'adb-error', '无法生成无线配对二维码')
      this.adb?.close()
    } finally {
      await pixels?.release()
      await packer?.release()
    }
  }

  @Builder
  private filePlayerSurface(id: string) {
    Video({ src: this.filePlayerUrl, controller: this.filePlayerController })
      .autoPlay(false)
      .controls(false)
      .objectFit(ImageFit.Contain)
      .width(Math.max(1, this.filePlayerFrame.width))
      .height(Math.max(1, this.filePlayerFrame.height))
      .position({ x: this.filePlayerFrame.x, y: this.filePlayerFrame.y })
      .opacity(this.filePlayerFrame.width > 0 && this.filePlayerFrame.height > 0 ? 1 : 0)
      .hitTestBehavior(HitTestMode.None)
      .accessibilityLevel('no')
      .zIndex(1)
      .onPrepared((event) => {
        if (id !== this.filePlayerId) return
        this.filePlayback.ready = true
        this.filePlayback.duration = Math.round(event.duration * 1000)
        this.reportFilePlayback(id)
      })
      .onStart(() => {
        if (id !== this.filePlayerId) return
        if (!this.pageVisible) this.filePlayerController.pause()
        else this.filePlayback.playing = true
        this.reportFilePlayback(id)
      })
      .onPause(() => {
        if (id !== this.filePlayerId) return
        this.filePlayback.playing = false
        this.reportFilePlayback(id)
      })
      .onFinish(() => {
        if (id !== this.filePlayerId) return
        this.filePlayback.playing = false
        this.filePlayback.position = this.filePlayback.duration
        this.reportFilePlayback(id)
      })
      .onUpdate((event) => this.updateFilePosition(id, event.time))
      .onSeeked((event) => this.updateFilePosition(id, event.time))
      .onError(() => {
        if (id !== this.filePlayerId) return
        this.filePlayback.ready = false
        this.filePlayback.playing = false
        this.filePlayback.error = '无法播放此文件，可下载后用其他播放器打开。'
        this.reportFilePlayback(id)
      })
  }

  private updateFilePosition(id: string, seconds: number): void {
    if (id !== this.filePlayerId || !Number.isFinite(seconds)) return
    this.filePlayback.position = Math.max(0, Math.round(seconds * 1000))
    this.reportFilePlayback(id)
  }

  private reportFilePlayback(id: string): void {
    native.receive(id, 'file-player-state', JSON.stringify(this.filePlayback))
  }

  private seekFilePlayer(position: number): void {
    const target = Math.max(0, Math.min(position, this.filePlayback.duration))
    this.filePlayerController.setCurrentTime(target / 1000)
    this.filePlayback.position = target
    this.reportFilePlayback(this.filePlayerId)
  }

  private controlFilePlayer(action: string): void {
    if (action === 'play' && this.pageVisible) {
      if (this.filePlayback.duration > 0 && this.filePlayback.position >= this.filePlayback.duration) this.seekFilePlayer(0)
      this.filePlayerController.start()
    } else if (action === 'pause' || action === 'stop') {
      this.filePlayerController.pause()
      if (action === 'stop') this.seekFilePlayer(0)
    }
  }

  private openFilePlayer(id: string, payload: string): void {
    const source = JSON.parse(payload) as FilePlayerSource
    if (!/^\/media\/[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(source.path)) {
      throw new Error('播放资源地址无效')
    }
    const url = 'http://' + this.runtime.connectedAddress() + source.path
    this.closeFilePlayer()
    this.filePlayerController = new VideoController()
    this.filePlayback = { ready: false, playing: false, position: 0, duration: 0 }
    this.filePlayerId = id
    this.filePlayerUrl = url
  }

  private closeFilePlayer(): void {
    const id = this.filePlayerId
    if (!id) return
    this.filePlayerId = ''
    this.filePlayerController.stop()
    this.filePlayerUrl = ''
    this.filePlayerFrame = { x: 0, y: 0, width: 0, height: 0 }
    native.receive(id, 'file-result', '')
  }

  private openDocumentation(context: common.UIAbilityContext, url: string, title: string = '项目文档'): void {
    if (this.documentationUrl || !url.startsWith('https://')) return
    const mode = this.settings?.getSync('appearance', 'SYSTEM')
    this.documentationDark = mode === 'DARK' || (mode !== 'LIGHT' &&
      context.config.colorMode === ConfigurationConstant.ColorMode.COLOR_MODE_DARK)
    this.documentationController = new webview.WebviewController()
    this.documentationTitle = title
    this.documentationUrl = url
  }

  private backDocumentation(): void {
    try {
      if (this.documentationController?.accessBackward()) {
        this.documentationController.backward()
        return
      }
    } catch (_) {
      // Back can arrive before ArkWeb attaches the controller.
    }
    this.closeDocumentation()
  }

  private closeDocumentation(): void {
    this.documentationUrl = ''
    this.documentationController = undefined
  }

  private handleBack(): boolean {
    if (this.phonePasteId) {
      this.finishPhonePaste(this.phonePasteId, 'tv-input-paste-cancelled')
      return true
    }
    if (this.documentationUrl) {
      this.backDocumentation()
      return true
    }
    if (this.mirrorSurfaceId) {
      if (!native.back()) this.closeMirrorSurface()
      return true
    }
    return native.back()
  }

  onBackPress(): boolean {
    return this.handleBack()
  }

  aboutToDisappear(): void {
    incomingShare.unbind()
    this.pageVisible = false
    this.mouseMotion.stop()
    this.finishPhonePaste(this.phonePasteId, 'tv-input-paste-cancelled')
    this.setVolumeKeySubscription(false)
    this.stopRemoteKeyVibration()
    this.updateKeepScreenOn()
    this.diagnosticRuntime.close()
    this.runtimeNetworkMonitor.stop()
    this.runtimeDiscovery.stop()
    this.adbDiscovery.stop()
    this.tcpAdbDiscovery.stop()
    this.runtimeSubnetScan.stop()
    this.closeFilePlayer()
    this.closeMirrorSurface()
    this.catalog.close()
    this.uploads.clear()
    this.downloads.clear()
    this.runtime.close()
    this.voice?.dispose()
    this.voice = undefined
    this.adb?.close()
    native.releaseTransport()
  }

  private closeMirrorSurface(): void {
    const id = this.mirrorSurfaceId
    if (id) {
      this.mirrorReader?.close()
      this.adb?.stopMirror()
      this.mirrorRequest = undefined
      this.mirrorSurfaceId = ''
      if (!this.mirrorReader) native.receive(id, 'mirror-surface-closed', '')
    }
  }

  private startMirror(): void {
    const id = this.mirrorSurfaceId
    const request = this.mirrorRequest
    const adb = this.adb
    if (!id || !request || !adb || this.mirrorReader) return
    const reader = new MirrorVideoReader((width: number, height: number): void => {
      if (this.mirrorSurfaceId === id) {
        this.mirrorWidth = width
        this.mirrorHeight = height
        native.receive(id, 'mirror-frame-size', `${width} × ${height}`)
      }
    })
    this.mirrorReader = reader
    const frames = setInterval(() => {
      if (native.mirrorRenderedFrames() > 0) {
        clearInterval(frames)
        if (this.mirrorSurfaceId === id) {
          native.receive(id, 'mirror-first-frame', `${this.mirrorWidth} × ${this.mirrorHeight}`)
        }
      }
    }, 100)
    adb.mirror(request, (chunk: Uint8Array) => reader.consume(chunk), (message: string) => {
      if (this.mirrorSurfaceId === id) {
        native.receive(id, 'mirror-progress', message)
      }
    }).catch((error: Error) => {
      if (this.mirrorSurfaceId === id) native.receive(id, 'mirror-error', error.message)
    }).finally(() => {
      clearInterval(frames)
      reader.close()
      this.mirrorReader = undefined
      if (this.mirrorSurfaceId === id) this.closeMirrorSurface()
      else native.receive(id, 'mirror-surface-closed', '')
    })
  }

  private mirrorDisplayWidth(): number | string {
    if (this.mirrorAreaWidth <= 0 || this.mirrorAreaHeight <= 0 || this.mirrorWidth <= 0) return '100%'
    return Math.min(this.mirrorAreaWidth, this.mirrorAreaHeight * this.mirrorWidth / this.mirrorHeight)
  }

  private mirrorDisplayHeight(): number | string {
    if (this.mirrorAreaWidth <= 0 || this.mirrorAreaHeight <= 0 || this.mirrorHeight <= 0) return '100%'
    return Math.min(this.mirrorAreaHeight, this.mirrorAreaWidth * this.mirrorHeight / this.mirrorWidth)
  }
}
