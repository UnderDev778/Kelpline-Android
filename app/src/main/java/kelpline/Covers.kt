package kelpline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Pictures from the network, from files and from Spotify's app. */
object Covers {
    private const val MOST_MEMORY = 14 * 1024
    private const val MOST_ON_DISK = 60L * 1024 * 1024
    const val SMALL = 160
    const val MIDDLE = 420
    const val LARGE = 1000

    private lateinit var context: Context
    private val folder by lazy { File(context.cacheDir, "covers").apply { mkdirs() } }
    private val kept = object : LruCache<String, ImageBitmap>(MOST_MEMORY) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024 + 1
    }
    /** The last picture that Spotify's app gave for a song. */
    private var given: Pair<String, Bitmap>? = null
    private val turns = Semaphore(5)

    fun begin(context: Context) {
        this.context = context
    }

    /** Memory is given back while nobody looks. */
    fun forget() = kept.evictAll()

    fun give(address: String, picture: Bitmap) {
        given = address to picture
        listOf(SMALL, MIDDLE, LARGE).forEach { kept.remove("$it $address") }
    }

    fun ready(address: String?, side: Int): ImageBitmap? = address?.let { kept.get("$side $it") }

    suspend fun load(address: String, side: Int): ImageBitmap? = ready(address, side) ?: withContext(Dispatchers.IO) {
        turns.withPermit {
            ready(address, side) ?: runCatching { read(address, side) }.getOrNull()?.also { kept.put("$side $address", it) }
        }
    }

    /** The file itself, for finding its colours. */
    suspend fun bytes(address: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            when {
                address.startsWith("http") -> fetch(address)
                else -> picture(address, MIDDLE)?.let { picture ->
                    ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 90, it) }.toByteArray()
                }
            }
        }.getOrNull()
    }

    private fun read(address: String, side: Int): ImageBitmap? {
        if (!address.startsWith("http")) return picture(address, side)?.asImageBitmap()
        val bytes = fetch(address) ?: return null
        val measure = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, measure)
        val how = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (measure.outWidth / (inSampleSize * 2) >= side) inSampleSize *= 2
            // These live in the graphics memory only.
            inPreferredConfig = Bitmap.Config.HARDWARE
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, how)?.asImageBitmap()
    }

    private fun picture(address: String, side: Int): Bitmap? = when {
        address == given?.first -> given?.second
        address.startsWith("content:") && Build.VERSION.SDK_INT >= 29 ->
            context.contentResolver.loadThumbnail(Uri.parse(address), Size(side, side), null)
        // Before Android 10 they are at another address.
        address.startsWith("content:") -> context.contentResolver.openInputStream(Uri.parse("content://media/external/audio/albumart/${address.substringAfterLast('/')}"))
            ?.use(BitmapFactory::decodeStream)
        else -> null
    }

    private fun fetch(address: String): ByteArray? {
        val name = MessageDigest.getInstance("SHA-1").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(folder, name)
        if (file.exists()) return file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
        val bytes = Core.download(address) ?: return null
        val new = File(folder, "$name.new")
        new.writeBytes(bytes)
        new.renameTo(file)
        return bytes
    }

    /** Throws the pictures away that weren't seen for the longest time. */
    fun tidy() {
        val files = folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var size = 0L
        files.forEach { size += it.length(); if (size > MOST_ON_DISK) it.delete() }
    }
}

@Composable
fun Cover(address: String?, shape: Shape, modifier: Modifier = Modifier, side: Int = Covers.MIDDLE) {
    val paint = LocalPaint.current
    var picture by remember(address, side) { mutableStateOf(Covers.ready(address, side)) }
    val seen = remember(address, side) { Animatable(if (picture == null) 0f else 1f) }
    // Many files have no cover. A note says that nothing more will come.
    var none by remember(address, side) { mutableStateOf(address == null) }
    LaunchedEffect(address, side) {
        if (address != null && picture == null) {
            picture = Covers.load(address, side)
            none = picture == null
            seen.animateTo(1f, tween(260))
        }
    }
    Box(
        modifier.clip(shape).drawBehind {
            val whole = picture
            if (whole == null || seen.value < 1f) drawRect(paint.raised)
            if (none) inset(size.width * 0.31f, size.height * 0.31f) { glyph(Icons.note, paint.muted.copy(alpha = 0.55f)) }
            if (whole != null) {
                // The middle of pictures that aren't square.
                val part = minOf(whole.width, whole.height)
                drawImage(
                    whole,
                    srcOffset = IntOffset((whole.width - part) / 2, (whole.height - part) / 2),
                    srcSize = IntSize(part, part),
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                    alpha = seen.value,
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
    )
}
