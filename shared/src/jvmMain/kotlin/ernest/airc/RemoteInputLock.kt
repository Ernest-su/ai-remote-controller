package ernest.airc

internal actual class RemoteInputLock actual constructor() {
    private val monitor = Any()

    actual fun <T> withLock(action: () -> T): T = synchronized(monitor, action)
}
