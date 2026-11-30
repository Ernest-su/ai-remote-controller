import native from 'libentry.so'

class MirrorSurfaceController extends XComponentController {
  private onReady: (ready: boolean) => void

  constructor(onReady: (ready: boolean) => void) {
    super()
    this.onReady = onReady
  }

  onSurfaceCreated(surfaceId: string): void {
    this.onReady(native.attachMirrorSurface(surfaceId))
  }

  onSurfaceDestroyed(surfaceId: string): void {
    native.detachMirrorSurface(surfaceId)
    this.onReady(false)
  }
}

@Component
export struct MirrorVideoSurface {
  onReady: (ready: boolean) => void = (_: boolean): void => {}
  @Prop inlineTouch: boolean = false
  onInlineTouch: (packet: string) => void = (_: string): void => {}
  private surfaceWidth: number = 0
  private surfaceHeight: number = 0

  private forwardTouch(event: TouchEvent): void {
    if (!this.inlineTouch || this.surfaceWidth <= 0 || this.surfaceHeight <= 0) return
    const action = event.type === TouchType.Down ? 0 :
      event.type === TouchType.Move ? 2 : event.type === TouchType.Up ? 1 : 3
    for (const point of event.changedTouches) {
      this.onInlineTouch(`${action},${point.id},${point.x / this.surfaceWidth},${point.y / this.surfaceHeight}`)
    }
  }

  private controller: MirrorSurfaceController = new MirrorSurfaceController((ready: boolean): void => this.onReady(ready))

  build() {
    Stack() {
      XComponent({ type: XComponentType.SURFACE, controller: this.controller })
        .width('100%').height('100%')
        .hitTestBehavior(HitTestMode.None)
    }.width('100%').height('100%')
      .hitTestBehavior(this.inlineTouch ? HitTestMode.Default : HitTestMode.None)
      .onAreaChange((_: Area, area: Area) => {
        this.surfaceWidth = Number(area.width)
        this.surfaceHeight = Number(area.height)
      })
      .onTouch((event: TouchEvent) => this.forwardTouch(event))
  }
}
