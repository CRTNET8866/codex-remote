package com.codexremote.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 直连 Codex app-server 的 WebSocket 客户端（JSON-RPC over WS）。
 * 认证：握手时携带 Authorization: Bearer <token>。
 */
class CodexClient(private val url: String, private val token: String) {

    interface Listener {
        fun onConnectionChanged(connected: Boolean)
        fun onNotification(method: String, params: JsonObject?)
        fun onServerRequest(id: String, method: String, params: JsonObject)
        fun onLog(message: String)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun addListener(l: Listener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    private fun notifyConnected(connected: Boolean) { listeners.forEach { it.onConnectionChanged(connected) } }
    private fun notifyNotification(method: String, params: JsonObject?) { listeners.forEach { it.onNotification(method, params) } }
    private fun notifyServerRequest(id: String, method: String, params: JsonObject) { listeners.forEach { it.onServerRequest(id, method, params) } }
    private fun notifyLog(message: String) { listeners.forEach { it.onLog(message) } }

    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private var webSocket: WebSocket? = null
    private var nextId = 0
    private var manuallyClosed = false
    @Volatile var connected = false
    @Volatile var codexHome: String? = null
        private set

    fun connect() {
        manuallyClosed = false
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .build()
        webSocket = httpClient.newWebSocket(request, wsListener)
    }

    fun disconnect() {
        manuallyClosed = true
        webSocket?.close(1000, "bye")
        webSocket = null
    }

    suspend fun rpc(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement {
        val id = (++nextId).toString()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val message = buildJsonObject {
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()
        val ws = webSocket ?: throw IllegalStateException("未连接")
        ws.send(message)
        return withTimeoutOrNull(60_000) { deferred.await() }
            ?: throw IllegalStateException("请求超时: $method")
    }

    fun respond(id: String, result: JsonObject) {
        val message = buildJsonObject {
            put("id", id)
            put("result", result)
        }.toString()
        webSocket?.send(message)
    }

    private val wsListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                try {
                    val res = rpc("initialize", buildJsonObject {
                        put("clientInfo", buildJsonObject {
                            put("name", "codex-remote-android")
                            put("title", "Codex Remote")
                            put("version", "1.0")
                        })
                        put("capabilities", buildJsonObject { put("experimentalApi", true); put("requestAttestation", false) })
                    })
                    codexHome = res.jsonObject["codexHome"]?.jsonPrimitive?.contentOrNull
                    webSocket.send(buildJsonObject { put("method", "initialized") }.toString())
                    connected = true
                    notifyConnected(true)
                } catch (e: Exception) {
                    notifyLog("初始化失败: ${e.message}")
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                val id = root["id"]?.jsonPrimitive?.contentOrNull
                if (id != null) {
                    val result = root["result"]
                    if (result != null) {
                        pending.remove(id)?.complete(result)
                    } else if (root.containsKey("error")) {
                        pending.remove(id)?.completeExceptionally(Exception(root["error"].toString()))
                    } else {
                        // 服务器发起的请求（如审批），需要客户端应答
                        val method = root["method"]?.jsonPrimitive?.contentOrNull ?: return
                        val params = root["params"]?.jsonObject
                        notifyServerRequest(id, method, params ?: JsonObject(emptyMap()))
                    }
                } else {
                    val method = root["method"]?.jsonPrimitive?.contentOrNull
                    if (method != null) notifyNotification(method, root["params"]?.jsonObject)
                }
            } catch (e: Exception) {
                notifyLog("消息解析失败: ${e.message}")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            connected = false
            notifyConnected(false)
            if (!manuallyClosed) {
                scope.launch {
                    delay(3000)
                    if (!manuallyClosed) connect()
                }
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            connected = false
            notifyConnected(false)
            if (!manuallyClosed) {
                scope.launch {
                    delay(3000)
                    if (!manuallyClosed) connect()
                }
            }
        }
    }
}
