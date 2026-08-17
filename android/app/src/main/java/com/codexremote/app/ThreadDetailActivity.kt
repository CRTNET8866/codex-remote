package com.codexremote.app

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.codexremote.app.databinding.ActivityThreadDetailBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ThreadDetailActivity : AppCompatActivity(), CodexClient.Listener {

    private lateinit var binding: ActivityThreadDetailBinding
    private val adapter = MessageAdapter()
    private var threadId: String = ""
    private var threadCwd: String = "C:\\"
    private var activeTurnId: String? = null
    private var reloadJob: Job? = null
    private var atBottom = true
    private var lastSources = emptyList<String>()
    private var lastOutputs = emptyList<String>()
    private var approvalMode = ApprovalModes.ASK

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadAndSend(uri, guessFileName(uri, "image.jpg"), asImage = true)
    }
    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadAndSend(uri, guessFileName(uri, "file.bin"), asImage = false)
    }
    private val browsePc = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val path = result.data?.getStringExtra("path")
            if (!path.isNullOrBlank()) showPcPathOptions(path)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityThreadDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        threadId = intent.getStringExtra("threadId") ?: run { finish(); return }

        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter
        binding.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as LinearLayoutManager
                atBottom = lm.findLastCompletelyVisibleItemPosition() >= adapter.itemCount - 2
            }
        })
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnSend.setOnClickListener { sendMessage() }
        binding.btnStop.setOnClickListener { stopTurn() }
        binding.btnAttach.setOnClickListener { showAttachMenu() }
        binding.btnSources.setOnClickListener { showFileList(getString(R.string.sources), lastSources, R.string.sources_empty) }
        binding.btnApprovalMode.setOnClickListener { showApprovalModeDialog() }
        binding.btnBrowsePc.setOnClickListener {
            browsePc.launch(Intent(this, FileBrowserActivity::class.java)
                .putExtra("mode", "file").putExtra("path", threadCwd))
        }
        binding.btnOutputs.setOnClickListener { showFileList(getString(R.string.outputs), lastOutputs, R.string.outputs_empty) }
        binding.toolbar.menu.clear()
        binding.toolbar.menu.add(0, 1, 0, "审批模式").setOnMenuItemClickListener {
            showApprovalModeDialog()
            true
        }
        binding.toolbar.menu.add(0, 2, 0, "浏览电脑文件").setOnMenuItemClickListener {
            browsePc.launch(Intent(this, FileBrowserActivity::class.java)
                .putExtra("mode", "file").putExtra("path", threadCwd))
            true
        }

        lifecycleScope.launch {
            approvalMode = SettingsStore.load(this@ThreadDetailActivity).approvalMode
        }
    }

    override fun onStart() {
        super.onStart()
        AppSession.client?.addListener(this)
        reload()
    }

    override fun onStop() {
        super.onStop()
        AppSession.client?.removeListener(this)
    }

    override fun onConnectionChanged(connected: Boolean) {
        if (connected) runOnUiThread { reload() }
    }

    override fun onNotification(method: String, params: JsonObject?) {
        runOnUiThread {
            when (method) {
                "turn/started" -> {
                    params?.get("turn")?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull?.let {
                        activeTurnId = it
                    }
                    scheduleReload()
                }
                "turn/completed", "turn/interrupted", "item/started", "item/completed",
                "item/agentMessage/delta", "item/reasoning/textDelta", "item/plan/delta",
                "item/commandExecution/outputDelta", "item/fileChange/patchUpdated",
                "thread/status/changed", "thread/tokenUsage/updated" -> scheduleReload()
            }
        }
    }

    override fun onServerRequest(id: String, method: String, params: JsonObject) {
        runOnUiThread { showApprovalDialog(id, method, params) }
    }

    override fun onLog(message: String) {
        runOnUiThread { binding.tvThreadStatus.text = message.take(120) }
    }

    private fun scheduleReload() {
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            delay(300)
            reload()
        }
    }

    private fun reload() {
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            try {
                val detail = CodexApi(client).readThreadDetail(threadId)
                val wasAtBottom = atBottom
                adapter.submit(detail.items)
                binding.toolbar.title = detail.info.name.ifBlank { threadId.take(8) }
                binding.tvThreadStatus.text = statusText(detail.info)
                threadCwd = detail.info.cwd.ifBlank { "C:\\" }
                activeTurnId = detail.activeTurnId
                lastSources = detail.sources
                lastOutputs = detail.outputs
                binding.btnStop.isVisible = activeTurnId != null
                binding.btnSend.isEnabled = true
                if (wasAtBottom && adapter.itemCount > 0) {
                    binding.recycler.scrollToPosition(adapter.itemCount - 1)
                }
            } catch (e: Exception) {
                binding.tvThreadStatus.text = e.message?.take(120) ?: "读取失败"
            }
        }
    }

    private fun statusText(info: ThreadInfo): String {
        val base = when (info.status) {
            "active" -> "进行中"
            "idle" -> "空闲"
            "systemError" -> "出错"
            else -> "已完成"
        }
        val flags = info.activeFlags.map {
            when (it) {
                "waitingOnApproval" -> "等待批准"
                "waitingOnUserInput" -> "等待输入"
                else -> it
            }
        }
        return if (flags.isEmpty()) base else "$base · ${flags.joinToString(", ")}"
    }

    private fun sendMessage() {
        val text = binding.etInput.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        binding.etInput.text?.clear()
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            binding.btnSend.isEnabled = false
            try {
                val api = CodexApi(client)
                sendTurnInternal(api, text, approvalMode, emptyList())
                reload()
            } catch (e: Exception) {
                Toast.makeText(this@ThreadDetailActivity, e.message ?: "发送失败", Toast.LENGTH_SHORT).show()
            } finally {
                binding.btnSend.isEnabled = true
            }
        }
    }

    private suspend fun sendTurnInternal(api: CodexApi, text: String, mode: String, attachments: List<UserInput>) {
        val active = activeTurnId
        if (active != null) {
            try {
                api.steer(threadId, active, text, mode, attachments)
            } catch (e: Exception) {
                continueInThisThread(api, text, mode, attachments)
            }
        } else {
            continueInThisThread(api, text, mode, attachments)
        }
    }

    /** 在原文线程里继续；若被电脑端占用则提示复制为新对话 */
    private suspend fun continueInThisThread(api: CodexApi, text: String, mode: String, attachments: List<UserInput>) {
        try {
            api.resumeThread(threadId)
            api.startTurn(threadId, text, mode, false, attachments)
        } catch (e: Exception) {
            runOnUiThread { showForkDialog(text, mode, attachments, e.message) }
        }
    }

    private fun showForkDialog(text: String, mode: String, attachments: List<UserInput>, error: String?) {
        val reason = when {
            error?.contains("active writer") == true -> "该对话正被电脑端 Codex 打开/运行（有写锁）"
            error?.contains("thread not found") == true -> "该对话尚未加载到服务端"
            else -> "无法直接继续（$error）"
        }
        AlertDialog.Builder(this)
            .setTitle("继续对话")
            .setMessage("$reason。\n\n是否复制一份为新对话继续？会保留全部历史记录，新对话同样会同步到电脑端 Codex。")
            .setNegativeButton("取消") { d, _ -> d.dismiss() }
            .setPositiveButton("复制并继续") { d, _ -> d.dismiss(); continueViaFork(text, mode, attachments) }
            .show()
    }

    private fun continueViaFork(text: String, mode: String, attachments: List<UserInput>) {
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            binding.btnSend.isEnabled = false
            try {
                val api = CodexApi(client)
                val newId = api.forkThread(threadId)
                api.startTurn(newId, text, mode, false, attachments)
                Toast.makeText(this@ThreadDetailActivity, "已复制为新对话并继续", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this@ThreadDetailActivity, ThreadDetailActivity::class.java)
                    .putExtra("threadId", newId))
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@ThreadDetailActivity, "复制失败: ${e.message}", Toast.LENGTH_LONG).show()
                binding.btnSend.isEnabled = true
            }
        }
    }

    private fun stopTurn() {
        val tid = activeTurnId ?: return
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            try {
                CodexApi(client).interrupt(threadId, tid)
                reload()
            } catch (e: Exception) {
                Toast.makeText(this@ThreadDetailActivity, e.message ?: "停止失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------- 附件 / 上传 ----------
    private fun showAttachMenu() {
        AlertDialog.Builder(this)
            .setTitle(R.string.attach)
            .setItems(arrayOf("从手机上传图片", "从手机上传文件", "从电脑选文件", "浏览电脑目录")) { _, which ->
                when (which) {
                    0 -> pickImage.launch("image/*")
                    1 -> pickFile.launch("*/*")
                    2 -> browsePc.launch(Intent(this, FileBrowserActivity::class.java)
                        .putExtra("mode", "file").putExtra("path", threadCwd))
                    3 -> browsePc.launch(Intent(this, FileBrowserActivity::class.java)
                        .putExtra("mode", "dir").putExtra("path", threadCwd))
                }
            }
            .show()
    }

    private fun showPcPathOptions(path: String) {
        AlertDialog.Builder(this)
            .setTitle(path)
            .setItems(arrayOf("插入路径到输入框", "作为图片发送", "作为文件路径发送")) { _, which ->
                when (which) {
                    0 -> binding.etInput.append(path)
                    1 -> sendWithAttachments("", listOf(UserInput("localImage", path = path)))
                    2 -> sendWithAttachments("请查看文件：$path", emptyList())
                }
            }
            .show()
    }

    private fun sendWithAttachments(text: String, attachments: List<UserInput>) {
        val client = AppSession.client ?: return
        lifecycleScope.launch {
            binding.btnSend.isEnabled = false
            try {
                sendTurnInternal(CodexApi(client), text, approvalMode, attachments)
                reload()
            } catch (e: Exception) {
                Toast.makeText(this@ThreadDetailActivity, e.message ?: "发送失败", Toast.LENGTH_SHORT).show()
            } finally {
                binding.btnSend.isEnabled = true
            }
        }
    }

    private fun uploadAndSend(uri: Uri, fileName: String, asImage: Boolean) {
        val client = AppSession.client ?: return
        Toast.makeText(this, R.string.uploading, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            binding.btnSend.isEnabled = false
            try {
                val bytes = contentResolver.openInputStream(uri)?.readBytes()
                    ?: throw IllegalStateException("读取文件失败")
                if (bytes.size > 15 * 1024 * 1024) throw IllegalStateException("文件过大（>15MB）")
                val api = CodexApi(client)
                val uploadDir = api.uploadDir()
                api.fsCreateDirectory(uploadDir)
                val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val remotePath = "$uploadDir\\$safeName"
                api.fsWriteFile(remotePath, Base64.encodeToString(bytes, Base64.NO_WRAP))
                val text = binding.etInput.text?.toString()?.trim().orEmpty()
                binding.etInput.text?.clear()
                if (asImage) {
                    sendTurnInternal(api, text, approvalMode, listOf(UserInput("localImage", path = remotePath)))
                } else {
                    val msg = if (text.isBlank()) "我已上传文件到 $remotePath，请查看。" else "$text\n\n（已上传文件到 $remotePath）"
                    sendTurnInternal(api, msg, approvalMode, emptyList())
                }
                Toast.makeText(this@ThreadDetailActivity, R.string.upload_ok, Toast.LENGTH_SHORT).show()
                reload()
            } catch (e: Exception) {
                Toast.makeText(this@ThreadDetailActivity, getString(R.string.upload_fail, e.message ?: ""), Toast.LENGTH_LONG).show()
            } finally {
                binding.btnSend.isEnabled = true
            }
        }
    }

    private fun guessFileName(uri: Uri, fallback: String): String {
        var name = fallback
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) c.getString(idx)?.let { name = it }
            }
        }
        return name
    }

    // ---------- 来源 / 产出 ----------
    private fun showFileList(title: String, files: List<String>, emptyRes: Int) {
        val body = if (files.isEmpty()) getString(emptyRes) else files.joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton("关闭", null)
            .show()
    }

    // ---------- 审批模式 ----------
    private fun showApprovalModeDialog() {
        val options = arrayOf(
            getString(R.string.approval_ask),
            getString(R.string.approval_auto),
            getString(R.string.approval_full)
        )
        val selected = when (approvalMode) {
            ApprovalModes.AUTO -> 1
            ApprovalModes.FULL -> 2
            else -> 0
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.approval_mode_title)
            .setSingleChoiceItems(options, selected) { _, which ->
                approvalMode = when (which) {
                    1 -> ApprovalModes.AUTO
                    2 -> ApprovalModes.FULL
                    else -> ApprovalModes.ASK
                }
                lifecycleScope.launch { SettingsStore.saveApprovalMode(this@ThreadDetailActivity, approvalMode) }
            }
            .setPositiveButton("确定", null)
            .show()
    }

    private fun showApprovalDialog(id: String, method: String, params: JsonObject) {
        val body = when (method) {
            "item/commandExecution/requestApproval" -> {
                val cmd = params["command"]?.jsonPrimitive?.contentOrNull ?: ""
                val reason = params["reason"]?.jsonPrimitive?.contentOrNull
                "Codex 请求执行命令：\n\n$cmd" + (if (!reason.isNullOrBlank()) "\n\n原因：$reason" else "")
            }
            "item/permissions/requestApproval" -> {
                val reason = params["reason"]?.jsonPrimitive?.contentOrNull
                "Codex 请求额外权限。" + (if (!reason.isNullOrBlank()) "\n原因：$reason" else "")
            }
            "item/fileChange/requestApproval" -> "Codex 请求修改文件。"
            else -> "Codex 请求确认（$method）。"
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.approval_title))
            .setMessage(body)
            .setNegativeButton(getString(R.string.deny)) { _, _ -> respondApproval(id, method, false, params) }
            .setPositiveButton(getString(R.string.allow)) { _, _ -> respondApproval(id, method, true, params) }
            .setOnCancelListener { respondApproval(id, method, false, params) }
            .show()
    }

    private fun respondApproval(id: String, method: String, allow: Boolean, params: JsonObject) {
        val result = when (method) {
            "item/commandExecution/requestApproval" ->
                buildJsonObject { put("decision", if (allow) "accept" else "decline") }
            "item/fileChange/requestApproval" ->
                buildJsonObject { put("decision", if (allow) "accept" else "decline") }
            "item/permissions/requestApproval" -> buildJsonObject {
                put("permissions", params["permissions"] ?: buildJsonObject {})
                put("scope", "turn")
            }
            else -> buildJsonObject { put("ok", allow) }
        }
        AppSession.client?.respond(id, result)
    }
}