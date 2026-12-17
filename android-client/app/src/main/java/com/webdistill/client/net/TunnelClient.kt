package com.webdistill.client.net

import com.webdistill.client.protocol.Frame
import com.webdistill.client.protocol.FrameConstants
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Single persistent TLS 1.3 multiplexed tunnel client.
 * - Maintains one socket (zero per-page DNS/TCP/TLS handshakes).
 * - Automatically sends REQ_RESUME(job_id, last_offset) on reconnect.
 */
class TunnelClient(
    private val host: String,
    private val port: Int,
    private val useTls: Boolean = true,
    private val onJobComplete: (jobId: Int, frameType: Byte, flags: Byte, payload: ByteArray) -> Unit,
    private val onStatusChange: (String) -> Unit,
    private val onJobAck: (jobId: Int, payload: ByteArray) -> Unit = { _, _ -> },
    private val onError: (jobId: Int, payload: ByteArray) -> Unit = { _, _ -> }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbound = Channel<Frame>(capacity = Channel.UNLIMITED)
    private val partialBuffers = ConcurrentHashMap<Int, ByteArrayOutputStream>()
    private var socket: Socket? = null

    fun start() {
        scope.launch {
            var backoffMs = 1000L
            while (isActive) {
                try {
                    val mode = if (useTls) "TLS 1.3" else "Plain"
                    onStatusChange("Connecting to $host:$port ($mode)...")
                    val sock = connectSocket()
                    socket = sock
                    backoffMs = 1000L
                    onStatusChange("Connected ($mode) · $host:$port")

                    // Auto-resume any interrupted downloads from exact byte offset
                    for ((jobId, buf) in partialBuffers) {
                        sendFrame(
                            Frame(
                                type = FrameConstants.REQ_RESUME,
                                priority = 0,
                                jobId = jobId,
                                offset = buf.size()
                            )
                        )
                    }

                    val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))

                    val writerJob = launch {
                        for (frame in outbound) {
                            frame.writeTo(output)
                        }
                    }

                    try {
                        while (isActive) {
                            val frame = Frame.readFrom(input)
                            handleIncoming(frame)
                        }
                    } finally {
                        writerJob.cancel()
                        sock.close()
                    }
                } catch (e: Exception) {
                    onStatusChange("Disconnected (${e.message}), retrying...")
                    delay(backoffMs)
                    backoffMs = minOf(backoffMs * 2, 15000L)
                }
            }
        }
    }

    private fun connectSocket(): Socket {
        return if (useTls) {
            val ssl = SSLSocketFactory.getDefault().createSocket(host, port) as SSLSocket
            ssl.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2")
            ssl.tcpNoDelay = true
            ssl.startHandshake()
            ssl
        } else {
            Socket(host, port).apply { tcpNoDelay = true }
        }
    }

    fun sendFrame(frame: Frame) {
        outbound.trySend(frame)
    }

    private fun handleIncoming(frame: Frame) {
        when (frame.type) {
            FrameConstants.DATA, FrameConstants.DIFF_DATA, FrameConstants.AUTH_SNAP -> {
                val buf = partialBuffers.computeIfAbsent(frame.jobId) { ByteArrayOutputStream() }
                if (frame.offset == buf.size()) {
                    buf.write(frame.payload)
                }
                val isLast = (frame.flags.toInt() and FrameConstants.FLAG_LAST_CHUNK) != 0
                if (isLast) {
                    val complete = buf.toByteArray()
                    partialBuffers.remove(frame.jobId)
                    onJobComplete(frame.jobId, frame.type, frame.flags, complete)
                }
            }
            FrameConstants.JOB_ACK -> {
                onJobAck(frame.jobId, frame.payload)
                onStatusChange("Receiving job #${frame.jobId}...")
            }
            FrameConstants.ERROR -> {
                onError(frame.jobId, frame.payload)
            }
        }
    }

    fun stop() {
        scope.cancel()
        val s = socket
        socket = null
        if (s != null) {
            Thread { runCatching { s.close() } }.start()
        }
    }
}
