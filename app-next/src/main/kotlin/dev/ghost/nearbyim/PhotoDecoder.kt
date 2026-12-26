package dev.ghost.nearbyim

import android.content.ContentResolver
import android.graphics.*
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import dev.ghost.nearbyim.core.AvatarSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer

/** Software-backed first frames are required for QR pixel reads and avatar re-encoding. */
internal object PhotoDecoder {
    fun decode(resolver: ContentResolver, uri: Uri, maximumSide: Int): Bitmap {
        require(maximumSide in 1..2048)
        if (uri.scheme != "content" && uri.scheme != "file") throw IOException("Local image required")
        return if (Build.VERSION.SDK_INT >= 28) {
            modern(ImageDecoder.createSource(resolver, uri), maximumSide, false)
        } else legacy(maximumSide, false) {
            resolver.openInputStream(uri) ?: throw IOException("Photo unavailable")
        }
    }

    fun avatar(bytes: ByteArray): Bitmap {
        if (bytes.isEmpty() || bytes.size > AvatarSpec.MAX_INPUT_BYTES) throw IOException("Invalid avatar source")
        return if (Build.VERSION.SDK_INT >= 28) {
            modern(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), AvatarSpec.MAX_DECODE_EDGE, true)
        } else legacy(AvatarSpec.MAX_DECODE_EDGE, true) { bytes.inputStream() }
    }

    private fun checkDimensions(w: Int, h: Int, avatar: Boolean) {
        if (w <= 0 || h <= 0 || w.toLong() * h > AvatarSpec.MAX_INPUT_PIXELS ||
            (avatar && maxOf(w, h) > AvatarSpec.MAX_INPUT_EDGE)) throw IOException("Unsupported image dimensions")
    }

    @RequiresApi(28)
    private fun modern(source: ImageDecoder.Source, side: Int, avatar: Boolean): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            checkDimensions(w, h, avatar)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val edge = maxOf(w, h)
            if (edge > side) {
                fun fit(n: Int) = (n.toLong() * side / edge).toInt().coerceAtLeast(1)
                decoder.setTargetSize(fit(w), fit(h))
            }
            decoder.setOnPartialImageListener { false }
        }

    // API 26 and 27 lack ImageDecoder. Apply the EXIF mirror before the rotation.
    private fun legacy(side: Int, avatar: Boolean, open: () -> InputStream): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, opts) }
        checkDimensions(opts.outWidth, opts.outHeight, avatar)
        val edge = maxOf(opts.outWidth, opts.outHeight)
        opts.inJustDecodeBounds = false
        opts.inSampleSize = 1
        while (edge > side.toLong() * opts.inSampleSize) opts.inSampleSize *= 2
        val transform = Matrix()
        try {
            open().use {
                val exif = ExifInterface(it)
                if (exif.isFlipped) transform.setScale(-1f, 1f)
                transform.postRotate(exif.rotationDegrees.toFloat())
            }
        } catch (_: IOException) { /* Orientation metadata is optional. */ }
        val raw = open().use { BitmapFactory.decodeStream(it, null, opts) } ?: throw IOException("Unsupported photo")
        if (transform.isIdentity) return raw
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, true).also {
            if (it !== raw) raw.recycle()
        }
    }
}

internal object AvatarImages {
    fun decode(resolver: ContentResolver, uri: Uri): Bitmap {
        if (uri.scheme != "content") throw IOException("Content URI required")
        val bytes = resolver.openAssetFileDescriptor(uri, "r")?.use { source ->
            if (source.declaredLength > AvatarSpec.MAX_INPUT_BYTES) throw IOException("Avatar input too large")
            source.createInputStream().use { input ->
                val data = ByteArrayOutputStream()
                val buffer = ByteArray(32768)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (data.size() + count > AvatarSpec.MAX_INPUT_BYTES) throw IOException("Avatar input too large")
                    data.write(buffer, 0, count)
                }
                data.toByteArray()
            }
        } ?: throw IOException("Image unavailable")
        return PhotoDecoder.avatar(bytes)
    }

    fun encodeCrop(source: Bitmap, crop: RectF): ByteArray {
        if (source.isRecycled || !crop.width().isFinite() || !crop.height().isFinite() ||
            crop.width() < 1f || kotlin.math.abs(crop.width() - crop.height()) > .02f ||
            crop.left < -.02f || crop.top < -.02f || crop.right > source.width + .02f ||
            crop.bottom > source.height + .02f) throw IOException("Invalid avatar crop")
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        for (edge in AvatarSpec.OUTPUT_EDGES) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val output = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            try {
                val matrix = Matrix().apply {
                    setRectToRect(crop, RectF(0f, 0f, edge.toFloat(), edge.toFloat()), Matrix.ScaleToFit.FILL)
                }
                Canvas(output).drawBitmap(source, matrix, paint)
                val png = ByteArrayOutputStream()
                if (!output.compress(Bitmap.CompressFormat.PNG, 100, png)) throw IOException("PNG encoding failed")
                if (png.size() <= AvatarSpec.MAX_BYTES) return png.toByteArray()
            } finally {
                output.recycle()
            }
        }
        throw IOException("Avatar exceeds size limit")
    }

    fun preview(png: ByteArray): Bitmap {
        if (png.size > AvatarSpec.MAX_BYTES) throw IOException("Invalid avatar size")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        if (bounds.outWidth !in 1..AvatarSpec.MAX_EDGE || bounds.outWidth != bounds.outHeight ||
            bounds.outMimeType != "image/png") throw IOException("Invalid avatar PNG")
        return BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw IOException("Invalid avatar")
    }
}
