package ernest.airc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WirelessPairingInputTest {
    @Test
    fun acceptsBlankConnectionPortAndPreservesLeadingZeroes() {
        val input = checkNotNull(wirelessPairingInput(" 192.0.2.2 ", " 35555 ", "002345", ""))
        assertEquals("192.0.2.2", input.host)
        assertEquals(35555, input.pairingPort)
        assertEquals("002345", input.code)
        assertNull(input.connectionPort)
        assertNotNull(wirelessPairingInput("192.0.2.2", "35555", "002345", "65535"))
    }

    @Test
    fun rejectsIncompletePairingAndInvalidPortRanges() {
        assertNull(wirelessPairingInput("", "35555", "002345", ""))
        assertNull(wirelessPairingInput("192.0.2.2", "0", "002345", ""))
        assertNull(wirelessPairingInput("192.0.2.2", "35555", "00234", ""))
        assertNull(wirelessPairingInput("192.0.2.2", "35555", "００２３４５", ""))
        assertNull(wirelessPairingInput("192.0.2.2", "35555", "002345", "65536"))
    }
}
