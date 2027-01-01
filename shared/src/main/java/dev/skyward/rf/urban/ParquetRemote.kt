package dev.skyward.rf.urban

import com.qyntrax.unzstd.ZstdDecompressor
import dev.skyward.rf.core.LatLon
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.floor

/**
 * Minimal Parquet reader for the pre-merged GlobalBuildingAtlas LoD1 mirror hosted by
 * Source Cooperative (tge-labs/globalbuildingatlas-lod1).
 *
 * Only what the scanner needs is read, over HTTP byte ranges: the footer, then the row groups
 * whose bounding-box statistics touch the phone's small area, then the bbox, height and WKB
 * geometry columns of those row groups. The files are ZSTD-compressed and plain-encoded (the
 * layout written when the 922 GeoJSON tiles were merged into Parquet).
 */
interface RangeSource {
    val size: Long
    fun read(start: Long, length: Int): ByteArray
}

internal class HttpRangeSource(
    private val client: OkHttpClient,
    url: String,
    private val userAgent: String,
) : RangeSource {
    private val httpUrl = url.toHttpUrl()
    override val size: Long by lazy {
        val req = Request.Builder().url(httpUrl).header("User-Agent", userAgent).head().build()
        client.newCall(req).execute().use { resp ->
            resp.header("Content-Length")?.toLongOrNull()
                ?: error("No content length for ${httpUrl.host}")
        }
    }

    override fun read(start: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val end = start + length - 1
        val req = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", userAgent)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Parquet range HTTP ${resp.code}")
            val body = resp.body?.bytes() ?: error("Empty Parquet range")
            if (resp.code == 206 && body.size == length) return body
            if (resp.code == 200 && body.size >= (end + 1)) {
                return body.copyOfRange(start.toInt(), (end + 1).toInt())
            }
            error("Parquet range mismatch (${body.size} bytes for $length)")
        }
    }
}

/** One Parquet column chunk inside a row group. */
internal data class PqColumn(
    val path: String,
    val type: Int,
    val codec: Int,
    val numValues: Long,
    val totalCompressed: Long,
    val dataPageOffset: Long,
    val dictionaryPageOffset: Long?,
    val minDouble: Double?,
    val maxDouble: Double?,
    val maxDef: Int,
)

internal data class PqRowGroup(val numRows: Int, val columns: Map<String, PqColumn>)

/** Thrift compact protocol reader, enough for Parquet footers and page headers. */
private class Compact(bytes: ByteArray, start: Int = 0) {
    val b = bytes
    var p = start
    fun byte(): Int = b[p++].toInt() and 0xFF
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val x = byte()
            result = result or ((x and 0x7F).toLong() shl shift)
            if (x and 0x80 == 0) break
            shift += 7
            if (shift > 63) break
        }
        return result
    }
    fun zigzag(): Long {
        val n = varint()
        return (n ushr 1) xor -(n and 1L)
    }
    fun rawDouble(): Double {
        var bits = 0L
        for (i in 0 until 8) bits = bits or ((byte().toLong()) shl (8 * i))
        return Double.fromBits(bits)
    }
    fun binary(): ByteArray {
        val len = varint().toInt()
        if (len < 0 || p + len > b.size) error("Bad Thrift binary length")
        val out = b.copyOfRange(p, p + len)
        p += len
        return out
    }
    fun value(type: Int): Any? = when (type) {
        1 -> true
        2 -> false
        3 -> byte().toLong()
        4, 5, 6 -> zigzag()
        7 -> rawDouble()
        8 -> binary()
        9, 10 -> {
            val h = byte()
            var sz = (h ushr 4) and 0x0F
            val et = h and 0x0F
            if (sz == 15) sz = varint().toInt()
            val out = ArrayList<Any?>(sz)
            for (i in 0 until sz) out.add(value(et))
            out
        }
        11 -> {
            val sz = varint().toInt()
            if (sz == 0) emptyMap() else {
                val kv = byte()
                val kt = (kv ushr 4) and 0x0F
                val vt = kv and 0x0F
                val out = HashMap<Any?, Any?>()
                for (i in 0 until sz) out[value(kt)] = value(vt)
                out
            }
        }
        12 -> readStruct()
        else -> error("Unknown Thrift type $type")
    }
    fun readStruct(): Map<Int, Any?> {
        val out = HashMap<Int, Any?>()
        var last = 0
        while (true) {
            val h = byte()
            val type = h and 0x0F
            if (type == 0) break
            val delta = (h ushr 4) and 0x0F
            val id = if (delta == 0) zigzag().toInt() else last + delta
            last = id
            out[id] = value(type)
        }
        return out
    }
}

private fun Map<Int, Any?>.asLong(id: Int): Long = (this[id] as? Long) ?: 0L
private fun Map<Int, Any?>.asDoubleBytes(id: Int): Double? {
    val bytes = this[id] as? ByteArray ?: return null
    if (bytes.size != 8) return null
    var bits = 0L
    for (i in 0 until 8) bits = bits or ((bytes[i].toLong() and 0xFF) shl (8 * i))
    return Double.fromBits(bits)
}

/** Reads and caches the footer metadata of one Parquet file. */
internal class ParquetFile(private val source: RangeSource) {
    val rowGroups: List<PqRowGroup>

    init {
        val size = source.size
        require(size >= 12) { "Parquet file too small" }
        val tail = source.read(size - 8, 8)
        require(String(tail, 4, 4, Charsets.US_ASCII) == "PAR1") { "Not a Parquet file" }
        val footerLen = readIntLE(tail, 0)
        require(footerLen in 8..64_000_000) { "Bad Parquet footer length $footerLen" }
        val footer = source.read(size - 8 - footerLen, footerLen)
        val meta = Compact(footer).readStruct()
        // Definition levels depend on how many OPTIONAL groups wrap each leaf column
        // (bbox is an optional struct, so its fields have maxDef 2, not 1).
        val schemaList = meta[2] as? List<*> ?: emptyList<Any>()
        val maxDefs = HashMap<String, Int>()
        var schemaIndex = 0
        fun readElement(path: List<String>, def: Int, root: Boolean): Int {
            if (schemaIndex >= schemaList.size) return schemaIndex
            @Suppress("UNCHECKED_CAST")
            val el = schemaList[schemaIndex++] as? Map<Int, Any?> ?: return schemaIndex
            val name = String(el[4] as? ByteArray ?: ByteArray(0), Charsets.UTF_8)
            val repType = (el[3] as? Long)?.toInt() ?: 0
            val children = (el[5] as? Long)?.toInt()
            val newPath = if (root) path else path + name
            val childDef = if (root) def else def + (if (repType == 1) 1 else 0)
            if (children != null) {
                for (i in 0 until children) readElement(newPath, childDef, false)
            } else {
                maxDefs[newPath.joinToString(".")] = childDef
            }
            return schemaIndex
        }
        if (schemaList.isNotEmpty()) readElement(emptyList(), 0, true)
        val rgs = meta[4] as? List<*> ?: emptyList<Any>()
        val parsed = ArrayList<PqRowGroup>(rgs.size)
        for (rgAny in rgs) {
            @Suppress("UNCHECKED_CAST")
            val rg = rgAny as? Map<Int, Any?> ?: continue
            val rows = rg.asLong(3).toInt()
            val cols = LinkedHashMap<String, PqColumn>()
            val colList = rg[1] as? List<*> ?: emptyList<Any>()
            for (cAny in colList) {
                @Suppress("UNCHECKED_CAST")
                val cc = cAny as? Map<Int, Any?> ?: continue
                @Suppress("UNCHECKED_CAST")
                val md = cc[3] as? Map<Int, Any?> ?: continue
                val pathList = md[3] as? List<*> ?: emptyList<Any>()
                val path = pathList.joinToString(".") { item ->
                    String(item as? ByteArray ?: ByteArray(0), Charsets.UTF_8)
                }
                val type = md.asLong(1).toInt()
                val codec = md.asLong(4).toInt()
                val numValues = md.asLong(5)
                val totalCompressed = md.asLong(7)
                val dataOffset = md.asLong(9)
                val dictOffset = (md[11] as? Long)?.takeIf { it > 0 }
                @Suppress("UNCHECKED_CAST")
                val stats = md[12] as? Map<Int, Any?>
                val mn = stats?.asDoubleBytes(6) ?: stats?.asDoubleBytes(2)
                val mx = stats?.asDoubleBytes(5) ?: stats?.asDoubleBytes(1)
                cols[path] = PqColumn(
                    path, type, codec, numValues, totalCompressed, dataOffset, dictOffset, mn, mx,
                    maxDef = maxDefs[path] ?: 1,
                )
            }
            parsed.add(PqRowGroup(rows, cols))
        }
        rowGroups = parsed
    }

    /** Reads the PLAIN optional values of a column chunk as raw bytes (null marked by null entry). */
    fun readPlainBytes(col: PqColumn): Array<ByteArray?> {
        val start = minOf(col.dataPageOffset, col.dictionaryPageOffset ?: Long.MAX_VALUE)
        // Compressed chunks are far smaller than int; guard against bad metadata.
        require(col.totalCompressed in 1..64_000_000L) { "Unsupported Parquet chunk size ${col.totalCompressed}" }
        val chunk = source.read(start, col.totalCompressed.toInt())
        val out = arrayOfNulls<ByteArray>(col.numValues.toInt())
        var p = 0
        var row = 0
        while (p + 4 <= chunk.size && row < out.size) {
            val thrift = Compact(chunk, p)
            val header = thrift.readStruct()
            p = thrift.p
            val pageType = header.asLong(1).toInt()
            val uncompressedSize = header.asLong(2).toInt()
            val compressedSize = header.asLong(3).toInt()
            if (compressedSize < 0 || p + compressedSize > chunk.size) break
            val payload = chunk.copyOfRange(p, p + compressedSize)
            p += compressedSize
            if (pageType == 2) continue // dictionary page, not used by these PLAIN columns
            val body = decompress(payload, col.codec, uncompressedSize)
            when (pageType) {
                0 -> {
                    @Suppress("UNCHECKED_CAST")
                    val dph = header[5] as? Map<Int, Any?> ?: continue
                    val n = dph.asLong(1).toInt()
                    val encoding = dph.asLong(2).toInt()
                    if (encoding != 0) error("Unsupported Parquet page encoding $encoding")
                    val present = decodeDefLevelsV1(body, n, col.maxDef)
                    var q = present.second
                    for (i in 0 until n.coerceAtMost(out.size - row)) {
                        if (!present.first[i]) continue
                        val item = readPlainItem(body, q, col.type)
                        out[row + i] = item.first
                        q = item.second
                    }
                    row += n
                }
                3 -> {
                    @Suppress("UNCHECKED_CAST")
                    val v2 = header[8] as? Map<Int, Any?> ?: continue
                    val n = v2.asLong(1).toInt()
                    val encoding = v2.asLong(4).toInt()
                    if (encoding != 0) error("Unsupported Parquet page encoding $encoding")
                    val defLen = v2.asLong(5).toInt()
                    val repLen = v2.asLong(6).toInt()
                    val isCompressed = (v2[7] as? Boolean) ?: true
                    val levelsEnd = repLen + defLen
                    val rawValues = payload.copyOfRange(levelsEnd, payload.size)
                    val values = if (isCompressed) decompress(rawValues, col.codec, uncompressedSize - levelsEnd) else rawValues
                    val defs = if (defLen > 0) {
                        decodeDefLevelsRaw(payload.copyOfRange(repLen, repLen + defLen), n, col.maxDef)
                    } else {
                        BooleanArray(n) { true }
                    }
                    var q = 0
                    for (i in 0 until n.coerceAtMost(out.size - row)) {
                        if (!defs[i]) continue
                        val item = readPlainItem(values, q, col.type)
                        out[row + i] = item.first
                        q = item.second
                    }
                    row += n
                }
            }
        }
        return out
    }

    private fun decompress(payload: ByteArray, codec: Int, uncompressedSize: Int): ByteArray {
        if (codec == 0) return payload
        if (codec != 6) error("Unsupported Parquet codec $codec")
        val out = ByteArray(uncompressedSize.coerceAtLeast(1))
        ZstdDecompressor().decompress(payload, 0, payload.size, out, 0, out.size)
        return out
    }

    /** RLE/bit-packed definition levels; a row is present when its level equals maxDef. */
    private fun decodeDefLevelsV1(body: ByteArray, n: Int, maxDef: Int): Pair<BooleanArray, Int> {
        if (body.size < 4) error("Truncated definition levels")
        val len = readIntLE(body, 0)
        if (len < 0 || 4 + len > body.size) error("Bad definition levels length")
        val defs = decodeDefLevelsRaw(body.copyOfRange(4, 4 + len), n, maxDef)
        return defs to (4 + len)
    }

    private fun decodeDefLevelsRaw(data: ByteArray, n: Int, maxDef: Int): BooleanArray {
        val out = BooleanArray(n)
        val bitWidth = maxOf(1, 32 - Integer.numberOfLeadingZeros(maxDef))
        val valueBytes = (bitWidth + 7) / 8
        var pos = 0
        var filled = 0
        fun varint(): Int {
            var v = 0
            var shift = 0
            while (pos < data.size) {
                val x = data[pos++].toInt() and 0xFF
                v = v or ((x and 0x7F) shl shift)
                if (x and 0x80 == 0) break
                shift += 7
            }
            return v
        }
        while (filled < n && pos < data.size) {
            val header = varint()
            if (header and 1 == 0) {
                val run = header ushr 1
                if (pos + valueBytes > data.size) break
                var value = 0
                for (k in 0 until valueBytes) value = value or ((data[pos++].toInt() and 0xFF) shl (8 * k))
                var i = 0
                while (i < run && filled < n) {
                    out[filled++] = value == maxDef
                    i++
                }
            } else {
                val groups = header ushr 1
                val totalBits = groups * 8 * bitWidth
                val bytes = totalBits / 8
                val bitPos = pos * 8
                var i = 0
                while (i < groups * 8 && filled < n) {
                    var value = 0
                    var b = 0
                    while (b < bitWidth) {
                        val absolute = bitPos + i * bitWidth + b
                        val byteIndex = absolute / 8
                        if (byteIndex >= data.size) break
                        val bit = (data[byteIndex].toInt() ushr (absolute % 8)) and 1
                        value = value or (bit shl b)
                        b++
                    }
                    out[filled++] = value == maxDef
                    i++
                }
                pos = (pos + bytes).coerceAtMost(data.size)
            }
        }
        return out
    }

    private fun readPlainItem(body: ByteArray, offset: Int, type: Int): Pair<ByteArray, Int> {
        return when (type) {
            5 -> { // DOUBLE
                require(offset + 8 <= body.size) { "Truncated double" }
                body.copyOfRange(offset, offset + 8) to (offset + 8)
            }
            6 -> { // BYTE_ARRAY
                require(offset + 4 <= body.size) { "Truncated byte array" }
                val len = readIntLE(body, offset)
                require(len >= 0 && offset + 4 + len <= body.size) { "Bad byte array length" }
                body.copyOfRange(offset + 4, offset + 4 + len) to (offset + 4 + len)
            }
            else -> error("Unsupported Parquet column type $type")
        }
    }
}

private fun readIntLE(b: ByteArray, o: Int): Int =
    (b[o].toInt() and 0xFF) or
        ((b[o + 1].toInt() and 0xFF) shl 8) or
        ((b[o + 2].toInt() and 0xFF) shl 16) or
        ((b[o + 3].toInt() and 0xFF) shl 24)

internal fun doubleLE(b: ByteArray): Double {
    var bits = 0L
    for (i in 0 until 8) bits = bits or ((b[i].toLong() and 0xFF) shl (8 * i))
    return Double.fromBits(bits)
}

/** Tile file name for the 5 by 5 degree GBA tile that holds this point. */
internal fun gbaTileName(lat: Double, lon: Double): String {
    val lonMin = floor(lon / 5.0).toInt() * 5
    val latMin = floor(lat / 5.0).toInt() * 5
    val lonMax = lonMin + 5
    val latMax = latMin + 5
    fun ew(v: Int) = if (v < 0) String.format(Locale.US, "w%03d", -v) else String.format(Locale.US, "e%03d", v)
    fun ns(v: Int) = if (v < 0) String.format(Locale.US, "s%02d", -v) else String.format(Locale.US, "n%02d", v)
    return "${ew(lonMin)}_${ns(latMax)}_${ew(lonMax)}_${ns(latMin)}.parquet"
}

/** Parses WKB Polygon/MultiPolygon and returns the outer rings (lon, lat). */
internal fun wkbRings(bytes: ByteArray): List<List<LatLon>> {
    var p = 0
    fun u8(): Int = bytes[p++].toInt() and 0xFF
    fun u32(): Long {
        var v = 0L
        for (i in 0 until 4) v = v or ((u8().toLong()) shl (8 * i))
        return v
    }
    fun u32be(): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or u8().toLong()
        return v
    }
    fun f64(le: Boolean): Double {
        var bits = 0L
        if (le) {
            for (i in 0 until 8) bits = bits or (u8().toLong() shl (8 * i))
        } else {
            for (i in 0 until 8) bits = (bits shl 8) or u8().toLong()
        }
        return Double.fromBits(bits)
    }
    fun readPolygon(le: Boolean, type: Long): List<LatLon>? {
        val rings = u32().toIntOrNull() ?: return null
        var outer: List<LatLon>? = null
        var outerArea = -1.0
        for (r in 0 until rings) {
            val n = u32().toIntOrNull() ?: return null
            if (n < 0 || n > 1_000_000) return null
            val pts = ArrayList<LatLon>(n)
            for (i in 0 until n) {
                val x = f64(le)
                val y = f64(le)
                pts.add(LatLon(y, x))
            }
            if (r == 0) outer = pts
        }
        return outer
    }
    val ringsOut = ArrayList<List<LatLon>>()
    try {
        while (p + 5 <= bytes.size) {
            val order = u8()
            val le = order == 1
            val type = if (le) u32() else u32be()
            when (type and 0xFF) {
                3L -> { // Polygon
                    readPolygon(le, type)?.let { if (it.size >= 3) ringsOut.add(it) }
                }
                6L -> { // MultiPolygon
                    val count = u32().toIntOrNull() ?: break
                    if (count < 0 || count > 10_000) break
                    for (i in 0 until count) {
                        val subOrder = u8()
                        val subLe = subOrder == 1
                        val subType = if (subLe) u32() else u32be()
                        if ((subType and 0xFF) != 3L) break
                        readPolygon(subLe, subType)?.let { if (it.size >= 3) ringsOut.add(it) }
                    }
                }
                else -> break
            }
            if (ringsOut.isNotEmpty()) break
        }
    } catch (e: Exception) {
        // Truncated or unusual geometry: keep whatever rings were read.
    }
    return ringsOut
}

private fun Long.toIntOrNull(): Int? = if (this in 0..Int.MAX_VALUE) toInt() else null
