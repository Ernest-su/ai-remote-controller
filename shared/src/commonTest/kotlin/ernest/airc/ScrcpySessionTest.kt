package ernest.airc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ScrcpySessionTest {
    @Test
    fun usesTheSameIdInTheServerAndAdbEndpoint() {
        val session = ScrcpySession(42, "/data/local/tmp/airc-scrcpy-test.jar")
        assertEquals("localabstract:scrcpy_0000002a", session.adbService)
        assertEquals(
            "CLASSPATH=/data/local/tmp/airc-scrcpy-test.jar app_process / com.genymobile.scrcpy.Server 4.0 " +
                "scid=0000002a tunnel_forward=true audio=false video_codec=h264 max_size=1920 " +
                "video_bit_rate=8000000 max_fps=60 send_device_meta=false send_dummy_byte=false cleanup=false",
            session.launchCommand(1920, 8_000_000, 60),
        )
        assertEquals(
            session.launchCommand(1280, 4_000_000, 30) + " control=false",
            session.launchCommand(1280, 4_000_000, 30, control = false),
        )
    }

    @Test
    fun rejectsPathsThatCannotBeUsedAsOneShellArgument() {
        assertFailsWith<IllegalArgumentException> {
            ScrcpySession(42, "/data/local/tmp/airc-scrcpy-test jar.jar")
        }
    }
}
