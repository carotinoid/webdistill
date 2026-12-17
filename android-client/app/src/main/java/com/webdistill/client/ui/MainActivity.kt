package com.webdistill.client.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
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
import com.webdistill.client.codec.IrDecoder
import com.webdistill.client.net.TunnelClient
import com.webdistill.client.protocol.Frame
import com.webdistill.client.protocol.FrameConstants
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.encodeToByteArray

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
    private var darkMode: Boolean = false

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
        tunnel = TunnelClient(
            host = serverHost,
            port = serverPort,
            useTls = useTls,
            onJobComplete = { jobId, _, flags, payload ->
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
        ).also { it.start() }
    }

    private fun navigateTo(url: String) {
        if (url.isEmpty()) return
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
