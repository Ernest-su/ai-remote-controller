package ernest.airc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ScrcpyVideoFramingTest {
    @Test
    fun decodesSessionAndPacketHeaders() {
        ScrcpyVideoFraming.requireH264("68323634".hexToByteArray())
        assertEquals(
            ScrcpyVideoFraming.Record.Session(1920, 1080),
            ScrcpyVideoFraming.record("800000000000078000000438".hexToByteArray()),
        )
        assertEquals(
            ScrcpyVideoFraming.Record.Packet(32, 0, config = true, keyFrame = false),
            ScrcpyVideoFraming.record("400000000000000100000020".hexToByteArray()),
        )
        assertEquals(
            ScrcpyVideoFraming.Record.Packet(32, 258, config = false, keyFrame = true),
            ScrcpyVideoFraming.record("200000000000010200000020".hexToByteArray()),
        )
    }

    @Test
    fun rejectsUnsupportedCodecAndExcessiveAllocation() {
        assertFailsWith<IllegalArgumentException> { ScrcpyVideoFraming.requireH264("68323635".hexToByteArray()) }
        assertFailsWith<IllegalArgumentException> { ScrcpyVideoFraming.record("800000000000100000001000".hexToByteArray()) }
        assertFailsWith<IllegalArgumentException> { ScrcpyVideoFraming.record("000000000000000001000001".hexToByteArray()) }
    }
}
