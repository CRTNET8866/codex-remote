package com.codexremote.app

import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.codexremote.app.databinding.ActivityNewThreadBinding
import kotlinx.coroutines.launch

class NewThreadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNewThreadBinding
    private var approvalMode = ApprovalModes.ASK
    private var plugins = listOf<PluginInfo>()
    private val pluginToggles = mutableMapOf<String, Boolean>()

    private val fileBrowser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val path = result.data?.getStringExtra("path")
            if (!path.isNullOrBlank()) binding.etCwd.setText(path)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNewThreadBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.radioApproval.setOnCheckedChangeListener { _, id ->
            approvalMode = when (id) {
                R.id.radioAuto -> ApprovalModes.AUTO
                R.id.radioFull -> ApprovalModes.FULL
                else -> ApprovalModes.ASK
            }
        }

        lifecycleScope.launch {
            val cfg = SettingsStore.load(this@NewThreadActivity)
            when (cfg.approvalMode) {
                ApprovalModes.AUTO -> binding.radioAuto.isChecked = true
                ApprovalModes.FULL -> binding.radioFull.isChecked = true
                else -> binding.radioAsk.isChecked = true
            }
        }

        binding.btnBrowseWorkdir.setOnClickListener {
            fileBrowser.launch(
                Intent(this, FileBrowserActivity::class.java)
                    .putExtra("mode", "dir")
                    .putExtra("path", binding.etCwd.text?.toString()?.ifBlank { "C:\\" } ?: "C:\\")
            )
        }

        binding.btnCreate.setOnClickListener { create() }
        loadPlugins()
    }

    private fun loadPlugins() {
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            try {
                plugins = CodexApi(client).pluginList()
                binding.pluginContainer.removeAllViews()
                if (plugins.isEmpty()) {
                    binding.pluginContainer.addView(TextView(this@NewThreadActivity).apply {
                        text = getString(R.string.plugins_none)
                        setTextColor(0xFF6B7280.toInt())
                    })
                    return@launch
                }
                for (p in plugins) {
                    val cb = CheckBox(this@NewThreadActivity).apply {
                        text = p.name
                        isChecked = p.enabled
                        setTextColor(0xFF1F2328.toInt())
                    }
                    pluginToggles[p.id] = p.enabled
                    cb.setOnCheckedChangeListener { _, checked -> pluginToggles[p.id] = checked }
                    binding.pluginContainer.addView(cb)
                }
            } catch (e: Exception) { /* 插件列表失败不阻塞创建 */ }
        }
    }

    private fun create() {
        val prompt = binding.etPrompt.text?.toString()?.trim().orEmpty()
        if (prompt.isBlank()) {
            Toast.makeText(this, "请输入任务内容", Toast.LENGTH_SHORT).show()
            return
        }
        val cwd = binding.etCwd.text?.toString()?.trim().orEmpty()
        val goal = binding.etGoal.text?.toString()?.trim().orEmpty()
        val planMode = binding.switchPlan.isChecked
        binding.btnCreate.isEnabled = false
        lifecycleScope.launch {
            try {
                val client = AppSession.client ?: throw IllegalStateException("未连接")
                val api = CodexApi(client)
                // 应用插件开关（全局 config.toml）
                for ((id, checked) in pluginToggles) {
                    val original = plugins.find { it.id == id }?.enabled ?: false
                    if (checked != original) {
                        try { api.setPluginEnabled(id, checked) } catch (e: Exception) { }
                    }
                }
                val threadId = api.startThread(cwd, approvalMode)
                if (goal.isNotBlank()) {
                    try { api.setGoal(threadId, goal) } catch (e: Exception) { }
                }
                api.startTurn(threadId, prompt, approvalMode, planMode)
                startActivity(Intent(this@NewThreadActivity, ThreadDetailActivity::class.java)
                    .putExtra("threadId", threadId))
                finish()
            } catch (e: Exception) {
                binding.btnCreate.isEnabled = true
                Toast.makeText(this@NewThreadActivity, e.message ?: "创建失败", Toast.LENGTH_LONG).show()
            }
        }
    }
}