import { audio } from '@kit.AudioKit'
import { abilityAccessCtrl, bundleManager, common } from '@kit.AbilityKit'
import { webSocket } from '@kit.NetworkKit'
import { util } from '@kit.ArkTS'
import { hilog } from '@kit.PerformanceAnalysisKit'

type VoiceNotify = (id: string, event: string, value: string) => void

interface VoiceCaptureFormat {
  sampleRate: number
  channels: number
  sampleBytes: number
}

class CaptureSession {
  capturer?: audio.AudioCapturer
  setup: Promise<void> = Promise.resolve()
  stopped: boolean = false

  readonly id: string

  constructor(id: string) { this.id = id }
}

class SocketSession {
  readonly socket: webSocket.WebSocket = webSocket.createWebSocket()
  sends: Promise<void> = Promise.resolve()
  cancelling: boolean = false
  closing: boolean = false

  readonly id: string

  constructor(id: string) { this.id = id }
}

export class VoiceInput {
  private capture?: CaptureSession
  private connection?: SocketSession
  private permission?: Promise<void>
  private readonly base64: util.Base64Helper = new util.Base64Helper()

  private readonly context: common.UIAbilityContext
  private readonly notify: VoiceNotify

  constructor(context: common.UIAbilityContext, notify: VoiceNotify) {
    this.context = context
    this.notify = notify
  }

  handle(id: string, operation: string, value: string): void {
    switch (operation) {
      case 'voice-permission': this.requestPermission(id); break
      case 'voice-capture': this.startCapture(id, JSON.parse(value) as VoiceCaptureFormat); break
      case 'voice-stop-capture': this.stopCapture(id); break
      case 'voice-open': this.open(id, value); break
      case 'voice-text': this.send(id, value); break
      case 'voice-pcm': this.send(id, this.base64.decodeSync(value).buffer); break
      case 'voice-close': this.close(id); break
      case 'voice-delivered':
        hilog.info(0x0100, 'AIRCVoice', 'PCM drain acknowledged: %{public}s bytes', value)
        break
      case 'voice-failed':
        hilog.warn(0x0100, 'AIRCVoice', 'Voice failure: %{public}s', value)
        break
    }
  }

  dispose(): void {
    if (this.capture) this.stopCapture(this.capture.id)
    if (this.connection) this.close(this.connection.id)
  }

  private requestPermission(id: string): void {
    if (this.permission) {
      this.notify(id, 'voice-permission-result', 'PERMISSION_REQUEST')
      return
    }
    this.permission = this.permissionResult().then((result) => this.notify(id, 'voice-permission-result', result))
      .catch(() => this.notify(id, 'voice-permission-result', 'PERMISSION_REQUEST'))
      .finally(() => { this.permission = undefined })
  }

  private async permissionResult(): Promise<string> {
    const manager = abilityAccessCtrl.createAtManager()
    const permission = 'ohos.permission.MICROPHONE'
    const bundle = bundleManager.getBundleInfoForSelfSync(bundleManager.BundleFlag.GET_BUNDLE_INFO_WITH_APPLICATION)
    if (manager.checkAccessTokenSync(bundle.appInfo.accessTokenId, permission) === abilityAccessCtrl.GrantStatus.PERMISSION_GRANTED) {
      return 'granted'
    }
    const result = await manager.requestPermissionsFromUser(this.context, [permission])
    if (result.authResults[0] === 0) return 'prompted'
    if (result.authResults[0] !== -1) return 'PERMISSION_REQUEST'
    return result.dialogShownResults?.[0] === false ? 'PERMISSION_SETTINGS' : 'PERMISSION_DENIED'
  }

  private startCapture(id: string, format: VoiceCaptureFormat): void {
    if (this.capture || format.sampleRate !== audio.AudioSamplingRate.SAMPLE_RATE_16000 ||
      format.channels !== audio.AudioChannel.CHANNEL_1 || format.sampleBytes !== 2) {
      this.notify(id, 'voice-error', 'CAPTURE')
      this.notify(id, 'voice-capture-stopped', '')
      return
    }
    const session = new CaptureSession(id)
    this.capture = session
    session.setup = this.configureCapture(session).catch(() => {
      if (!session.stopped) this.notify(id, 'voice-error', 'CAPTURE')
    })
  }

  private async configureCapture(session: CaptureSession): Promise<void> {
    const capturer = await audio.createAudioCapturer({
      streamInfo: {
        samplingRate: audio.AudioSamplingRate.SAMPLE_RATE_16000,
        channels: audio.AudioChannel.CHANNEL_1,
        sampleFormat: audio.AudioSampleFormat.SAMPLE_FORMAT_S16LE,
        encodingType: audio.AudioEncodingType.ENCODING_TYPE_RAW
      },
      capturerInfo: { source: audio.SourceType.SOURCE_TYPE_VOICE_RECOGNITION, capturerFlags: 0 }
    })
    session.capturer = capturer
    if (session.stopped) return
    const format = await capturer.getStreamInfo()
    if (session.stopped) return
    if (format.samplingRate !== audio.AudioSamplingRate.SAMPLE_RATE_16000 ||
      format.channels !== audio.AudioChannel.CHANNEL_1 || format.sampleFormat !== audio.AudioSampleFormat.SAMPLE_FORMAT_S16LE ||
      format.encodingType !== audio.AudioEncodingType.ENCODING_TYPE_RAW) {
      throw new Error('Unexpected microphone PCM format')
    }
    capturer.on('readData', (data: ArrayBuffer) => {
      if (this.capture === session && !session.stopped && data.byteLength > 0) {
        this.notify(session.id, 'voice-pcm', this.base64.encodeToStringSync(new Uint8Array(data)))
      }
    })
    await capturer.start()
    if (!session.stopped) hilog.info(0x0100, 'AIRCVoice', 'Microphone started: 16000 Hz mono S16LE')
  }

  private stopCapture(id: string): void {
    const session = this.capture
    if (!session || session.id !== id) {
      this.notify(id, 'voice-capture-stopped', '')
      return
    }
    if (session.stopped) return
    session.stopped = true
    session.setup.then(async () => {
      const capturer = session.capturer
      if (!capturer) return
      try {
        capturer.off('readData')
        if (capturer.state === audio.AudioState.STATE_RUNNING) await capturer.stop()
      } finally {
        await capturer.release()
      }
    }).catch(() => this.notify(id, 'voice-error', 'CLEANUP')).finally(() => {
      if (this.capture === session) this.capture = undefined
      this.notify(id, 'voice-capture-stopped', '')
    })
  }

  private open(id: string, url: string): void {
    if (this.connection) {
      this.notify(id, 'voice-error', 'NETWORK')
      this.notify(id, 'voice-closed', '')
      return
    }
    const session = new SocketSession(id)
    this.connection = session
    session.socket.on('open', (error) => {
      if (session.closing || this.connection !== session) {
        session.socket.close().catch(() => {})
        return
      }
      if (error && error.code) this.notify(id, 'voice-error', 'NETWORK')
      else this.notify(id, 'voice-opened', '')
    })
    session.socket.on('message', (error, value) => {
      if (this.connection !== session || session.closing) return
      if ((!error || !error.code) && typeof value === 'string' && value.length <= 4096) {
        this.notify(id, 'voice-reply', value)
      } else {
        this.notify(id, 'voice-error', 'PROTOCOL')
      }
    })
    session.socket.on('error', () => {
      if (this.connection === session && !session.closing) this.notify(id, 'voice-error', 'NETWORK')
    })
    session.socket.on('close', () => this.closed(session))
    session.socket.connect(url).then((accepted) => {
      if (!accepted && this.connection === session && !session.closing) this.notify(id, 'voice-error', 'NETWORK')
    }).catch(() => {
      if (this.connection === session && !session.closing) this.notify(id, 'voice-error', 'NETWORK')
    })
  }

  private send(id: string, payload: string | ArrayBuffer): void {
    const session = this.connection
    if (!session || session.id !== id || session.closing) return
    if (payload === 'cancel') session.cancelling = true
    session.sends = session.sends.then(async () => {
      if (this.connection !== session || session.closing || (session.cancelling && payload !== 'cancel')) return
      if (!await session.socket.send(payload)) throw new Error('Voice WebSocket send rejected')
    }).catch(() => {
      if (this.connection === session && !session.closing) this.notify(id, 'voice-error', 'NETWORK')
    })
  }

  private close(id: string): void {
    const session = this.connection
    if (!session || session.id !== id) {
      this.notify(id, 'voice-closed', '')
      return
    }
    if (session.closing) return
    session.closing = true
    session.socket.close({ code: 1000, reason: 'voice finished' }).then((accepted) => {
      if (!accepted) this.closed(session)
    }).catch(() => this.closed(session))
  }

  private closed(session: SocketSession): void {
    if (this.connection !== session) return
    this.connection = undefined
    this.notify(session.id, 'voice-closed', '')
  }
}
