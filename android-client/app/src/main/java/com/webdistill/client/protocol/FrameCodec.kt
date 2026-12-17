package com.webdistill.client.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object FrameConstants {
    const val MAGIC: Short = 0x5744
    const val VERSION: Byte = 1
    const val HEADER_SIZE = 16

    const val REQ_URL: Byte = 0x01
    const val REQ_ACT: Byte = 0x02
    const val REQ_IMG: Byte = 0x03
    const val REQ_RESUME: Byte = 0x04
    const val REQ_AUTH_INPUT: Byte = 0x05

    const val JOB_ACK: Byte = 0x10
    const val DATA: Byte = 0x11
    const val DIFF_DATA: Byte = 0x12
    const val AUTH_SNAP: Byte = 0x13
    const val ERROR: Byte = 0x14

    const val PING: Byte = 0xFE.toByte()
    const val PONG: Byte = 0xFF.toByte()

    const val FLAG_STATELESS_DICT_ZSTD = 1
    const val FLAG_STATEFUL_STREAM_ZSTD = 2
    const val FLAG_LAST_CHUNK = 4
}

data class Frame(
    val type: Byte,
    val priority: Byte = 1,
    val flags: Byte = 0,
    val jobId: Int = 0,
    val offset: Int = 0,
    val payload: ByteArray = ByteArray(0)
) {
    fun writeTo(out: DataOutputStream) {
        val header = ByteBuffer.allocate(FrameConstants.HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        header.putShort(FrameConstants.MAGIC)
        header.put(FrameConstants.VERSION)
        header.put(type)
        header.put(priority)
        header.put(flags)
        header.putInt(jobId)
        header.putInt(offset)
        header.putShort(payload.size.toShort())
        out.write(header.array())
        if (payload.isNotEmpty()) {
            out.write(payload)
        }
        out.flush()
    }

    companion object {
        fun readFrom(input: DataInputStream): Frame {
            val headerBytes = ByteArray(FrameConstants.HEADER_SIZE)
            input.readFully(headerBytes)
            val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
            val magic = buf.short
            require(magic == FrameConstants.MAGIC) { "Invalid magic: $magic" }
            val ver = buf.get()
            require(ver == FrameConstants.VERSION) { "Unsupported version: $ver" }
            val type = buf.get()
            val priority = buf.get()
            val flags = buf.get()
            val jobId = buf.int
            val offset = buf.int
            val length = buf.short.toInt() and 0xFFFF
            val payload = ByteArray(length)
            if (length > 0) {
                input.readFully(payload)
            }
            return Frame(type, priority, flags, jobId, offset, payload)
        }
    }
}
