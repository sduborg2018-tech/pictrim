package com.pictrim.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shared = sharedUris(intent)
        setContent {
            MaterialTheme {
                PicTrimScreen(shared)
            }
        }
    }

    /** Photos sent to PicTrim from another app's Share button. */
    private fun sharedUris(i: Intent?): List<Uri> = when (i?.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
            IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }
}

private val SIZE_PRESETS = listOf(0 to "Original", 3840 to "4K", 1920 to "1920 px", 1280 to "1280 px", 1080 to "1080 px", 720 to "720 px")

@Composable
fun PicTrimScreen(initial: List<Uri>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("pictrim", Context.MODE_PRIVATE) }

    var photos by remember { mutableStateOf(initial) }
    var maxSide by remember { mutableIntStateOf(prefs.getInt("maxSide", 1920)) }
    var format by remember { mutableStateOf(OutFormat.entries[prefs.getInt("format", 0).coerceIn(0, OutFormat.entries.size - 1)]) }
    var quality by remember { mutableFloatStateOf(prefs.getInt("quality", 80).toFloat()) }
    var useTarget by remember { mutableStateOf(prefs.getBoolean("useTarget", false)) }
    var targetText by remember { mutableStateOf(prefs.getInt("targetKb", 200).toString()) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)?.let(Uri::parse)) }
    var savedTotal by remember { mutableLongStateOf(prefs.getLong("savedTotal", 0L)) }

    var preview by remember { mutableStateOf<Output?>(null) }
    var originalSize by remember { mutableLongStateOf(-1L) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun currentSettings() = Settings(
        maxSide = maxSide,
        format = format,
        quality = quality.roundToInt(),
        targetKb = if (useTarget) targetText.toIntOrNull()?.coerceAtLeast(5) else null,
    )

    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) {
            photos = uris
            message = null
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            prefs.edit().putString("folder", tree.toString()).apply()
            folder = tree
            message = "Folder set. Tap Save to save your photos there."
        }
    }

    // Live preview of the first photo, redone shortly after each change of settings.
    val settingsKey = currentSettings()
    LaunchedEffect(photos.firstOrNull(), settingsKey) {
        prefs.edit()
            .putInt("maxSide", maxSide)
            .putInt("format", format.ordinal)
            .putInt("quality", quality.roundToInt())
            .putBoolean("useTarget", useTarget)
            .putInt("targetKb", targetText.toIntOrNull() ?: 200)
            .apply()
        val first = photos.firstOrNull() ?: return@LaunchedEffect
        delay(250)
        val result = withContext(Dispatchers.Default) {
            runCatching { ImageTools.process(context, first, settingsKey) }
        }
        preview = result.getOrNull()
        originalSize = withContext(Dispatchers.IO) { ImageTools.sizeOf(context, first) }
        result.exceptionOrNull()?.let { message = it.message ?: "PicTrim couldn't read this photo." }
    }

    fun runAll(share: Boolean) {
        val list = photos
        val s = currentSettings()
        val tree = folder
        if (!share && tree == null) {
            message = "Pick a folder for your smaller photos first."
            pickFolder.launch(null)
            return
        }
        busy = true
        message = null
        scope.launch {
            var ok = 0
            var failed = 0
            var saved = 0L
            val shareUris = ArrayList<Uri>()
            withContext(Dispatchers.IO) {
                val shareDir = File(context.cacheDir, "shared").apply {
                    if (share) deleteRecursively()
                    mkdirs()
                }
                for (uri in list) {
                    val done = runCatching {
                        val out = ImageTools.process(context, uri, s)
                        val name = ImageTools.baseNameOf(context, uri) + "_pictrim." + s.format.ext
                        if (share) {
                            val file = File(shareDir, name)
                            file.writeBytes(out.bytes)
                            shareUris += FileProvider.getUriForFile(context, context.packageName + ".files", file)
                        } else {
                            check(ImageTools.saveToFolder(context, tree!!, name, s.format.mime, out.bytes))
                        }
                        val before = ImageTools.sizeOf(context, uri)
                        if (before > out.bytes.size) saved += before - out.bytes.size
                    }.isSuccess
                    if (done) ok++ else failed++
                }
            }
            savedTotal += saved
            prefs.edit().putLong("savedTotal", savedTotal).apply()
            busy = false

            val photosWord = if (ok == 1) "photo" else "photos"
            message = buildString {
                append(if (share) "Ready to share $ok $photosWord" else "Saved $ok $photosWord")
                if (saved > 0) append(", ${ImageTools.formatBytes(saved)} smaller in total")
                append(".")
                if (failed > 0) append(" $failed couldn't be read.")
            }

            if (share && shareUris.isNotEmpty()) {
                val send = if (shareUris.size == 1) {
                    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, shareUris[0])
                } else {
                    Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, shareUris)
                }
                send.type = s.format.mime
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri("", shareUris[0]).also { clip ->
                    shareUris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                }
                context.startActivity(Intent.createChooser(send, "Share with"))
            }
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // One centered column that fits phones and stays readable on tablets.
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("PicTrim", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Compress and resize photos. No ads, no limits, works offline.",
                    style = MaterialTheme.typography.bodyMedium,
                )

                Button(
                    onClick = {
                        pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (photos.isEmpty()) "Pick photos" else "Pick other photos (${photos.size} chosen)")
                }

                preview?.let { p ->
                    val img = remember(p) { BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size)?.asImageBitmap() }
                    if (img != null) {
                        Image(
                            bitmap = img,
                            contentDescription = "Preview of the smaller photo",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    Text(
                        "Before ${ImageTools.formatBytes(originalSize)}, after ${ImageTools.formatBytes(p.bytes.size.toLong())} · ${p.width} × ${p.height} px",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }

                Text("Longest side", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SIZE_PRESETS.forEach { (px, label) ->
                        FilterChip(selected = maxSide == px, onClick = { maxSide = px }, label = { Text(label) })
                    }
                }

                Text("Format", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutFormat.entries.forEach { f ->
                        FilterChip(selected = format == f, onClick = { format = f }, label = { Text(f.label) })
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fit under a file size", modifier = Modifier.weight(1f))
                    Switch(checked = useTarget, onCheckedChange = { useTarget = it })
                }
                if (useTarget) {
                    OutlinedTextField(
                        value = targetText,
                        onValueChange = { v -> targetText = v.filter(Char::isDigit).take(6) },
                        label = { Text("Maximum size in KB") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (format.isLossy) {
                    Text("Quality ${quality.roundToInt()}", style = MaterialTheme.typography.titleSmall)
                    Slider(value = quality, onValueChange = { quality = it }, valueRange = 10f..100f)
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = folder?.lastPathSegment?.substringAfter(':')?.ifBlank { "Main storage" } ?: "Not chosen yet"
                    Text("Save to: $label", modifier = Modifier.weight(1f))
                    TextButton(onClick = { pickFolder.launch(null) }) { Text("Change") }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { runAll(share = false) },
                        enabled = photos.isNotEmpty() && !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (photos.size > 1) "Save all ${photos.size}" else "Save") }
                    OutlinedButton(
                        onClick = { runAll(share = true) },
                        enabled = photos.isNotEmpty() && !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Share") }
                }

                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                Text(
                    "Every copy has its hidden photo details, like GPS location, removed. " +
                        "PicTrim has saved ${ImageTools.formatBytes(savedTotal)} of space for you so far.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
