import { wantConstant, Want } from '@kit.AbilityKit'
import { uniformTypeDescriptor } from '@kit.ArkData'
import { util } from '@kit.ArkTS'
import { systemShare } from '@kit.ShareKit'
import { fileUri } from '@kit.CoreFileKit'

type ShareListener = (kind: string, value: string, token: string) => void

class ShareInbox {
  private listener?: ShareListener
  private pendingKind: string = ''
  private pendingValue: string = ''
  private generation: number = 0
  private pendingToken: string = ''
  private file: string = ''
  private fileToken: string = ''

  sharedFile(token: string): string {
    if (!token || token !== this.fileToken || !this.file) throw new Error('请重新分享文件')
    return this.file
  }

  removeFile(token: string): void {
    if (token === this.fileToken) {
      this.file = ''
      this.fileToken = ''
    }
  }

  bind(listener: ShareListener): void {
    this.listener = listener
    if (this.pendingKind) {
      listener(this.pendingKind, this.pendingValue, this.pendingToken)
      this.pendingKind = ''
      this.pendingValue = ''
      this.pendingToken = ''
    }
  }

  unbind(): void {
    this.listener = undefined
  }

  async receive(want: Want, ownBundle: string): Promise<void> {
    if (want.action !== 'ohos.want.action.sendData') return
    const generation = ++this.generation
    this.file = ''
    this.fileToken = ''
    try {
      const data = await systemShare.getSharedData(want)
      if (generation !== this.generation) return
      const records = data.getRecords()
      if (records.length !== 1) {
        this.deliver('share-text-error', '请每次分享一段文字、一个链接或一个文件。')
        return
      }
      const record = records[0]
      const uri = record.uri
      if (uri?.startsWith('file://')) {
        const authority = /^file:\/\/([a-zA-Z0-9._-]+)\//.exec(uri)?.[1]
        if (!authority || authority.toLowerCase() === ownBundle.toLowerCase() ||
          ((want.flags ?? 0) & wantConstant.Flags.FLAG_AUTH_READ_URI_PERMISSION) === 0 ||
          uri.length > 4096 || /[\x00-\x20\x7f]/.test(uri)) {
          throw new Error('共享文件不可读取')
        }
        const name = new fileUri.FileUri(uri).name
        if (!name || name.includes('\0')) throw new Error('共享文件名称无效')
        this.file = uri
        this.fileToken = generation.toString()
        this.deliver('share-file-incoming', name, this.fileToken)
        return
      }
      const kind = record.utd
      const content = record.content
      if ((kind !== uniformTypeDescriptor.UniformDataType.PLAIN_TEXT &&
        kind !== uniformTypeDescriptor.UniformDataType.TEXT &&
        kind !== uniformTypeDescriptor.UniformDataType.HYPERLINK) ||
        typeof content !== 'string' || !content.trim() || content.includes('\0')) {
        this.deliver('share-text-error', '未收到可用的文字或链接。')
      } else if (content.length > 65536 || new util.TextEncoder().encodeInto(content).byteLength > 65536) {
        this.deliver('share-text-error', '分享文字超过 64 KB，请缩短后重试。')
      } else {
        this.deliver('share-text-incoming', content)
      }
    } catch (_) {
      if (generation === this.generation) this.deliver('share-text-error', '无法读取分享内容，请重新分享。')
    }
  }

  private deliver(kind: string, value: string, token: string = ''): void {
    if (this.listener) {
      this.listener(kind, value, token)
    } else {
      this.pendingKind = kind
      this.pendingValue = value
      this.pendingToken = token
    }
  }
}

export const incomingShare = new ShareInbox()
