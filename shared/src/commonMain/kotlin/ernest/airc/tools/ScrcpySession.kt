package ernest.airc

/** Server launch settings and ADB endpoints shared by the mirroring clients. */
class ScrcpySession(private val scid: Int, private val serverPath: String) {
    init {
        require(scid > 0)
        require(serverPath.matches(Regex("/data/local/tmp/airc-scrcpy-[A-Za-z0-9-]+\\.jar")))
    }

    private val socketId = scid.toString(16).padStart(8, '0')
    val adbService = "localabstract:scrcpy_$socketId"

    fun launchCommand(maxSize: Int, videoBitRate: Int, maxFps: Int, control: Boolean = true): String {
        require(maxSize > 0 && videoBitRate > 0 && maxFps > 0)
        return "CLASSPATH=$serverPath app_process / com.genymobile.scrcpy.Server $SERVER_VERSION " +
            "scid=$socketId tunnel_forward=true audio=false video_codec=h264 max_size=$maxSize " +
            "video_bit_rate=$videoBitRate max_fps=$maxFps send_device_meta=false send_dummy_byte=false cleanup=false" +
            if (control) "" else " control=false"
    }

    companion object {
        const val SERVER_VERSION = "4.0"
    }
}
