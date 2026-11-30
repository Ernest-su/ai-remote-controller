package ernest.airc

/** ArkUI callbacks and the controller's Compose coroutine scope run on the UI thread. */
internal actual class RemoteInputLock actual constructor() {
    actual fun <T> withLock(action: () -> T): T = action()
}
