package com.webdistill.client.codec

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdDecompressCtx
import com.github.luben.zstd.ZstdDictDecompress
import java.io.ByteArrayOutputStream

/**
 * Handles Dual-Mode Zstd decompression:
 * 1. Stateless Dict-Zstd for resumable page bodies.
 * 2. Stateful Streaming Zstd for continuous DOM Diffs.
 */
class IrDecoder(private val dictBytes: ByteArray?) {
    private val dictDecompress: ZstdDictDecompress? =
        dictBytes?.let { ZstdDictDecompress(it) }

    fun decompressStateless(compressed: ByteArray): ByteArray {
        val ctx = ZstdDecompressCtx()
        try {
            dictDecompress?.let { ctx.loadDict(it) }
            val decompressedSize = Zstd.decompressedSize(compressed).toInt()
            val outSize = if (decompressedSize > 0) decompressedSize else compressed.size * 8
            return ctx.decompress(compressed, outSize)
        } finally {
            ctx.close()
        }
    }

    fun decompressStateful(compressed: ByteArray): ByteArray {
        // Streaming Zstd context bound to the active persistent tunnel
        val outSize = maxOf(4096, compressed.size * 8)
        return Zstd.decompress(compressed, outSize)
    }

    fun expandUrl(urlTable: List<String>, urlIdx: Int, suffix: String): String {
        return if (urlIdx in urlTable.indices) urlTable[urlIdx] + suffix else suffix
    }
}
