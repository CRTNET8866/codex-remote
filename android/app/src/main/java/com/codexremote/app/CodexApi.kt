package com.codexremote.app

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class ThreadInfo(
    val id: String,
    val name: String,
    val preview: String,
    val status: String,
    val activeFlags: List<String>,
    val updatedAtMs: Long,
    val cwd: String,
    val source: String
)

data class MessageItem(
    val id: String,
    val type: String,
    val role: String,
    val text: String,
    val meta: String,
    val output: String?
)

data class ThreadDetail(
    val info: ThreadInfo,
    val items: List<MessageItem>,
    val activeTurnId: String?,
    val sources: List<String>,
    val outputs: List<String>
)

data class FsEntry(
    val fileName: String,
    val isDirectory: Boolean,
    val isFile: Boolean
)

data class PluginInfo(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val installed: Boolean
)

/** 审批模式 */
object ApprovalModes {
    const val ASK = "on-request"      // 请求批准
    const val AUTO = "auto"           // 帮我批准（细粒度全自动）
    const val FULL = "never"          // 完全访问（不询问 + 完整沙箱权限）
}

/** 对 Codex app-server 协议的薄封装 */
class CodexApi(private val client: CodexClient) {

    suspend fun listThreads(): List<ThreadInfo> {
        val res = client.rpc("thread/list", buildJsonObject {
            put("limit", 100)
            put("sortKey", "updated_at")
            put("sortDirection", "desc")
            put("useStateDbOnly", true)
        })
        val arr = res.jsonObject["data"]?.jsonArray ?: JsonArray(emptyList())
        return arr.mapNotNull { it.jsonObject.toThreadInfo() }
    }

    suspend fun readThreadDetail(threadId: String): ThreadDetail {
        val res = client.rpc("thread/read", buildJsonObject {
            put("threadId", threadId)
            put("includeTurns", true)
        })
        val thread = res.jsonObject["thread"]?.jsonObject
        val items = mutableListOf<MessageItem>()
        val sources = linkedSetOf<String>()
        val outputs = linkedSetOf<String>()
        var activeTurnId: String? = null
        thread?.get("turns")?.jsonArray?.forEach { turn ->
            val turnObj = turn.jsonObject
            if (turnObj["status"]?.jsonPrimitive?.contentOrNull == "inProgress") {
                activeTurnId = turnObj["id"]?.jsonPrimitive?.contentOrNull
            }
            turnObj["items"]?.jsonArray?.forEach { item ->
                val itemObj = item.jsonObject
                val type = itemObj["type"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                if (type == "userMessage") {
                    itemObj["content"]?.jsonArray?.forEach { c ->
                        val o = c.jsonObject
                        val t = o["type"]?.jsonPrimitive?.contentOrNull
                        if (t == "localImage" || t == "localAudio") {
                            o["path"]?.jsonPrimitive?.contentOrNull?.let { sources.add(it) }
                        }
                    }
                }
                if (type == "fileChange") {
                    itemObj["changes"]?.jsonArray?.forEach { ch ->
                        val o = ch.jsonObject
                        val p = o["path"]?.jsonPrimitive?.contentOrNull ?: o["file"]?.jsonPrimitive?.contentOrNull ?: ""
                        if (p.isNotBlank()) outputs.add(p)
                    }
                }
                items.add(itemObj.toMessageItem())
            }
        }
        val info = thread?.toThreadInfo()
            ?: ThreadInfo(threadId, "", "", "unknown", emptyList(), 0L, "", "")
        return ThreadDetail(info, items, activeTurnId, sources.toList(), outputs.toList())
    }

    suspend fun startThread(cwd: String, approvalMode: String): String {
        val res = client.rpc("thread/start", buildJsonObject {
            put("cwd", cwd)
            put("threadSource", "user")
            put("approvalPolicy", approvalPolicyJson(approvalMode))
            if (approvalMode == ApprovalModes.FULL) {
                put("sandbox", "danger-full-access")
            }
        })
        return res.jsonObject["thread"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
            ?: res.jsonObject["id"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("创建任务失败")
    }

    /** 上传目录：由服务端 codexHome 推导，跨机器通用 */
    fun uploadDir(): String {
        val home = client.codexHome ?: "C:\\codex-remote"
        return home.trimEnd('\\') + "\\remote\\uploads"
    }

    suspend fun setGoal(threadId: String, objective: String) {
        client.rpc("thread/goal/set", buildJsonObject {
            put("threadId", threadId)
            put("objective", objective)
            put("status", "active")
        })
    }

    suspend fun startTurn(
        threadId: String,
        text: String,
        approvalMode: String = ApprovalModes.ASK,
        planMode: Boolean = false,
        attachments: List<UserInput> = emptyList()
    ): String {
        val inputs = buildJsonArray {
            if (text.isNotBlank()) add(textInput(text))
            attachments.forEach { add(it.toJson()) }
        }
        val res = client.rpc("turn/start", buildJsonObject {
            put("threadId", threadId)
            put("input", inputs)
            put("approvalPolicy", approvalPolicyJson(approvalMode))
            if (planMode) {
                put("collaborationMode", buildJsonObject {
                    put("mode", "plan")
                    put("settings", buildJsonObject {
                        put("model", "deepseek-v4-flash")
                        put("reasoning_effort", "high")
                        put("developer_instructions", JsonPrimitive(""))
                    })
                })
            }
        })
        return res.jsonObject["turn"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
            ?: res.jsonObject["id"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("发送失败")
    }

    suspend fun resumeThread(threadId: String) {
        client.rpc("thread/resume", buildJsonObject { put("threadId", threadId) })
    }

    suspend fun steer(
        threadId: String,
        turnId: String,
        text: String,
        approvalMode: String = ApprovalModes.ASK,
        attachments: List<UserInput> = emptyList()
    ) {
        val inputs = buildJsonArray {
            if (text.isNotBlank()) add(textInput(text))
            attachments.forEach { add(it.toJson()) }
        }
        client.rpc("turn/steer", buildJsonObject {
            put("threadId", threadId)
            put("expectedTurnId", turnId)
            put("input", inputs)
            put("approvalPolicy", approvalPolicyJson(approvalMode))
        })
    }

    suspend fun interrupt(threadId: String, turnId: String) {
        client.rpc("turn/interrupt", buildJsonObject {
            put("threadId", threadId)
            put("turnId", turnId)
        })
    }

    suspend fun deleteThread(threadId: String) {
        client.rpc("thread/delete", buildJsonObject { put("threadId", threadId) })
    }

    suspend fun forkThread(threadId: String): String {
        val res = client.rpc("thread/fork", buildJsonObject {
            put("threadId", threadId)
            put("threadSource", "user")
        })
        return res.jsonObject["thread"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
            ?: res.jsonObject["id"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("复制对话失败")
    }

    // ---------- 电脑文件系统 ----------
    suspend fun fsReadDirectory(path: String): List<FsEntry> {
        val res = client.rpc("fs/readDirectory", buildJsonObject { put("path", path) })
        return res.jsonObject["entries"]?.jsonArray?.mapNotNull { e ->
            val o = e.jsonObject
            FsEntry(
                o["fileName"]?.jsonPrimitive?.contentOrNull ?: "",
                o["isDirectory"]?.jsonPrimitive?.booleanOrNull ?: false,
                o["isFile"]?.jsonPrimitive?.booleanOrNull ?: false
            )
        } ?: emptyList()
    }

    suspend fun fsWriteFile(path: String, dataBase64: String) {
        client.rpc("fs/writeFile", buildJsonObject {
            put("path", path)
            put("dataBase64", dataBase64)
        })
    }

    suspend fun fsCreateDirectory(path: String) {
        try {
            client.rpc("fs/createDirectory", buildJsonObject {
                put("path", path)
                put("recursive", true)
            })
        } catch (e: Exception) { /* 已存在则忽略 */ }
    }

    // ---------- 插件 ----------
    suspend fun pluginList(): List<PluginInfo> {
        val res = client.rpc("plugin/list", buildJsonObject {})
        val out = mutableListOf<PluginInfo>()
        res.jsonObject["marketplaces"]?.jsonArray?.forEach { mp ->
            mp.jsonObject["plugins"]?.jsonArray?.forEach { p ->
                val o = p.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                out.add(PluginInfo(
                    id = id,
                    name = o["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                    installed = o["installed"]?.jsonPrimitive?.booleanOrNull ?: false
                ))
            }
        }
        return out
    }

    suspend fun setPluginEnabled(id: String, enabled: Boolean) {
        client.rpc("config/value/write", buildJsonObject {
            put("keyPath", "plugins.\"$id\".enabled")
            put("value", JsonPrimitive(enabled))
            put("mergeStrategy", "upsert")
        })
    }

    // ---------- 工具 ----------
    private fun approvalPolicyJson(mode: String): JsonElement = when (mode) {
        ApprovalModes.AUTO -> buildJsonObject {
            put("granular", buildJsonObject {
                put("sandbox_approval", true)
                put("rules", true)
                put("skill_approval", true)
                put("request_permissions", true)
                put("mcp_elicitations", true)
            })
        }
        else -> JsonPrimitive(mode)
    }

    private fun textInput(text: String): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", text)
        put("text_elements", buildJsonArray {})
    }

    private fun JsonObject.toThreadInfo(): ThreadInfo? {
        val id = this["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val statusObj = this["status"]?.jsonObject
        val statusType = statusObj?.get("type")?.jsonPrimitive?.contentOrNull ?: "unknown"
        val flags = statusObj?.get("activeFlags")?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        val name = this["name"]?.jsonPrimitive?.contentOrNull
        val preview = this["preview"]?.jsonPrimitive?.contentOrNull ?: ""
        val updated = this["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
        val cwd = this["cwd"]?.jsonPrimitive?.contentOrNull ?: ""
        val source = this["source"]?.jsonPrimitive?.contentOrNull ?: ""
        return ThreadInfo(id, name ?: preview.take(30), preview, statusType, flags, updated * 1000, cwd, source)
    }

    private fun JsonObject.toMessageItem(): MessageItem {
        val id = this["id"]?.jsonPrimitive?.contentOrNull ?: ""
        val type = this["type"]?.jsonPrimitive?.contentOrNull ?: "unknown"
        return when (type) {
            "userMessage" -> {
                val contents = this["content"]?.jsonArray ?: JsonArray(emptyList())
                val text = contents.mapNotNull { c ->
                    val o = c.jsonObject
                    when (o["type"]?.jsonPrimitive?.contentOrNull) {
                        "text" -> o["text"]?.jsonPrimitive?.contentOrNull
                        "localImage" -> "[图片] " + (o["path"]?.jsonPrimitive?.contentOrNull ?: "")
                        "image" -> "[图片] " + (o["url"]?.jsonPrimitive?.contentOrNull ?: "")
                        "localAudio" -> "[音频] " + (o["path"]?.jsonPrimitive?.contentOrNull ?: "")
                        "audio" -> "[音频]"
                        "skill" -> "[技能] " + (o["name"]?.jsonPrimitive?.contentOrNull ?: "")
                        else -> null
                    }
                }.joinToString("\n")
                MessageItem(id, type, "你", text, "", null)
            }
            "agentMessage" -> MessageItem(id, type, "Codex", this["text"]?.jsonPrimitive?.contentOrNull ?: "", "", null)
            "plan" -> MessageItem(id, type, "计划", this["text"]?.jsonPrimitive?.contentOrNull ?: "", "", null)
            "reasoning" -> {
                val summary = this["summary"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
                val content = this["content"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
                MessageItem(id, type, "思考", summary.joinToString("\n"), "", content.joinToString("\n").take(500))
            }
            "commandExecution" -> {
                val cmd = this["command"]?.jsonPrimitive?.contentOrNull ?: ""
                val status = this["status"]?.jsonPrimitive?.contentOrNull ?: ""
                val exit = this["exitCode"]?.jsonPrimitive?.intOrNull
                val out = this["aggregatedOutput"]?.jsonPrimitive?.contentOrNull
                val meta = "命令 $status" + (if (exit != null) " · 退出码 $exit" else "")
                MessageItem(id, type, "命令", cmd, meta, out)
            }
            "fileChange" -> {
                val changes = this["changes"]?.jsonArray ?: JsonArray(emptyList())
                val desc = changes.mapNotNull { c ->
                    val o = c.jsonObject
                    val p = o["path"]?.jsonPrimitive?.contentOrNull ?: o["file"]?.jsonPrimitive?.contentOrNull ?: ""
                    p.ifBlank { null }
                }
                MessageItem(id, type, "文件改动", desc.joinToString("\n"), "状态: ${this["status"]?.jsonPrimitive?.contentOrNull ?: ""}", null)
            }
            "mcpToolCall" -> {
                val server = this["server"]?.jsonPrimitive?.contentOrNull ?: ""
                val tool = this["tool"]?.jsonPrimitive?.contentOrNull ?: ""
                val status = this["status"]?.jsonPrimitive?.contentOrNull ?: ""
                val args = this["arguments"]?.toString() ?: ""
                val result = this["result"]?.toString() ?: ""
                MessageItem(id, type, "工具($server)", "$tool\n$args".trim(), "状态: $status", result.take(600))
            }
            "dynamicToolCall" -> {
                val tool = this["tool"]?.jsonPrimitive?.contentOrNull ?: ""
                val status = this["status"]?.jsonPrimitive?.contentOrNull ?: ""
                MessageItem(id, type, "工具", tool, "状态: $status", null)
            }
            "webSearch" -> {
                val q = this["query"]?.jsonPrimitive?.contentOrNull ?: ""
                MessageItem(id, type, "联网搜索", q, "", null)
            }
            "subAgentActivity" -> MessageItem(id, type, "子代理", this["kind"]?.jsonPrimitive?.contentOrNull ?: "", "", null)
            "contextCompaction" -> MessageItem(id, type, "系统", "上下文已压缩", "", null)
            "sleep" -> MessageItem(id, type, "系统", "…", "", null)
            else -> MessageItem(id, type, type, this.toString().take(300), "", null)
        }
    }
}

/** 用户输入（文本或本地图片） */
data class UserInput(
    val kind: String,          // "text" | "localImage"
    val text: String = "",
    val path: String = ""
) {
    fun toJson(): JsonObject = when (kind) {
        "localImage" -> buildJsonObject {
            put("type", "localImage")
            put("path", path)
            put("detail", "high")
        }
        else -> buildJsonObject {
            put("type", "text")
            put("text", text)
            put("text_elements", buildJsonArray {})
        }
    }
}