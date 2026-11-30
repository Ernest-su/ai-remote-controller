package ernest.airc

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer

/** Accepts the luminance plane of an NV21 camera frame. QR finder patterns handle rotation. */
internal fun decodeCatalogQr(luminance: ByteArray, width: Int, height: Int): String? {
    val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }
    val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
    return try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }
    catch (_: NotFoundException) { try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text } catch (_: ReaderException) { null } }
    catch (_: ReaderException) { null }
    finally { reader.reset() }
}
