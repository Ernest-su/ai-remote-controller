import { webview } from '@kit.ArkWeb'

@Component
export struct ProjectDocumentationView {
  url: string = ''
  title: string = '项目文档'
  dark: boolean = false
  controller: webview.WebviewController = new webview.WebviewController()
  back: () => void = () => {}
  close: () => void = () => {}
  @State private progress: number = 0
  @State private failed: boolean = false

  build() {
    Column() {
      Row() {
        Button('返回', { type: ButtonType.Normal, buttonStyle: ButtonStyleMode.TEXTUAL })
          .height(48).constraintSize({ minWidth: 48 }).fontColor(this.dark ? '#55D990' : '#087F44').onClick(() => this.back())
        Text(this.title).layoutWeight(1).fontSize(22).fontColor(this.dark ? '#E6E6E6' : '#111111')
        Button('关闭', { type: ButtonType.Normal, buttonStyle: ButtonStyleMode.TEXTUAL })
          .height(48).constraintSize({ minWidth: 48 }).fontColor(this.dark ? '#55D990' : '#087F44').onClick(() => this.close())
      }.width('100%').height(56).padding({ left: 8, right: 8 })
      if (this.progress < 100 && !this.failed) {
        Progress({ value: this.progress, total: 100, type: ProgressType.Linear })
          .width('100%').color(this.dark ? '#55D990' : '#087F44')
      }
      if (this.failed) {
        Column({ space: 8 }) {
          Text('网页加载失败，请检查网络后重试。').fontColor(this.dark ? '#ADADAD' : '#666666')
          Button('重试', { type: ButtonType.Normal, buttonStyle: ButtonStyleMode.TEXTUAL })
            .height(48).constraintSize({ minWidth: 48 }).fontColor(this.dark ? '#55D990' : '#087F44').onClick(() => {
              this.failed = false
              this.progress = 0
              this.controller.refresh()
            })
        }.width('100%').padding(16)
      }
      Web({ src: this.url, controller: this.controller })
        .width('100%').layoutWeight(1)
        .javaScriptAccess(true)
        .domStorageAccess(true)
        .fileAccess(false)
        .mixedMode(MixedMode.None)
        .onLoadIntercept((event) => !event.data.getRequestUrl().toLowerCase().startsWith('https://'))
        .onPageBegin(() => { this.failed = false })
        .onProgressChange((event) => { this.progress = event.newProgress })
        .onErrorReceive((event) => {
          if (event.request.isMainFrame()) this.failed = true
        })
        .onHttpErrorReceive((event) => {
          if (event.request.isMainFrame()) this.failed = true
        })
        .onSslErrorEvent((event) => {
          event.handler.handleCancel()
          if (event.isMainFrame) this.failed = true
        })
    }.width('100%').height('100%').backgroundColor(this.dark ? '#111111' : '#F7F7F7')
  }
}
