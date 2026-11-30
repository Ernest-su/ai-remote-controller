import { display } from '@kit.ArkUI'
import { sensor } from '@kit.SensorServiceKit'

export class MouseMotion {
  private id: string = ''
  private gyroscope?: (event: sensor.GyroscopeResponse) => void
  private gravity?: (event: sensor.GravityResponse) => void
  private displayChanged?: (id: number) => void

  start(id: string, emit: (sample: string) => void): void {
    this.stop()
    this.id = id
    let gravity: sensor.GravityResponse | undefined
    let rotation = 0
    const updateRotation = (): void => {
      try { rotation = display.getDefaultDisplaySync().rotation } catch (_) {}
    }
    updateRotation()
    const gyroscope = (event: sensor.GyroscopeResponse): void => {
      if (this.id !== id) return
      const vector = gravity ? `,${gravity.x},${gravity.y},${gravity.z}` : ''
      emit(`${event.timestamp},${rotation},${event.x},${event.y},${event.z}${vector}`)
    }
    try {
      sensor.on(sensor.SensorId.GYROSCOPE, gyroscope, { interval: 20_000_000 })
      this.gyroscope = gyroscope
    } catch (_) {
      this.stop(id)
      return
    }
    const readGravity = (event: sensor.GravityResponse): void => { gravity = event }
    try {
      sensor.on(sensor.SensorId.GRAVITY, readGravity, { interval: 20_000_000 })
      this.gravity = readGravity
    } catch (_) {}
    try {
      display.on('change', updateRotation)
      this.displayChanged = updateRotation
    } catch (_) {}
  }

  stop(id: string = this.id): void {
    if (id !== this.id) return
    this.id = ''
    if (this.gyroscope) {
      try { sensor.off(sensor.SensorId.GYROSCOPE, this.gyroscope) } catch (_) {}
      this.gyroscope = undefined
    }
    if (this.gravity) {
      try { sensor.off(sensor.SensorId.GRAVITY, this.gravity) } catch (_) {}
      this.gravity = undefined
    }
    if (this.displayChanged) {
      try { display.off('change', this.displayChanged) } catch (_) {}
      this.displayChanged = undefined
    }
  }
}
