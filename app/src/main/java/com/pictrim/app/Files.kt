package com.pictrim.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Files on their way between the page and the phone. All of them live in the cache until they are saved. */
class Files(private val context: Context) {
    private class Item(val file: File, val name: String, val type: String)

    private val items = ConcurrentHashMap<String, Item>()
    private val next = AtomicInteger(1)
    private fun folder(name: String) = File(context.cacheDir, name).apply { mkdirs() }

    fun clear() {
        for (name in listOf("out", "made", "received", "shared")) File(context.cacheDir, name).deleteRecursively()
    }

    fun begin(name: String, type: String): String {
        val id = next.getAndIncrement().toString()
        items[id] = Item(File(folder("out"), id), name.replace('/', '_'), type)
        return id
    }

    fun add(id: String, base64: String) {
        val item = items[id] ?: return
        FileOutputStream(item.file, true).use { it.write(Base64.decode(base64, Base64.DEFAULT)) }
    }

    fun made(key: String) = File(folder("made"), key.filter { it.isDigit() })
    fun shared(key: String) = File(folder("received"), key.filter { it.isDigit() })

    fun receive(input: InputStream): String {
        val key = next.getAndIncrement().toString()
        input.use { from -> FileOutputStream(shared(key)).use { from.copyTo(it) } }
        return key
    }

    /** What a received photo really is, whatever the other app said. */
    fun typeOf(key: String): String? {
        val look = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(shared(key).path, look)
        return look.outMimeType
    }

    /** Photos go to Pictures/PicTrim, PDF files to Downloads/PicTrim. */
    fun save(id: String) {
        val item = items[id] ?: throw IOException("Nothing to save")
        val photo = item.type.startsWith("image/")
        if (Build.VERSION.SDK_INT >= 29) saveNew(item, photo) else saveOld(item, photo)
        items.remove(id)
        item.file.delete()
    }

    @RequiresApi(29)
    private fun saveNew(item: Item, photo: Boolean) {
        val place = if (photo) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val parent = if (photo) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$parent/PicTrim")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(place, values) ?: throw IOException("No place to save")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot write")
            out.use { to -> item.file.inputStream().use { it.copyTo(to) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveOld(item: Item, photo: Boolean) {
        val parent = if (photo) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
        val folder = File(Environment.getExternalStoragePublicDirectory(parent), "PicTrim")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot make the folder")
        val base = item.name.substringBeforeLast('.')
        val end = item.name.substringAfterLast('.', "")
        var target = File(folder, item.name)
        var n = 1
        while (target.exists()) target = File(folder, "$base (${n++}).$end")
        item.file.copyTo(target)
        MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(item.type), null)
    }

    fun shareIntent(ids: List<String>): Intent {
        val uris = ArrayList<Uri>()
        var type = "image/*"
        for (id in ids) {
            val item = items.remove(id) ?: continue
            // A folder for each file, so two files may have the same name
            val copy = File(File(folder("shared"), id).apply { mkdirs() }, item.name)
            if (!item.file.renameTo(copy)) item.file.copyTo(copy, overwrite = true)
            uris.add(FileProvider.getUriForFile(context, context.packageName + ".files", copy))
            if (!item.type.startsWith("image/")) type = item.type
        }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.type = type
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.isNotEmpty()) {
            send.clipData = ClipData.newRawUri(null, uris[0]).apply { for (u in uris.drop(1)) addItem(ClipData.Item(u)) }
        }
        return Intent.createChooser(send, null)
    }

    /** Android turns the photo the right way up by itself. */
    @RequiresApi(28)
    fun heicToJpeg(id: String) {
        val item = items.remove(id) ?: throw IOException("Nothing to open")
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(item.file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = maxOf(info.size.width, info.size.height)
            if (long > 6000) decoder.setTargetSize(info.size.width * 6000 / long, info.size.height * 6000 / long)
        }
        FileOutputStream(made(id)).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        item.file.delete()
    }
}
