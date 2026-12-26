package dev.ghost.nearbyim.verification

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Offline QR only. Identity validation remains in the verification flow. */
object QrCodes {
    private val format = Regex("WOZAI-ID1:[0-9a-f]{64}")

    fun encode(payload: String, size: Int): BooleanArray {
        require(size in 128..1024 && format.matches(payload))
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        return BooleanArray(matrix.width * matrix.height) { matrix[it % matrix.width, it / matrix.width] }
    }

    private fun checkBounds(width: Int, height: Int, length: Int) {
        require(width in 1..2048 && height in 1..2048 && width * height <= length)
    }

    fun decode(pixels: IntArray, width: Int, height: Int): String? {
        checkBounds(width, height, pixels.size)
        return read(RGBLuminanceSource(width, height, pixels))
    }

    fun decodeLuma(pixels: ByteArray, width: Int, height: Int): String? {
        checkBounds(width, height, pixels.size)
        return read(PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false))
    }

    private fun read(source: LuminanceSource): String? {
        val image = BinaryBitmap(HybridBinarizer(source))
        val reader = QRCodeReader()
        val result = try {
            reader.decode(image)
        } catch (_: ReaderException) {
            // Flat exported codes sometimes have no detectable perspective markers.
            try { reader.decode(image, mapOf(DecodeHintType.PURE_BARCODE to true)) }
            catch (_: ReaderException) { return null }
        }
        return result.text?.takeIf { it.length <= 128 }
    }
}
