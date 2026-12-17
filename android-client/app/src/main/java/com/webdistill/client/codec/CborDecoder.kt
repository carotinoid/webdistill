package com.webdistill.client.codec

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight RFC 8949 CBOR decoder for heterogeneous DocumentIR, DocumentDiff,
 * JOB_ACK, and ERROR payloads sent by the WebDistill proxy server.
 */
object CborDecoder {

    fun decode(bytes: ByteArray): Any? {
        if (bytes.isEmpty()) return null
        val reader = Reader(bytes)
        return reader.readItem()
    }

    @Suppress("UNCHECKED_CAST")
    fun decodeMap(bytes: ByteArray): Map<String, Any?> {
        val decoded = decode(bytes)
        if (decoded is Map<*, *>) {
            val out = LinkedHashMap<String, Any?>(decoded.size)
            for ((k, v) in decoded) {
                if (k != null) out[k.toString()] = v
            }
            return out
        }
        return emptyMap()
    }

    private class Reader(private val data: ByteArray) {
        private var pos = 0

        fun readItem(): Any? {
            if (pos >= data.size) throw IllegalStateException("Unexpected end of CBOR input")
            val initial = data[pos++].toInt() and 0xFF
            val major = initial ushr 5
            val additional = initial and 0x1F

            return when (major) {
                0 -> readLength(additional)
                1 -> -1L - readLength(additional)
                2 -> readByteString(additional)
                3 -> readTextString(additional)
                4 -> readArray(additional)
                5 -> readMap(additional)
                6 -> {
                    // Semantic tag: skip tag number and decode tagged value
                    readLength(additional)
                    readItem()
                }
                7 -> readSimpleOrFloat(additional)
                else -> null
            }
        }

        private fun readLength(additional: Int): Long {
            return when {
                additional < 24 -> additional.toLong()
                additional == 24 -> readU8().toLong()
                additional == 25 -> readU16().toLong()
                additional == 26 -> readU32()
                additional == 27 -> readU64()
                else -> throw IllegalArgumentException("Invalid CBOR additional info: $additional")
            }
        }

        private fun readByteString(additional: Int): ByteArray {
            if (additional == 31) {
                val chunks = ArrayList<ByteArray>()
                var total = 0
                while (!peekBreak()) {
                    val chunk = readItem() as? ByteArray ?: ByteArray(0)
                    chunks.add(chunk)
                    total += chunk.size
                }
                pos++ // consume 0xFF break
                val out = ByteArray(total)
                var offset = 0
                for (c in chunks) {
                    System.arraycopy(c, 0, out, offset, c.size)
                    offset += c.size
                }
                return out
            }
            val len = readLength(additional).toInt()
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        private fun readTextString(additional: Int): String {
            if (additional == 31) {
                val sb = StringBuilder()
                while (!peekBreak()) {
                    sb.append(readItem()?.toString() ?: "")
                }
                pos++ // consume 0xFF break
                return sb.toString()
            }
            val len = readLength(additional).toInt()
            val str = String(data, pos, len, Charsets.UTF_8)
            pos += len
            return str
        }

        private fun readArray(additional: Int): List<Any?> {
            val list = ArrayList<Any?>()
            if (additional == 31) {
                while (!peekBreak()) {
                    list.add(readItem())
                }
                pos++ // consume 0xFF break
            } else {
                val len = readLength(additional).toInt()
                list.ensureCapacity(len)
                for (i in 0 until len) {
                    list.add(readItem())
                }
            }
            return list
        }

        private fun readMap(additional: Int): Map<Any?, Any?> {
            val map = LinkedHashMap<Any?, Any?>()
            if (additional == 31) {
                while (!peekBreak()) {
                    val k = readItem()
                    val v = readItem()
                    map[k] = v
                }
                pos++ // consume 0xFF break
            } else {
                val len = readLength(additional).toInt()
                for (i in 0 until len) {
                    val k = readItem()
                    val v = readItem()
                    map[k] = v
                }
            }
            return map
        }

        private fun readSimpleOrFloat(additional: Int): Any? {
            return when (additional) {
                20 -> false
                21 -> true
                22, 23 -> null
                24 -> readU8()
                25 -> decodeHalfFloat(readU16())
                26 -> {
                    val bits = readU32().toInt()
                    java.lang.Float.intBitsToFloat(bits).toDouble()
                }
                27 -> {
                    val bits = readU64()
                    java.lang.Double.longBitsToDouble(bits)
                }
                else -> null
            }
        }

        private fun peekBreak(): Boolean {
            return pos < data.size && (data[pos].toInt() and 0xFF) == 0xFF
        }

        private fun readU8(): Int = data[pos++].toInt() and 0xFF

        private fun readU16(): Int {
            val b0 = data[pos++].toInt() and 0xFF
            val b1 = data[pos++].toInt() and 0xFF
            return (b0 shl 8) or b1
        }

        private fun readU32(): Long {
            val buf = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN)
            pos += 4
            return buf.int.toLong() and 0xFFFFFFFFL
        }

        private fun readU64(): Long {
            val buf = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.BIG_ENDIAN)
            pos += 8
            return buf.long
        }

        private fun decodeHalfFloat(half: Int): Double {
            val sign = if ((half and 0x8000) != 0) -1.0 else 1.0
            val exp = (half ushr 10) and 0x1F
            val mant = half and 0x03FF
            return when (exp) {
                0 -> sign * Math.pow(2.0, -14.0) * (mant / 1024.0)
                31 -> if (mant == 0) sign * Double.POSITIVE_INFINITY else Double.NaN
                else -> sign * Math.pow(2.0, (exp - 15).toDouble()) * (1.0 + mant / 1024.0)
            }
        }
    }
}

data class DocumentIr(
    val pageId: Int,
    val title: String,
    val baseUrl: String,
    val urlTable: List<String>,
    val blocks: List<List<Any?>>,
    val nextUrl: String? = null
) {
    companion object {
        fun fromMap(map: Map<String, Any?>): DocumentIr {
            val pageId = (map["page_id"] as? Number)?.toInt() ?: 0
            val title = map["title"]?.toString() ?: ""
            val baseUrl = map["base_url"]?.toString() ?: ""
            val urlTable = (map["url_table"] as? List<*>)?.map { it?.toString() ?: "" } ?: emptyList()
            val blocks = (map["blocks"] as? List<*>)?.mapNotNull { blk ->
                (blk as? List<*>)?.map { it }
            } ?: emptyList()
            val nextUrl = map["next_url"]?.toString()?.takeIf { it.isNotBlank() }
            return DocumentIr(pageId, title, baseUrl, urlTable, blocks, nextUrl)
        }

        fun applyDiff(base: DocumentIr, diffMap: Map<String, Any?>): DocumentIr {
            val oldBlocks = base.blocks
            val result = ArrayList<List<Any?>>()
            var cursor = 0
            val ops = diffMap["ops"] as? List<*> ?: emptyList<Any?>()
            for (opObj in ops) {
                val op = opObj as? List<*> ?: continue
                val kind = op.getOrNull(0)?.toString() ?: continue
                when (kind) {
                    "R" -> {
                        val i1 = (op.getOrNull(1) as? Number)?.toInt() ?: continue
                        val i2 = (op.getOrNull(2) as? Number)?.toInt() ?: continue
                        val replacement = (op.getOrNull(3) as? List<*>)?.mapNotNull { it as? List<Any?> } ?: emptyList()
                        if (cursor < i1) result.addAll(oldBlocks.subList(cursor, minOf(i1, oldBlocks.size)))
                        result.addAll(replacement)
                        cursor = minOf(i2, oldBlocks.size)
                    }
                    "D" -> {
                        val i1 = (op.getOrNull(1) as? Number)?.toInt() ?: continue
                        val i2 = (op.getOrNull(2) as? Number)?.toInt() ?: continue
                        if (cursor < i1) result.addAll(oldBlocks.subList(cursor, minOf(i1, oldBlocks.size)))
                        cursor = minOf(i2, oldBlocks.size)
                    }
                    "A" -> {
                        val i1 = (op.getOrNull(1) as? Number)?.toInt() ?: continue
                        val inserted = (op.getOrNull(2) as? List<*>)?.mapNotNull { it as? List<Any?> } ?: emptyList()
                        if (cursor < i1) result.addAll(oldBlocks.subList(cursor, minOf(i1, oldBlocks.size)))
                        result.addAll(inserted)
                        cursor = minOf(i1, oldBlocks.size)
                    }
                }
            }
            if (cursor < oldBlocks.size) {
                result.addAll(oldBlocks.subList(cursor, oldBlocks.size))
            }
            val newPageId = (diffMap["page_id"] as? Number)?.toInt() ?: base.pageId
            val newTitle = diffMap["title"]?.toString()?.takeIf { it.isNotEmpty() } ?: base.title
            val newBaseUrl = diffMap["base_url"]?.toString()?.takeIf { it.isNotEmpty() } ?: base.baseUrl
            val newUrlTable = (diffMap["url_table"] as? List<*>)?.map { it?.toString() ?: "" } ?: base.urlTable
            val newNextUrl = diffMap["next_url"]?.toString()?.takeIf { it.isNotBlank() } ?: base.nextUrl
            return DocumentIr(newPageId, newTitle, newBaseUrl, newUrlTable, result, newNextUrl)
        }
    }
}
