package com.pictrim.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Output formats PicTrim can write on every Android 7.0+ device. */
enum class OutFormat(val label: String, val ext: String, val mime: String) {
    JPG("JPG", "jpg", "image/jpeg"),
    WEBP("WebP", "webp", "image/webp"),
    PNG("PNG", "png", "image/png");

    val isLossy: Boolean get() = this != PNG

    @Suppress("DEPRECATION")
    fun compressFormat(): Bitmap.CompressFormat = when (this) {
        JPG -> Bitmap.CompressFormat.JPEG
        PNG -> Bitmap.CompressFormat.PNG
        WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
        else Bitmap.CompressFormat.WEBP
    }
}

/**
 * maxSide: longest side in pixels, 0 keeps the original size.
 * targetKb: when set, PicTrim finds the best quality (and size if needed) under this limit.
 */
data class Settings(
    val maxSide: Int,
    val format: OutFormat,
    val quality: Int,
    val targetKb: Int?,
)

class Output(val bytes: ByteArray, val width: Int, val height: Int)

object ImageTools {

    fun sizeOf(context: Context, uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
            }
        }
        return -1L
    }

    /** File name without its extension, for naming the smaller copy. */
    fun baseNameOf(context: Context, uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull() ?: "photo"
        return name.substringBeforeLast('.').ifBlank { "photo" }
    }

    /** Decodes the photo at about the size needed, fixed upright using its EXIF orientation. */
    fun load(context: Context, uri: Uri, maxSide: Int): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = max(bounds.outWidth, bounds.outHeight)
        require(longest > 0) { "This file isn't a photo PicTrim can read." }

        var sample = 1
        if (maxSide > 0) while (longest / (sample * 2) >= maxSide) sample *= 2
        while (longest / sample > 8000) sample *= 2 // keeps memory safe on low-end phones

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error("This file isn't a photo PicTrim can read.")

        if (maxSide > 0) {
            val l = max(bmp.width, bmp.height)
            if (l > maxSide) {
                val f = maxSide.toFloat() / l
                bmp = replace(bmp, Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * f).roundToInt().coerceAtLeast(1),
                    (bmp.height * f).roundToInt().coerceAtLeast(1),
                    true,
                ))
            }
        }

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        if (!m.isIdentity) {
            bmp = replace(bmp, Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true))
        }
        return bmp
    }

    /**
     * Makes the smaller copy. Writing a fresh file also drops all EXIF details,
     * including GPS location, so every copy is private by default.
     */
    fun process(context: Context, uri: Uri, s: Settings): Output {
        var bmp = load(context, uri, s.maxSide)
        if (s.format == OutFormat.JPG && bmp.hasAlpha()) bmp = replace(bmp, onWhite(bmp))

        val targetKb = s.targetKb
        if (targetKb == null) {
            val out = Output(encode(bmp, s.format, s.quality), bmp.width, bmp.height)
            bmp.recycle()
            return out
        }

        val limit = targetKb * 1024L
        var current = bmp
        while (true) {
            val bytes = bestUnder(current, s.format, limit)
            if (bytes != null || current.width <= 32 || current.height <= 32) {
                val out = Output(bytes ?: encode(current, s.format, 5), current.width, current.height)
                current.recycle()
                return out
            }
            current = replace(current, Bitmap.createScaledBitmap(
                current,
                (current.width * 0.85f).roundToInt().coerceAtLeast(1),
                (current.height * 0.85f).roundToInt().coerceAtLeast(1),
                true,
            ))
        }
    }

    /** Highest quality that fits under the limit, or null if even the lowest doesn't. */
    private fun bestUnder(bmp: Bitmap, format: OutFormat, limit: Long): ByteArray? {
        if (!format.isLossy) return encode(bmp, format, 100).takeIf { it.size <= limit }
        var lo = 5
        var hi = 95
        var best: ByteArray? = null
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val b = encode(bmp, format, mid)
            if (b.size <= limit) { best = b; lo = mid + 1 } else hi = mid - 1
        }
        return best
    }

    fun encode(bmp: Bitmap, format: OutFormat, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        bmp.compress(format.compressFormat(), quality.coerceIn(1, 100), out)
        return out.toByteArray()
    }

    /** Saves into the folder the person picked, without any storage permission. */
    fun saveToFolder(context: Context, tree: Uri, name: String, mime: String, bytes: ByteArray): Boolean {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(context.contentResolver, parent, mime, name) ?: return false
        context.contentResolver.openOutputStream(doc)?.use { it.write(bytes) } ?: return false
        return true
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 0 -> "?"
        bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    private fun onWhite(b: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(b, 0f, 0f, null)
        }
        return out
    }

    private fun replace(old: Bitmap, new: Bitmap): Bitmap {
        if (new !== old) old.recycle()
        return new
    }
}
