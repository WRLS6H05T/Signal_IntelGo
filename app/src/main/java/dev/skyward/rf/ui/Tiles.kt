package dev.skyward.rf.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.Semaphore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow

data class TileRef(val z: Int, val x: Int, val y: Int)

/** A cached parent tile plus the sub-rectangle of it that covers the requested child. */
data class TileFallback(
    val bitmap: Bitmap,
    val srcX: Int,
    val srcY: Int,
    val srcSize: Int,
    /** Where the parent sits in the cache, so its draw-ready wrapper can be looked up too. */
    val z: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
)

/** One cached tile, draw-ready: the image wrapper is kept so a frame never makes a new one. */
data class TileImage(val image: ImageBitmap, val srcX: Int, val srcY: Int, val srcSize: Int)

object TileSources {
    const val DARK = "dark"
    const val STREETS = "streets"

    /**
     * CARTO's basemaps now answer every tile request with an "API KEY REQUIRED" placeholder
     * image, so nothing here needs a key: both styles come from OpenStreetMap and DARK is
     * darkened when it is drawn.
     */
    fun url(source: String, z: Int, x: Int, y: Int): String =
        "https://tile.openstreetmap.org/$z/$x/$y.png"

    /** Mirror used when the main tile server is busy or refuses a request. */
    fun fallbackUrl(z: Int, x: Int, y: Int): String =
        "https://tile.openstreetmap.de/$z/$x/$y.png"

    /** Tile servers tried in order for one tile. */
    fun urls(source: String, z: Int, x: Int, y: Int): List<String> =
        listOf(url(source, z, x, y), fallbackUrl(z, x, y))

    const val USER_AGENT =
        "Signal_IntelGo/1.0 (Android; https://github.com/WRLS6H05T/Signal_IntelGo)"

    fun attribution(source: String): String = "© OpenStreetMap contributors"
}

/**
 * The two basemap palettes.
 *
 * GREY is what the app has always drawn: OSM tiles desaturated at draw time, so the live layers
 * are the only colour on the map. COLOUR turns the same tiles into an atlas - green land, blue
 * water, grey roads - by recolouring the pixels themselves, because a colour matrix can shift a
 * whole image but cannot tell a lake from a field.
 */
object MapPalettes {
    const val GREY = "grey"
    const val COLOUR = "colour"

    /**
     * The dark basemap, re-inked.
     *
     * The DARK theme draws the same OSM tiles with a 58% scrim over them, which dims Carto's own
     * street names into the ground they sit on. This palette bakes that scrim into the pixels and
     * re-sets the words light grey on a dark plate, so a label survives the dark map.
     */
    const val NIGHT = "night"
}

/**
 * The atlas colours, on a dark base like the rest of the app.
 *
 * Land is green and water blue because that is what was asked for; the tones are low enough that
 * a white aircraft pin and a magenta watch ring still read against them at night.
 */
internal object Atlas {
    const val LAND = 0xFF2C4A32.toInt()
    const val GREEN = 0xFF37603A.toInt()
    const val WATER = 0xFF1B3D63.toInt()
    /**
     * Roads: the map's one grey.
     *
     * Two steps down from the pale grey this started as. The first step was not enough on a
     * phone in daylight - the streets still read as highlights rather than as the network they
     * are - so the grey is now dark enough to hold its own against the green land around it.
     */
    const val ROAD = 0xFF565E66.toInt()
    /**
     * Built-up ground: a shade off the land, never a grey.
     *
     * These two tones used to be dark greys, and that is what put grey lines and grey dots on
     * the map: OSM Carto inks its railways, tunnels, boundaries and road casings in neutral darks,
     * and every one of them came out as stray grey ink over the green. The atlas has one grey - the
     * roads - so building fill and that inking stay in the land's own family and read as tone
     * rather than as a feature nobody asked for.
     */
    const val BUILT = 0xFF44583F.toInt()
    /** Casings, railway dashes and dash-dot lines: land in shadow, so they are not stray ink. */
    const val FAINT = 0xFF2A3A2C.toInt()
    /**
     * The words and numbers on the basemap: street names, route shields, exit numbers.
     *
     * Grey rather than white, because the brightest thing on a dark map should still be a live
     * layer rather than a street name. Carto inks a street name in #333, which came out black on
     * the atlas and sat within a couple of percent of the road grey it was written on - only the
     * larger, bolder city names still read. Re-inking the words instead of toning them with the
     * rest of the cartography is what makes a street name legible over green land and a grey road
     * alike.
     */
    const val LABEL = 0xFFC8D1DA.toInt()
}

/**
 * One source pixel as an atlas colour.
 *
 * OSM Carto draws water as the only blue fill, vegetation as the only green-led one, roads as
 * white or a warm pastel (amber for primaries, pink for motorways, yellow for secondaries), and
 * buildings, land and labels as near-neutral fills. Those four tests are what separates the
 * three things the map is asked to show, and anything they do not catch stays land, which keeps
 * a coastline readable without a vector dataset behind it.
 *
 * Neutral darks are cartography, not features - a railway's dashes and ticks, a boundary's
 * dash-dot, the casing around a street, the specks of a place name - so they are toned into the
 * land rather than left as ink. Only the roads are grey.
 */
internal fun atlasPixel(colour: Int): Int {
    val alpha = (colour ushr 24) and 0xFF
    if (alpha < 8) return colour
    val r = (colour shr 16) and 0xFF
    val g = (colour shr 8) and 0xFF
    val b = colour and 0xFF
    val hi = maxOf(r, g, b)
    val lo = minOf(r, g, b)
    val lum = (r * 299 + g * 587 + b * 114) / 1000
    val sat = if (hi == 0) 0 else (hi - lo) * 100 / hi
    val rgb = when {
        // Blue leads by a margin no land fill or road reaches.
        b - r >= 12 && b >= g -> Atlas.WATER
        // Neutral fills: the land base, buildings and casings, then the labels over them.
        sat <= 12 && lum >= 245 -> Atlas.ROAD
        sat <= 12 && lum >= 225 -> Atlas.LAND
        sat <= 12 && lum >= 150 -> Atlas.BUILT
        // The darkest neutrals are the cartography's own ink - a railway's hatching, a boundary,
        // the casing of a street, and the words. Which of those is a word is a question of shape,
        // not colour, so every one of them is toned into the land here and the words are re-inked
        // by [textMask] afterwards.
        sat <= 12 -> Atlas.FAINT
        // Yellow secondaries: red and green level, blue well below both.
        abs(r - g) <= 10 && b + 30 <= minOf(r, g) -> Atlas.ROAD
        // Amber primaries and pink motorways: red leads and blue sits under it.
        r > b && r >= g -> Atlas.ROAD
        // Vegetation: green is the leading channel.
        g > r && g > b -> Atlas.GREEN
        else -> Atlas.LAND
    }
    return (alpha shl 24) or (rgb and 0x00FFFFFF)
}

/** A tile recoloured to the atlas. Built once per tile, then cached by the store. */
internal fun atlasTone(source: Bitmap): ImageBitmap {
    val w = source.width
    val h = source.height
    val px = IntArray(w * h)
    source.getPixels(px, 0, w, 0, 0, w, h)
    // The words are found first, while the ink is still darker than every tone the recolour
    // would put it among.
    val words = textMask(px, w, h)
    for (i in px.indices) px[i] = if (words[i]) Atlas.LABEL else atlasPixel(px[i])
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out.asImageBitmap()
}

/**
 * The colours the dark basemap's cartography is re-inked in.
 *
 * The letters are grey rather than white: on a map that is already dark the brightest thing
 * should still be a live layer, not a street name.
 */
internal object NightInk {
    /** The words. Grey, but well clear of the ground the scrim leaves behind. */
    const val LETTER = 0xFFC8D1DA.toInt()
    /** The dark theme's scrim, mixed into the tile rather than drawn over the finished map. */
    const val VEIL = 0xFF050B13.toInt()
    const val VEIL_ALPHA = 0.58f
}

/**
 * The dark basemap: the scrim mixed in, and the labels readable again.
 *
 * The scrim used to be drawn over the finished map, and it took Carto's own halo with it: the
 * white ring behind every street name went as dark as the name, so a small name disappeared while
 * a large city name - bolder, and set in the darkest ink - still read. Mixing the scrim in here
 * instead lets the words be set again after it, in grey on a map that is now dark enough for them.
 *
 * Pure, so a JVM test can drive it without a Bitmap. [src] is not modified.
 */
internal fun nightPixels(src: IntArray, width: Int, height: Int): IntArray {
    val words = textMask(src, width, height)
    val out = src.copyOf()
    for (i in out.indices) {
        if (((out[i] ushr 24) and 0xFF) >= 8) out[i] = mix(out[i], NightInk.VEIL, NightInk.VEIL_ALPHA)
        if (words[i]) out[i] = (out[i] and 0xFF000000.toInt()) or (NightInk.LETTER and 0x00FFFFFF)
    }
    return out
}

/** [nightPixels] for a decoded tile. */
internal fun nightTone(source: Bitmap): ImageBitmap {
    val w = source.width
    val h = source.height
    val px = IntArray(w * h)
    source.getPixels(px, 0, w, 0, 0, w, h)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(nightPixels(px, w, h), 0, w, 0, 0, w, h)
    return out.asImageBitmap()
}

/**
 * The largest a mark can be and still be a letter.
 *
 * Carto's own labels stay inside this at every zoom: the small `size` classes sit around 8 px and
 * the largest city name around 20. A boundary's dash-dot and a station's platform lines run far
 * past it, which is one of the two things that let shape tell the words from the cartography.
 */
private const val WORDS_BOX = 20

/**
 * Which pixels are the cartography's words, found by shape rather than by colour.
 *
 * Carto inks a street name in #333 and some names in #666, on a white halo. The halo is the only
 * thing that separates a name from the road under it, and both the atlas and the dark theme's
 * scrim take it away - so the words have to be set again, which means finding them first. Colour
 * alone cannot: a railway's hatching, a boundary's dash-dot, a station's platform ticks and a
 * street's casing are the same neutral darks. Shape can - a letter is a small mark and a hatch is
 * a line - so dark neutral pixels are grouped into marks and only the small ones are words.
 *
 * Their anti-aliased edges are taken with them. Without that a one-pixel street name comes out as
 * a row of bright specks instead of a word, because only the darkest pixels of a thin stroke are
 * dark enough to have been picked up at all.
 */
internal fun textMask(pixels: IntArray, width: Int, height: Int): BooleanArray {
    val out = BooleanArray(pixels.size)
    if (width <= 0 || height <= 0 || pixels.size < width * height) return out
    val dark = BooleanArray(width * height) { isDarkInk(pixels[it]) }
    val seen = BooleanArray(width * height)
    val queue = IntArray(width * height)
    val marks = ArrayList<Mark>()
    for (start in 0 until width * height) {
        if (!dark[start] || seen[start]) continue
        var head = 0
        var tail = 0
        queue[tail++] = start
        seen[start] = true
        var x0 = start % width
        var x1 = x0
        var y0 = start / width
        var y1 = y0
        while (head < tail) {
            val i = queue[head++]
            val x = i % width
            val y = i / width
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
            for (dy in -1..1) {
                val ny = y + dy
                if (ny < 0 || ny >= height) continue
                for (dx in -1..1) {
                    val nx = x + dx
                    if (nx < 0 || nx >= width) continue
                    val j = ny * width + nx
                    if (dark[j] && !seen[j]) {
                        seen[j] = true
                        queue[tail++] = j
                    }
                }
            }
        }
        if (tail < 2) continue
        if (x1 - x0 + 1 > WORDS_BOX || y1 - y0 + 1 > WORDS_BOX) continue
        marks.add(Mark(x0, y0, x1, y1, queue.copyOf(tail)))
    }
    // A letter belongs to a word. A hatch dash, a transit symbol or a lone tick stands by itself,
    // and lifting it would scatter bright specks over a map that has more important things on it.
    for (a in marks.indices) {
        val mark = marks[a]
        var grouped = false
        for (b in marks.indices) {
            if (b == a) continue
            val other = marks[b]
            val dx = maxOf(0, maxOf(mark.x0 - other.x1, other.x0 - mark.x1))
            val dy = maxOf(0, maxOf(mark.y0 - other.y1, other.y0 - mark.y1))
            if (maxOf(dx, dy) <= 3) {
                grouped = true
                break
            }
        }
        if (grouped) for (i in mark.pixels) out[i] = true
    }
    // The anti-aliased edge belongs to the word: without it a thin name is a row of specks. Only
    // one step out, and only the half-tones - the halo is as pale as the land and is left alone.
    val words = out.copyOf()
    for (y in 0 until height) {
        for (x in 0 until width) {
            val i = y * width + x
            if (words[i]) continue
            var near = false
            for (dy in -1..1) {
                val ny = y + dy
                if (ny < 0 || ny >= height) continue
                for (dx in -1..1) {
                    val nx = x + dx
                    if (nx < 0 || nx >= width) continue
                    if (words[ny * width + nx]) {
                        near = true
                        break
                    }
                }
                if (near) break
            }
            if (near) out[i] = isEdgeInk(pixels[i])
        }
    }
    return out
}

/** One dark mark on the tile: its bounds, and the pixels it is made of. */
private class Mark(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val pixels: IntArray)

/** The core of a glyph: neutral and dark, the way Carto inks a name. */
private fun isDarkInk(colour: Int): Boolean = isNeutral(colour) && luminance(colour) <= 105

/**
 * The anti-aliased edge of one: neutral, and no brighter than a halo over land still is.
 *
 * The halo itself is left out on purpose. It is the same near-white as the land on a light tile,
 * so lifting it would paint a bright ring around every name instead of a name.
 */
private fun isEdgeInk(colour: Int): Boolean = isNeutral(colour) && luminance(colour) <= 150

/** True when a pixel is opaque and carries no hue. */
private fun isNeutral(colour: Int): Boolean {
    if (((colour ushr 24) and 0xFF) < 8) return false
    val r = (colour shr 16) and 0xFF
    val g = (colour shr 8) and 0xFF
    val b = colour and 0xFF
    val hi = maxOf(r, g, b)
    val lo = minOf(r, g, b)
    return if (hi == 0) true else (hi - lo) * 100 / hi <= 12
}

/** Rec. 601 luminance, the same weighting the atlas classifies with. */
private fun luminance(colour: Int): Int =
    (((colour shr 16) and 0xFF) * 299 + ((colour shr 8) and 0xFF) * 587 +
        (colour and 0xFF) * 114) / 1000

/** [from] moved [amount] of the way toward [to]; the alpha of [from] is kept. */
internal fun mix(from: Int, to: Int, amount: Float): Int {
    val a = amount.coerceIn(0f, 1f)
    val r = (((from shr 16) and 0xFF) * (1 - a) + ((to shr 16) and 0xFF) * a).toInt()
    val g = (((from shr 8) and 0xFF) * (1 - a) + ((to shr 8) and 0xFF) * a).toInt()
    val b = ((from and 0xFF) * (1 - a) + (to and 0xFF) * a).toInt()
    return (((from ushr 24) and 0xFF) shl 24) or (r shl 16) or (g shl 8) or b
}

/** Disk + memory cached raster tiles, loaded off the main thread. */
class TileStore(
    context: Context,
    private val http: OkHttpClient,
) {
    // Files, not cacheDir: a tile the user deliberately saved for offline use must not be the
    // first thing the system evicts when storage runs low. CLEAR TILE CACHE removes it.
    private val dir = File(context.filesDir, "tiles_v2").apply {
        mkdirs()
        // Earlier builds cached CARTO's "API KEY REQUIRED" placeholder under "tiles"; a new
        // directory means those files can never be served again.
        runCatching { File(context.cacheDir, "tiles").deleteRecursively() }
        runCatching { File(context.cacheDir, "tiles_v2").deleteRecursively() }
    }
    private val memory = object : LruCache<Long, Bitmap>(48) {
        override fun sizeOf(key: Long, value: Bitmap): Int = 1
    }
    private val inFlight = ConcurrentHashMap.newKeySet<Long>()

    // Drawing wraps each bitmap in an ImageBitmap, and doing that per tile per frame was one
    // object a tile a frame - dozens of allocations a frame for pixels that had not changed.
    // The wrappers are held beside the bitmaps, under the same key.
    private val images = object : LruCache<Long, ImageBitmap>(48) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = 1
    }

    // The coloured basemap is a per-pixel recolour of the same cached tiles, held beside them:
    // switching palette twice must not pay for the pixels twice.
    private val atlas = object : LruCache<Long, ImageBitmap>(48) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = 1
    }

    // The dark basemap: the same tiles with the scrim mixed in and the labels re-inked. A
    // per-pixel pass inside a draw call is a stutter on every pan, so it is built once here.
    private val night = object : LruCache<Long, ImageBitmap>(48) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = 1
    }

    /** Where a palette's images live: the plain tiles, the atlas, or the night ink. */
    private fun cacheFor(palette: String): LruCache<Long, ImageBitmap> = when (palette) {
        MapPalettes.COLOUR -> atlas
        MapPalettes.NIGHT -> night
        else -> images
    }

    /** One tile in [palette]. */
    private fun toned(palette: String, bmp: Bitmap): ImageBitmap = runCatching {
        when (palette) {
            MapPalettes.COLOUR -> atlasTone(bmp)
            MapPalettes.NIGHT -> nightTone(bmp)
            else -> bmp.asImageBitmap()
        }
    }.getOrElse { bmp.asImageBitmap() }

    /** One tile bitmap in [palette], for drawing on the 3D ground plane. */
    fun cachedBitmap(z: Int, x: Int, y: Int, palette: String = MapPalettes.GREY): Bitmap? {
        val k = key(z, x, y)
        if (palette == MapPalettes.GREY) return memory.get(k)
        val img = cacheFor(palette).get(k) ?: return null
        return runCatching { img.asAndroidBitmap() }.getOrNull()
    }

    private fun key(z: Int, x: Int, y: Int): Long =
        (z.toLong() shl 40) or (x.toLong() shl 20) or y.toLong()

    private fun fileFor(z: Int, x: Int, y: Int): File = File(dir, "$z/$x/$y.png")

    fun cached(z: Int, x: Int, y: Int): Bitmap? {
        memory.get(key(z, x, y))?.let { return it }
        val f = fileFor(z, x, y)
        if (!f.exists()) return null
        val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
        memory.put(key(z, x, y), bmp)
        return bmp
    }

    /**
     * A tile ready for `drawImage`. Memory only on purpose: the draw phase must never open a
     * file, decode a bitmap or recolour 65,536 pixels, because all of that is a dropped frame.
     * [load] fills these caches on a background thread and bumps the tile version when ready.
     */
    fun cachedImage(z: Int, x: Int, y: Int, palette: String = MapPalettes.GREY): ImageBitmap? {
        val k = key(z, x, y)
        val cache = cacheFor(palette)
        cache.get(k)?.let { return it }
        // The plain palette is just a wrapper around the decoded bitmap, which is cheap enough
        // to rebuild once if its wrapper was evicted ahead of the bitmap itself.
        if (palette == MapPalettes.GREY) {
            val bmp = memory.get(k) ?: return null
            return bmp.asImageBitmap().also { images.put(k, it) }
        }
        return null
    }

    /** Nearest ancestor already toned for this palette; memory only, for the draw phase. */
    fun ancestorImage(z: Int, x: Int, y: Int, palette: String = MapPalettes.GREY): TileImage? {
        val cache = cacheFor(palette)
        var cz = z
        var cx = x
        var cy = y
        while (cz > 2) {
            cz -= 1
            cx = cx shr 1
            cy = cy shr 1
            val image = cache.get(key(cz, cx, cy)) ?: continue
            val n = 1 shl (z - cz)
            val span = image.width / n
            if (span < 1) continue
            val subX = x - (cx shl (z - cz))
            val subY = y - (cy shl (z - cz))
            return TileImage(image, subX * span, subY * span, span)
        }
        return null
    }

    /**
     * Loads one tile; returns true when new pixels became available.
     *
     * [palette] is only about where the atlas recolour happens: a tone built here is built on the
     * same background thread that downloaded the tile, instead of inside the draw call, where a
     * tile arriving under a pan was 65,536 pixels of work on the frame that had no time for it.
     */
    companion object {
        /** Limits how many tile requests run at once, so a screen of tiles is not a flood. */
        private val permits = Semaphore(4)
    }

    suspend fun load(
        source: String,
        z: Int,
        x: Int,
        y: Int,
        palette: String = MapPalettes.GREY,
        /** False in offline mode: read the disk cache, never the network. */
        allowDownload: Boolean = true,
    ): Boolean {
        val k = key(z, x, y)
        val target = cacheFor(palette)
        if (memory.get(k) != null && target.get(k) != null) return false
        // Keyed by palette too: a palette switch must not be skipped because the old tone is
        // still downloading for the same tile.
        val flight = k * 31L + palette.hashCode()
        if (!inFlight.add(flight)) return false
        try {
            return withContext(Dispatchers.IO) {
                var fresh = false
                var bmp = memory.get(k)
                if (bmp == null) {
                    // A tile already on disk is decoded here rather than inside the draw call.
                    val f = fileFor(z, x, y)
                    if (f.exists()) {
                        bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                        if (bmp != null) {
                            memory.put(k, bmp)
                            fresh = true
                        }
                    }
                }
                if (bmp == null && allowDownload) {
                    var bytes: ByteArray? = null
                    for (attempt in 0 until 2) {
                        for (u in TileSources.urls(source, z, x, y)) {
                            permits.acquire()
                            try {
                                val req = Request.Builder()
                                    .url(u)
                                    .header("User-Agent", TileSources.USER_AGENT)
                                    .build()
                                val got = runCatching {
                                    http.newCall(req).execute().use { resp ->
                                        if (!resp.isSuccessful) null else resp.body?.bytes()
                                    }
                                }.getOrNull()
                                if (got != null && got.isNotEmpty()) {
                                    bytes = got
                                    break
                                }
                            } finally {
                                permits.release()
                            }
                        }
                        if (bytes != null) break
                        // The server may be busy or rate limiting a burst: wait before a retry.
                        runCatching { kotlinx.coroutines.delay(350L * (attempt + 1)) }
                    }
                    if (bytes != null) {
                        val decoded = runCatching {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }.getOrNull()
                        if (decoded != null) {
                            bmp = decoded
                            memory.put(k, decoded)
                            fresh = true
                            runCatching {
                                val f = fileFor(z, x, y)
                                f.parentFile?.mkdirs()
                                f.writeBytes(bytes)
                            }
                        }
                    }
                }
                if (bmp != null) {
                    // A toned palette is built here, on a background thread, never in a frame.
                    if (target.get(k) == null) {
                        target.put(k, toned(palette, bmp))
                        fresh = true
                    }
                }
                fresh
            }
        } finally {
            inFlight.remove(flight)
        }
    }

    /** Tiles covering the viewport for the current camera. */
    fun visible(
        source: String,
        lat: Double,
        lon: Double,
        zoom: Double,
        widthPx: Float,
        heightPx: Float,
        /** Same centre offset the projection draws with, or the tiles and the pins drift apart. */
        shiftX: Float = 0f,
    ): List<TileRef> {
        val z = zoom.toInt().coerceIn(2, 18)
        val n = 1 shl z
        val world = 256.0 * 2.0.pow(zoom)
        val tileWorld = world / n
        val cx = dev.skyward.rf.core.Geo.lonToNorm(lon) * world
        val cy = dev.skyward.rf.core.Geo.latToNorm(lat) * world
        val left = cx - widthPx / 2.0 - (if (shiftX.isFinite()) shiftX else 0f)
        val top = cy - heightPx / 2.0
        val x0 = floor(left / tileWorld).toInt()
        val x1 = floor((left + widthPx) / tileWorld).toInt()
        val y0 = floor(top / tileWorld).toInt()
        val y1 = floor((top + heightPx) / tileWorld).toInt()
        val out = ArrayList<TileRef>(24)
        for (ty in y0..y1) {
            if (ty < 0 || ty >= n) continue
            for (tx in x0..x1) {
                val wrapped = ((tx % n) + n) % n
                out.add(TileRef(z, wrapped, ty))
            }
        }
        return out
    }

    /**
     * Warms the disk cache around a point so the map still draws with no network.
     *
     * Bounded on purpose. These tiles come from a volunteer-run server, so this saves a
     * neighbourhood at street zooms - the ground you are about to walk or drive - rather than
     * a country. Coarse zooms are fetched first because they cover the whole area, so the map
     * is readable even if the download is stopped early.
     */
    suspend fun downloadArea(
        source: String,
        lat: Double,
        lon: Double,
        maxZoom: Int,
        radiusKm: Double = 3.0,
        cap: Int = 900,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int {
        if (!lat.isFinite() || !lon.isFinite()) return 0
        val zMax = maxZoom.coerceIn(11, 18)
        val zMin = (zMax - 3).coerceAtLeast(9)
        val refs = LinkedHashSet<TileRef>()
        for (z in zMin..zMax) {
            val n = 1 shl z
            // Ground width of one tile at this latitude and zoom.
            val metresPerTile = 40_075_016.0 * cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))) / n
            val span = ((radiusKm * 1000.0) / metresPerTile).toInt().coerceIn(0, 12)
            val cx = (dev.skyward.rf.core.Geo.lonToNorm(lon) * n).toInt()
            val cy = (dev.skyward.rf.core.Geo.latToNorm(lat) * n).toInt()
            for (dy in -span..span) {
                val y = cy + dy
                if (y < 0 || y >= n) continue
                for (dx in -span..span) refs.add(TileRef(z, ((cx + dx) % n + n) % n, y))
            }
            if (refs.size >= cap) break
        }
        val list = refs.take(cap)
        var saved = 0
        var done = 0
        for (t in list) {
            val missing = withContext(Dispatchers.IO) { cached(t.z, t.x, t.y) == null }
            if (missing) {
                var ok = load(source, t.z, t.x, t.y, MapPalettes.GREY, allowDownload = true)
                if (!ok) ok = load(source, t.z, t.x, t.y, MapPalettes.GREY, allowDownload = true)
                if (ok) saved++
            }
            done++
            // Not every tile: a few hundred recompositions of the label is wasted work.
            if (done % 8 == 0 || done == list.size) onProgress(done, list.size)
        }
        return saved
    }

    fun clear() {
        memory.evictAll()
        images.evictAll()
        atlas.evictAll()
        night.evictAll()
        runCatching { dir.deleteRecursively() }
        dir.mkdirs()
    }
}
