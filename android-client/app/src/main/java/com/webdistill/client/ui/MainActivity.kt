package com.webdistill.client.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.webdistill.client.codec.CborDecoder
import com.webdistill.client.codec.DocumentIr
import com.webdistill.client.codec.IrDecoder
import com.webdistill.client.net.TunnelClient
import com.webdistill.client.protocol.Frame
import com.webdistill.client.protocol.FrameConstants
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.encodeToByteArray
import java.util.concurrent.ConcurrentHashMap

class MainActivity : AppCompatActivity() {

    private companion object {
        const val PREFS_NAME = "webdistill_prefs"
        const val KEY_HOST = "server_host"
        const val KEY_PORT = "server_port"
        const val KEY_USE_TLS = "use_tls"
        const val KEY_PROFILE_ID = "profile_id"
        const val DEFAULT_HOST = "10.0.2.2"
        const val DEFAULT_PORT = 8443
        const val DEFAULT_USE_TLS = false
        const val DEFAULT_PROFILE_ID = "default"
    }

    private lateinit var statusView: TextView
    private lateinit var urlInput: EditText
    private lateinit var webView: WebView
    private var tunnel: TunnelClient? = null
    private lateinit var decoder: IrDecoder
    private var currentPageId: Int = 0
    private var currentDoc: DocumentIr? = null
    private var darkMode: Boolean = false
    private val jobMeta = ConcurrentHashMap<Int, Map<String, Any?>>()

    private var serverHost: String = DEFAULT_HOST
    private var serverPort: Int = DEFAULT_PORT
    private var useTls: Boolean = DEFAULT_USE_TLS
    private var profileId: String = DEFAULT_PROFILE_ID

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadSettings()

        // Load bundled pre-trained Zstd dictionary if present in assets
        val dictBytes = runCatching { assets.open("zstd_dict.bin").readBytes() }.getOrNull()
        decoder = IrDecoder(dictBytes)

        val container = FrameLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        urlInput = EditText(this).apply {
            hint = "https://example.com"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                val isGoAction = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_SEND
                val isEnterKey = event != null &&
                    event.keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                if (isGoAction || isEnterKey) {
                    submitUrl()
                    true
                } else {
                    false
                }
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                    submitUrl()
                    true
                } else {
                    false
                }
            }
        }
        val goBtn = Button(this).apply {
            text = "이동"
            setOnClickListener { submitUrl() }
        }
        val themeBtn = Button(this).apply {
            text = "테마"
            setOnClickListener {
                darkMode = !darkMode
                currentDoc?.let { renderCurrentDoc(it) }
            }
        }
        topBar.addView(urlInput)
        topBar.addView(goBtn)
        topBar.addView(themeBtn)

        statusView = TextView(this).apply {
            text = "Idle"
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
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

        val settingsFab = FloatingActionButton(this).apply {
            contentDescription = "서버 및 TLS 설정"
            setImageResource(android.R.drawable.ic_menu_preferences)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                setMargins(0, 0, dp(20), dp(20))
            }
            setOnClickListener { showSettingsDialog() }
        }

        container.addView(root)
        container.addView(settingsFab)
        setContentView(container)

        reconnectTunnel()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun submitUrl() {
        val raw = urlInput.text.toString().trim()
        if (raw.isEmpty()) return
        val normalized = if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            raw
        } else {
            "https://$raw"
        }
        urlInput.setText(normalized)
        urlInput.setSelection(normalized.length)
        hideKeyboard()
        navigateTo(normalized)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(urlInput.windowToken, 0)
        urlInput.clearFocus()
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        serverHost = prefs.getString(KEY_HOST, DEFAULT_HOST) ?: DEFAULT_HOST
        serverPort = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        useTls = prefs.getBoolean(KEY_USE_TLS, DEFAULT_USE_TLS)
        profileId = prefs.getString(KEY_PROFILE_ID, DEFAULT_PROFILE_ID) ?: DEFAULT_PROFILE_ID
    }

    private fun saveSettings(host: String, port: Int, tls: Boolean, profile: String) {
        serverHost = host
        serverPort = port
        useTls = tls
        profileId = profile
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_HOST, host)
            .putInt(KEY_PORT, port)
            .putBoolean(KEY_USE_TLS, tls)
            .putString(KEY_PROFILE_ID, profile)
            .apply()
    }

    private fun showSettingsDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }

        val hostLabel = TextView(this).apply { text = "프록시 서버 주소 (Host / IP)" }
        val hostEdit = EditText(this).apply {
            hint = "예: proxy.example.com 또는 10.0.2.2"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(serverHost)
        }

        val portLabel = TextView(this).apply {
            text = "포트 (Port)"
            setPadding(0, dp(10), 0, 0)
        }
        val portEdit = EditText(this).apply {
            hint = "8443"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(serverPort.toString())
        }

        val tlsSwitch = SwitchCompat(this).apply {
            text = "TLS 1.3 암호화 사용"
            isChecked = useTls
            setPadding(0, dp(12), 0, dp(8))
        }

        val profileLabel = TextView(this).apply {
            text = "AuthVault 프로필 ID (선택)"
            setPadding(0, dp(6), 0, 0)
        }
        val profileEdit = EditText(this).apply {
            hint = "default"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(profileId)
        }

        form.addView(hostLabel)
        form.addView(hostEdit)
        form.addView(portLabel)
        form.addView(portEdit)
        form.addView(tlsSwitch)
        form.addView(profileLabel)
        form.addView(profileEdit)

        AlertDialog.Builder(this)
            .setTitle("서버 및 TLS 설정")
            .setView(form)
            .setPositiveButton("저장 및 재연결") { _, _ ->
                val newHost = hostEdit.text.toString().trim()
                val newPort = portEdit.text.toString().trim().toIntOrNull()
                val newProfile = profileEdit.text.toString().trim().ifEmpty { DEFAULT_PROFILE_ID }

                if (newHost.isEmpty()) {
                    Toast.makeText(this, "서버 주소를 입력해 주세요.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (newPort == null || newPort !in 1..65535) {
                    Toast.makeText(this, "포트는 1~65535 사이의 숫자여야 합니다.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                saveSettings(newHost, newPort, tlsSwitch.isChecked, newProfile)
                reconnectTunnel()
                Toast.makeText(
                    this,
                    "연결 설정 저장됨: $newHost:$newPort (${if (tlsSwitch.isChecked) "TLS" else "Plain"})",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun reconnectTunnel() {
        tunnel?.stop()
        jobMeta.clear()
        tunnel = TunnelClient(
            host = serverHost,
            port = serverPort,
            useTls = useTls,
            onJobAck = { jobId, ackPayload ->
                runCatching {
                    val ack = CborDecoder.decodeMap(ackPayload)
                    val merged = HashMap<String, Any?>()
                    jobMeta[jobId]?.let { merged.putAll(it) }
                    merged.putAll(ack)
                    jobMeta[jobId] = merged
                }
            },
            onJobComplete = { jobId, frameType, flags, payload ->
                runOnUiThread {
                    handleJobComplete(jobId, frameType, flags, payload)
                }
            },
            onStatusChange = { status ->
                runOnUiThread { statusView.text = status }
            },
            onError = { jobId, errPayload ->
                val msg = runCatching {
                    val map = CborDecoder.decodeMap(errPayload)
                    val code = map["code"]?.toString() ?: ""
                    val text = map["message"]?.toString() ?: ""
                    if (text.isNotEmpty()) "[$code] $text" else "Server error on job #$jobId"
                }.getOrDefault("Server error on job #$jobId")
                runOnUiThread { statusView.text = "오류: $msg" }
            }
        ).also { it.start() }
    }

    private fun handleJobComplete(jobId: Int, frameType: Byte, flags: Byte, payload: ByteArray) {
        val meta = jobMeta.remove(jobId) ?: emptyMap()
        val contentType = meta["content_type"]?.toString().orEmpty()

        try {
            // 1. On-demand image payload (AVIF / WebP)
            if (contentType.startsWith("image/")) {
                val imgId = (meta["img_id"] as? Number)?.toInt()
                if (imgId != null) {
                    val b64 = Base64.encodeToString(payload, Base64.NO_WRAP)
                    val dataUrl = "data:$contentType;base64,$b64"
                    webView.evaluateJavascript("wdSetImg($imgId, '$dataUrl');", null)
                    statusView.text = "이미지 #$imgId 로드 완료 (${payload.size}B)"
                }
                return
            }

            // 2. Decompress payload (Stateless Dict-Zstd or Stateful Stream-Zstd)
            val raw = when {
                (flags.toInt() and FrameConstants.FLAG_STATELESS_DICT_ZSTD) != 0 ->
                    decoder.decompressStateless(payload)
                (flags.toInt() and FrameConstants.FLAG_STATEFUL_STREAM_ZSTD) != 0 ->
                    decoder.decompressStateful(payload)
                else -> payload
            }

            // 3. Decode CBOR DocumentIR or DocumentDiff
            val map = CborDecoder.decodeMap(raw)
            val doc = if (frameType == FrameConstants.DIFF_DATA && currentDoc != null) {
                DocumentIr.applyDiff(currentDoc!!, map)
            } else {
                DocumentIr.fromMap(map)
            }

            currentDoc = doc
            currentPageId = doc.pageId
            if (doc.baseUrl.isNotBlank()) {
                urlInput.setText(doc.baseUrl)
            }
            renderCurrentDoc(doc)
            statusView.text = "${doc.title.ifBlank { "Page #$jobId" }} (${payload.size}B → ${raw.size}B, ${doc.blocks.size}블록)"
        } catch (e: Exception) {
            statusView.text = "렌더링 오류: ${e.message}"
        }
    }

    private fun renderCurrentDoc(doc: DocumentIr) {
        val html = LocalHtmlRenderer.renderDocument(doc, darkMode = darkMode)
        val baseUrl = doc.baseUrl.ifBlank { "https://local.wd/" }
        webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
    }

    private fun navigateTo(url: String) {
        if (url.isEmpty()) return
        statusView.text = "요청 중: $url"
        val cborPayload = Cbor.encodeToByteArray(mapOf("url" to url, "profile_id" to profileId))
        tunnel?.sendFrame(Frame(type = FrameConstants.REQ_URL, priority = 1, payload = cborPayload))
    }

    inner class WebBridge {
        @JavascriptInterface
        fun onNavigate(url: String) = runOnUiThread {
            urlInput.setText(url)
            navigateTo(url)
        }

        @JavascriptInterface
        fun onAction(actId: Int, value: String) {
            runOnUiThread { statusView.text = "액션 전송 중 (#$actId)..." }
            val payload = Cbor.encodeToByteArray(
                mapOf("page_id" to currentPageId.toString(), "act_id" to actId.toString(), "payload" to value)
            )
            tunnel?.sendFrame(Frame(type = FrameConstants.REQ_ACT, priority = 0, payload = payload))
        }

        @JavascriptInterface
        fun onRequestImage(imgId: Int) {
            val payload = Cbor.encodeToByteArray(
                mapOf("page_id" to currentPageId.toString(), "img_id" to imgId.toString())
            )
            tunnel?.sendFrame(Frame(type = FrameConstants.REQ_IMG, priority = 2, payload = payload))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        tunnel?.stop()
    }
}
