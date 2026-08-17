package com.codexremote.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.codexremote.app.databinding.ActivityConnectBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ConnectActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConnectBinding

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val content = result.data?.getStringExtra("qr_content")
            if (!content.isNullOrBlank()) {
                applyQrContent(content)
                Toast.makeText(this, R.string.scan_fill_tip, Toast.LENGTH_SHORT).show()
            }
        } else {
            val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (!hasCam) {
                Toast.makeText(this, "未授予相机权限，请在系统设置中允许“相机”后再扫码", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectBinding.inflate(layoutInflater)
        setContentView(binding.root)

        lifecycleScope.launch {
            val cfg = SettingsStore.load(this@ConnectActivity)
            if (binding.etUrl.text.isNullOrBlank()) binding.etUrl.setText(cfg.url)
            if (binding.etToken.text.isNullOrBlank()) binding.etToken.setText(cfg.token)
        }

        binding.btnConnect.setOnClickListener { doConnect() }
        binding.btnScan.setOnClickListener { startScan() }
        binding.btnPaste.setOnClickListener { showPasteDialog() }

        // 外部扫码/链接跳转：codexremote://<电脑IP>:<端口>?token=xxx
        handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme.equals("codexremote", ignoreCase = true)) {
            applyQrContent(data.toString())
            Toast.makeText(this, R.string.deep_link_filled, Toast.LENGTH_SHORT).show()
        } else if (data.scheme.equals("ws", ignoreCase = true) || data.scheme.equals("wss", ignoreCase = true)) {
            binding.etUrl.setText(data.toString())
        }
    }

    private fun showPasteDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.paste_hint)
            isSingleLine = false
            minLines = 3
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.paste_title)
            .setView(input)
            .setPositiveButton("填入") { _, _ ->
                val text = input.text?.toString().orEmpty().trim()
                if (text.isNotBlank()) {
                    applyQrContent(text)
                    Toast.makeText(this, R.string.scan_fill_tip, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startScan() {
        scanLauncher.launch(Intent(this, ScannerActivity::class.java))
    }

    private fun applyQrContent(content: String) {
        val c = content.trim()
        when {
            c.startsWith("codexremote://") -> {
                val body = c.removePrefix("codexremote://")
                val qIdx = body.indexOf('?')
                val hostPort = if (qIdx >= 0) body.substring(0, qIdx) else body
                val query = if (qIdx >= 0) body.substring(qIdx + 1) else ""
                binding.etUrl.setText(normalizeUrl("ws://$hostPort"))
                val token = query.split("&").mapNotNull { kv ->
                    val parts = kv.split("=", limit = 2)
                    if (parts.size == 2 && parts[0] == "token") parts[1] else null
                }.firstOrNull()
                if (token != null) binding.etToken.setText(token)
            }
            c.startsWith("ws://") || c.startsWith("wss://") -> binding.etUrl.setText(c)
            c.contains(":") -> binding.etUrl.setText(normalizeUrl(c))
        }
    }

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim()
        val lower = t.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("ws://") || lower.startsWith("wss://") -> t
            else -> "ws://$t"
        }
    }

    private fun doConnect() {
        val rawUrl = binding.etUrl.text?.toString()?.trim().orEmpty()
        val url = normalizeUrl(rawUrl)
        val token = binding.etToken.text?.toString()?.trim().orEmpty()
        if (url.isBlank() || token.isBlank()) {
            binding.tvStatus.text = "请填写服务器地址和令牌"
            return
        }
        binding.etUrl.setText(url)
        binding.tvStatus.text = "连接中…"
        binding.btnConnect.isEnabled = false
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val client = CodexClient(url, token)
                val connected = AtomicBoolean(false)
                client.addListener(object : CodexClient.Listener {
                    override fun onConnectionChanged(c: Boolean) { connected.set(c) }
                    override fun onNotification(method: String, params: JsonObject?) {}
                    override fun onServerRequest(id: String, method: String, params: JsonObject) {}
                    override fun onLog(message: String) {}
                })
                client.connect()
                val success = withTimeoutOrNull(10_000) {
                    while (!connected.get()) { delay(100) }
                    true
                } ?: false
                if (success) {
                    AppSession.client = client
                } else {
                    client.disconnect()
                }
                success
            }
            binding.btnConnect.isEnabled = true
            if (ok) {
                SettingsStore.save(this@ConnectActivity, url, token)
                binding.tvStatus.text = getString(R.string.conn_ok)
                startActivity(Intent(this@ConnectActivity, MainActivity::class.java))
                finish()
            } else {
                binding.tvStatus.text = getString(R.string.conn_fail)
                Toast.makeText(this@ConnectActivity, getString(R.string.conn_fail), Toast.LENGTH_LONG).show()
            }
        }
    }
}