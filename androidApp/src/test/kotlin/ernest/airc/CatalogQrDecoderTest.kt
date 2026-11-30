package ernest.airc

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Test
import org.junit.Assert.*

class CatalogQrDecoderTest {
    @Test fun decodesUrlFromNormalRotatedAndInvertedCameraLuminance() {
        val url = "https://example.test/catalog?device=tv"
        val width = 320; val height = 240
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 200, 200)
        val frame = ByteArray(width*height) { 255.toByte() }
        for (y in 0 until 200) for (x in 0 until 200) if (matrix[x,y]) frame[(y+20)*width+x+60] = 0
        assertEquals(url, decodeCatalogQr(frame, width, height))
        val rotated = ByteArray(frame.size)
        for (y in 0 until height) for (x in 0 until width) rotated[x*height+height-y-1] = frame[y*width+x]
        assertEquals(url, decodeCatalogQr(rotated, height, width))
        assertEquals(url, decodeCatalogQr(ByteArray(frame.size) { (255-(frame[it].toInt() and 255)).toByte() }, width, height))
        assertNull(decodeCatalogQr(ByteArray(frame.size) { 255.toByte() }, width, height))
    }
}
