import { UIAbility, Want } from '@kit.AbilityKit'
import { window } from '@kit.ArkUI'
import { incomingShare } from './IncomingShare'
import { hilog } from '@kit.PerformanceAnalysisKit'

export default class EntryAbility extends UIAbility {
  onCreate(want: Want): void {
    incomingShare.receive(want, this.context.abilityInfo.bundleName)
  }

  onNewWant(want: Want): void {
    incomingShare.receive(want, this.context.abilityInfo.bundleName)
  }

  onWindowStageCreate(stage: window.WindowStage): void {
    stage.loadContent('pages/Index', (error) => {
      if (error.code) {
        hilog.error(0x0100, 'AIRC', 'Page load failed: %{public}d', error.code)
      }
    })
  }
}
