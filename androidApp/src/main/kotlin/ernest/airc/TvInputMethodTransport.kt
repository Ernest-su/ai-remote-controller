package ernest.airc

import android.content.Context
import ernest.ascrcpy.adb.AdbClient
import java.security.MessageDigest

internal interface TvImeDevice {
    suspend fun shell(command: String): String
    suspend fun push(input: java.io.InputStream, path: String)
}

internal class TvInputMethodTransport(private val context: Context, private val device: TvImeDevice,
    private val checkTarget: () -> Unit) {
    constructor(context: Context, adb: AdbClient, checkTarget: () -> Unit) : this(context, object : TvImeDevice {
        override suspend fun shell(command: String) = adb.shell(command).text()
        override suspend fun push(input: java.io.InputStream, path: String) { adb.push(input, path, 0x1A4) }
    }, checkTarget)
    private val protocol = TvImeProtocol(
        shellCommand = device::shell,
        pushApk = { path -> context.assets.open("airc-input-method.apk").use { device.push(it, path) } },
        expectedDigest = ::expectedDigest,
        checkTarget = checkTarget,
    )
    private fun expectedDigest(): String = context.assets.open("airc-input-method.apk").use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
    suspend fun focusedEditor() = protocol.focusedEditor()
    suspend fun status() = protocol.status()
    suspend fun enable() = protocol.enable()
    suspend fun restore() = protocol.restore()
    suspend fun commit(text: String) = protocol.commit(text)
}
