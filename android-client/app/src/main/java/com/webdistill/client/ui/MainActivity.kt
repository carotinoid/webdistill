package com.webdistill.client.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.webdistill.client.codec.IrDecoder
import com.webdistill.client.net.TunnelClient
import com.webdistill.client.protocol.Frame
import com.webdistill.client.protocol.FrameConstants
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.encodeToByteArray

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var urlInput: EditText
    private lateinit var webView: WebView
    private lateinit var tunnel: TunnelClient
    private lateinit var decoder: IrDecoder
    private var currentPageId: Int = 0
    private var darkMode: Boolean = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Load bundled pre-trained Zstd dictionary if present in assets
        val dictBytes = runCatching { assets.open("zstd_dict.bin").readBytes() }.getOrNull()
        decoder = IrDecoder(dictBytes)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        urlInput = EditText(this).apply {
            hint = "https://example.com"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val goBtn = Button(this).apply {
            text = "이동"
            setOnClickListener { navigateTo(urlInput.text.toString().trim()) }
        }
        val themeBtn = Button(this).apply {
            text = "테마"
            setOnClickListener { darkMode = !darkMode }
        }
        topBar.addView(urlInput)
        topBar.addView(goBtn)
        topBar.addView(themeBtn)

        statusView = TextView(this).apply { text = "Idle" }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.loadsImagesAutomatically = true
            addJavascriptInterface(WebBridge(), "AndroidBridge")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        root.addView(topBar)
        root.addView(statusView)
        root.addView(webView)
        setContentView(root)

        tunnel = TunnelClient(
            host = "10.0.2.2", // Replace with your ARM64 proxy server host
            port = 8443,
            useTls = false,
            onJobComplete = { jobId, frameType, flags, payload ->
                runOnUiThread {
                    val raw = when {
                        (flags.toInt() and FrameConstants.FLAG_STATELESS_DICT_ZSTD) != 0 ->
                            decoder.decompressStateless(payload)
                        (flags.toInt() and FrameConstants.FLAG_STATEFUL_STREAM_ZSTD) != 0 ->
                            decoder.decompressStateful(payload)
                        else -> payload
                    }
                    statusView.text = "Job #$jobId loaded (${payload.size}B compressed -> ${raw.size}B)"
                    val html = LocalHtmlRenderer.wrapDocument(
                        title = "Page #$jobId",
                        bodyHtml = "<p>수신 완료: ${payload.size} bytes (복원 ${raw.size} bytes)</p>",
                        darkMode = darkMode
                    )
                    webView.loadDataWithBaseURL("https://local.wd/", html, "text/html", "utf-8", null)
                }
            },
            onStatusChange = { status ->
                runOnUiThread { statusView.text = status }
            }
        )
        tunnel.start()
    }

    private fun navigateTo(url: String) {
        if (url.isEmpty()) return
        val cborPayload = Cbor.encodeToByteArray(mapOf("url" to url, "profile_id" to "default"))
        tunnel.sendFrame(Frame(type = FrameConstants.REQ_URL, priority = 1, payload = cborPayload))
    }

    inner class WebBridge {
        @JavascriptInterface
        fun onNavigate(url: String) = runOnUiThread {
            urlInput.setText(url)
            navigateTo(url)
        }

        @JavascriptInterface
        fun onAction(actId: Int, value: String) {
            val payload = Cbor.encodeToByteArray(
                mapOf("page_id" to currentPageId.toString(), "act_id" to actId.toString(), "payload" to value)
            )
            tunnel.sendFrame(Frame(type = FrameConstants.REQ_ACT, priority = 0, payload = payload))
        }

        @JavascriptInterface
        fun onRequestImage(imgId: Int) {
            val payload = Cbor.encodeToByteArray(
                mapOf("page_id" to currentPageId.toString(), "img_id" to imgId.toString())
            )
            tunnel.sendFrame(Frame(type = FrameConstants.REQ_IMG, priority = 2, payload = payload))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        tunnel.stop()
    }
}
