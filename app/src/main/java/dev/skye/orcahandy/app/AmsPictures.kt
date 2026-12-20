package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.skye.orcahandy.app.ui.AmsPainter
import dev.skye.orcahandy.core.AmsLook
import dev.skye.orcahandy.core.AmsPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.SoftReference

/**
 * The 3D AMS's pictures on Android ([AmsPicture]): the light layers from assets/ams (our own Blender renders), added
 * up for the colours in the slots off the main thread. The last few are kept, so going back to a page, or picking
 * one spool after another, shows at once. The layers themselves (17 MB) go when the phone needs the memory.
 */
class AmsPictures(context: Context) : AmsPainter {
    private val assets = context.applicationContext.assets
    private val lock = Mutex()
    private var layers = SoftReference<AmsPicture.Layers>(null)
    private val levels = HashMap<Int, SoftReference<AmsPicture.Level>>()
    private val kept = object : LinkedHashMap<AmsLook, ImageBitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AmsLook, ImageBitmap>) = size > KEEP
    }

    override fun ready(look: AmsLook): ImageBitmap? = synchronized(kept) { kept[look] }

    override suspend fun paint(look: AmsLook): ImageBitmap? = ready(look) ?: withContext(Dispatchers.Default) {
        lock.withLock {
            ready(look) ?: runCatching {
                val started = System.nanoTime()
                val pixels = AmsPicture.mix(layers(), look, ::level)
                val bitmap = Bitmap.createBitmap(pixels, AmsPicture.WIDTH, AmsPicture.HEIGHT, Bitmap.Config.ARGB_8888)
                // Smooth when the card is narrower than the picture: the wound filament's fine lines would flicker.
                bitmap.setHasMipMap(true)
                Log.i(TAG, "AMS picture in ${(System.nanoTime() - started) / 1_000_000} ms")
                bitmap.asImageBitmap().also { synchronized(kept) { kept[look] = it } }
            }.onFailure { Log.w(TAG, "no AMS picture", it) }.getOrNull()
        }
    }

    /** Reads the layers ahead of the first page that needs them. */
    suspend fun warm() = withContext(Dispatchers.Default) { lock.withLock { runCatching { layers() }.logFailure(TAG, "reading the AMS picture layers") }; Unit }

    private fun layers(): AmsPicture.Layers = layers.get() ?: AmsPicture.Layers(
        empty = layer("empty"),
        black = layer("black"),
        light = layer("light"),
        tubes = layer("tubes"),
        glow = layer("glow"),
        bare = layer("bare"),
    ).also { layers = SoftReference(it) }

    /** A roll with that many grams on it, read when one is first shown (2 MB each). */
    private fun level(grams: Int): AmsPicture.Level = levels[grams]?.get()
        ?: AmsPicture.Level(layer("level-$grams", AmsPicture.Level.WIDTH, AmsPicture.Level.HEIGHT)).also { levels[grams] = SoftReference(it) }

    private fun layer(name: String, width: Int = AmsPicture.WIDTH, height: Int = AmsPicture.HEIGHT): IntArray {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }
        val bitmap = assets.open("ams/$name.webp").use { BitmapFactory.decodeStream(it, null, options) } ?: error("assets/ams/$name.webp can't be read")
        return try {
            check(bitmap.width == width && bitmap.height == height) { "assets/ams/$name.webp is ${bitmap.width} x ${bitmap.height}" }
            IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "OrcaAmsPicture"
        const val KEEP = 4
    }
}
