package dev.skyward.rf.urban

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Reads one pixel from a Terrarium PNG tile (AWS Open Data Terrain Tiles).
 *
 * A pure-JVM PNG reader keeps the shared module free of Android classes. Only the format the
 * terrain tiles use is accepted: 8-bit RGB or RGBA, non-interlaced. The RGB value at the
 * point converts to metres as (R * 256 + G + B / 256) - 32768.
 */
internal fun decodePngPixel(png: ByteArray, px: Int, py: Int): IntArray? {
    if (png.size < 8) return null
    val sig = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10)
    for (i in sig.indices) if ((png[i].toInt() and 0xFF) != sig[i]) return null
    fun readInt(o: Int): Int =
        ((png[o].toInt() and 0xFF) shl 24) or
            ((png[o + 1].toInt() and 0xFF) shl 16) or
            ((png[o + 2].toInt() and 0xFF) shl 8) or
            (png[o + 3].toInt() and 0xFF)

    var pos = 8
    var w = 0
    var h = 0
    var colorType = -1
    var bitDepth = 0
    var interlace = 0
    val idat = ByteArrayOutputStream()
    while (pos + 8 <= png.size) {
        val len = readInt(pos)
        if (len < 0 || pos + 12 + len > png.size) break
        val type = String(png, pos + 4, 4, Charsets.US_ASCII)
        val data = pos + 8
        when (type) {
            "IHDR" -> {
                w = readInt(data)
                h = readInt(data + 4)
                bitDepth = png[data + 8].toInt() and 0xFF
                colorType = png[data + 9].toInt() and 0xFF
                interlace = png[data + 12].toInt() and 0xFF
            }
            "IDAT" -> idat.write(png, data, len)
            "IEND" -> break
        }
        pos = data + len + 4
    }
    if (w <= 0 || h <= 0 || bitDepth != 8 || interlace != 0) return null
    if (colorType != 2 && colorType != 6) return null
    if (px !in 0 until w || py !in 0 until h) return null
    val bpp = if (colorType == 6) 4 else 3
    val stride = w * bpp
    val raw = idat.toByteArray()
    if (raw.isEmpty()) return null
    val out = ByteArray(h * (stride + 1))
    val inf = Inflater()
    try {
        inf.setInput(raw)
        var off = 0
        while (off < out.size) {
            val got = inf.inflate(out, off, out.size - off)
            if (got == 0) {
                if (inf.finished() || inf.needsInput()) break
            }
            off += got
        }
        if (off < out.size) return null
    } finally {
        inf.end()
    }
    val recon = ByteArray(h * stride)
    for (y in 0 until h) {
        val filter = out[y * (stride + 1)].toInt() and 0xFF
        val row = y * (stride + 1) + 1
        val dst = y * stride
        val prev = (y - 1) * stride
        for (x in 0 until stride) {
            val rawV = out[row + x].toInt() and 0xFF
            val a = if (x >= bpp) recon[dst + x - bpp].toInt() and 0xFF else 0
            val b = if (y > 0) recon[prev + x].toInt() and 0xFF else 0
            val c = if (y > 0 && x >= bpp) recon[prev + x - bpp].toInt() and 0xFF else 0
            val v = when (filter) {
                0 -> rawV
                1 -> rawV + a
                2 -> rawV + b
                3 -> rawV + ((a + b) ushr 1)
                4 -> {
                    val p = a + b - c
                    val pa = abs(p - a)
                    val pb = abs(p - b)
                    val pc = abs(p - c)
                    rawV + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                }
                else -> return null
            }
            recon[dst + x] = (v and 0xFF).toByte()
        }
    }
    val i = py * stride + px * bpp
    return intArrayOf(
        recon[i].toInt() and 0xFF,
        recon[i + 1].toInt() and 0xFF,
        recon[i + 2].toInt() and 0xFF,
    )
}

/** Terrarium RGB to metres. */
internal fun terrariumMetres(rgb: IntArray): Double =
    (rgb[0] * 256.0 + rgb[1] + rgb[2] / 256.0) - 32768.0
