package com.codexremote.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.codexremote.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class MainActivity : AppCompatActivity(), CodexClient.Listener {

    private lateinit var binding: ActivityMainBinding
    private val adapter = ThreadListAdapter { openThread(it.id) }
    private var refreshJob: Job? = null
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
        binding.swipeRefresh.setOnRefreshListener { refreshThreads() }
        binding.fabNew.setOnClickListener { startActivity(Intent(this, NewThreadActivity::class.java)) }
        binding.tvEmpty.isVisible = false

        requestNotificationPermission()
        createNotificationChannel()
        connect()
    }

    override fun onStart() {
        super.onStart()
        AppSession.client?.addListener(this)
    }

    override fun onStop() {
        super.onStop()
        AppSession.client?.removeListener(this)
    }

    private fun connect() {
        lifecycleScope.launch {
            val cfg = SettingsStore.load(this@MainActivity)
            if (cfg.url.isBlank() || cfg.token.isBlank()) {
                startActivity(Intent(this@MainActivity, ConnectActivity::class.java))
                finish()
                return@launch
            }
            val client = AppSession.client ?: CodexClient(cfg.url, cfg.token).also {
                AppSession.client = it
                it.connect()
            }
            client.addListener(this@MainActivity)
            binding.tvConnStatus.text = if (client.connected) getString(R.string.conn_ok) else getString(R.string.disconnected)
            binding.tvConnStatus.text = getString(R.string.disconnected)
            refreshThreads()
        }
    }

    override fun onConnectionChanged(connected: Boolean) {
        runOnUiThread {
            binding.tvConnStatus.text = if (connected) getString(R.string.conn_ok) else getString(R.string.reconnecting)
            if (connected && !loaded) refreshThreads()
        }
    }

    override fun onNotification(method: String, params: JsonObject?) {
        when (method) {
            "thread/started", "thread/status/changed", "thread/name/updated",
            "thread/closed", "thread/deleted", "thread/tokenUsage/updated" -> scheduleRefresh()
            "turn/completed" -> {
                val threadId = params?.get("threadId")?.jsonPrimitive?.contentOrNull
                if (threadId != null) notifyThreadEvent("Codex 任务完成", "任务 ${threadId.take(8)} 已完成")
            }
            "thread/started" -> {
                val threadId = params?.get("thread")?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                if (threadId != null) notifyThreadEvent("Codex 新任务", "新任务已开始 ${threadId.take(8)}")
            }
        }
    }

    override fun onServerRequest(id: String, method: String, params: JsonObject) {
        runOnUiThread {
            notifyThreadEvent("Codex 需要确认", "有一个操作等待你在手机上确认（$method）")
        }
    }

    override fun onLog(message: String) {
        runOnUiThread { binding.tvConnStatus.text = message.take(120) }
    }

    private fun scheduleRefresh() {
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            delay(500)
            refreshThreads()
        }
    }

    private fun refreshThreads() {
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            try {
                val list = CodexApi(client).listThreads()
                binding.tvConnStatus.text = getString(R.string.conn_ok)
                adapter.submit(list)
                binding.tvEmpty.isVisible = list.isEmpty()
                loaded = true
            } catch (e: Exception) {
                // 未连接等错误忽略，等待重连
            } finally {
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun openThread(threadId: String) {
        startActivity(Intent(this, ThreadDetailActivity::class.java).putExtra("threadId", threadId))
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            val launcher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("codex", "Codex 任务", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun notifyThreadEvent(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(this, "codex")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        nm.notify(title.hashCode() + text.hashCode(), notif)
    }
}
