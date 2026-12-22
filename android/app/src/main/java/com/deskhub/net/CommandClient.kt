package com.deskhub.net

import com.deskhub.core.HubConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 语音指令状态。 */
data class CommandState(
    val id: String = "",
    val status: String = "",   // queued | brief | running | done | failed
    val text: String = "",
    val result: String = "",
    val needsAttention: Boolean = false,
    val blocker: String = "",
    val autoAck: Boolean = false,
    val reachable: Boolean = false,
)

/**
 * 语音指令 HTTP 客户端：
 * - POST /command 提交自然语言指令，拿到 command id
 * - GET  /command/{id} 轮询执行状态与结果（brief 表示 WorkBuddy 的需求理解与建议）
 * - POST /command/{id}/confirm 对建议做确认/否决
 */
class CommandClient(private val config: HubConfig) {

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun sendCommand(text: String): CommandState = withContext(Dispatchers.IO) {
        if (!config.isConfigured()) return@withContext CommandState(reachable = false)
        val body = JSONObject().apply {
            put("device_id", config.deviceId)
            put("text", text)
        }.toString()
        val request = Request.Builder()
            .url(config.baseUrl() + "/command")
            .post(body.toRequestBody(jsonType))
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext CommandState(reachable = false)
                val json = JSONObject(resp.body?.string().orEmpty())
                CommandState(
                    id = json.optString("id", ""),
                    status = json.optString("status", "queued"),
                    text = text,
                    reachable = true,
                )
            }
        } catch (_: Exception) {
            CommandState(reachable = false)
        }
    }

    suspend fun pollCommand(id: String): CommandState = withContext(Dispatchers.IO) {
        if (!config.isConfigured() || id.isBlank()) return@withContext CommandState(reachable = false)
        val request = Request.Builder()
            .url(config.baseUrl() + "/command/" + id)
            .get()
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext CommandState(reachable = false)
                val json = JSONObject(resp.body?.string().orEmpty())
                CommandState(
                    id = json.optString("id", id),
                    status = json.optString("status", ""),
                    text = json.optString("text", ""),
                    result = json.optString("result", ""),
                    needsAttention = json.optBoolean("needs_attention", false),
                    blocker = json.optString("blocker", ""),
                    autoAck = json.optBoolean("auto_ack", false),
                    reachable = true,
                )
            }
        } catch (_: Exception) {
            CommandState(reachable = false)
        }
    }

    /** 启动时拉取最近一条漏收的待确认建议，实现反馈补推。 */
    suspend fun fetchPendingBrief(): CommandState = withContext(Dispatchers.IO) {
        if (!config.isConfigured()) return@withContext CommandState(reachable = false)
        val request = Request.Builder()
            .url(config.baseUrl() + "/command/pending-brief")
            .get()
            .build()
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext CommandState(reachable = false)
                val json = JSONObject(resp.body?.string().orEmpty())
                CommandState(
                    id = json.optString("id", ""),
                    status = "brief",
                    text = json.optString("text", ""),
                    result = json.optString("brief", ""),
                    reachable = true,
                )
            }
        } catch (_: Exception) {
            CommandState(reachable = false)
        }
    }

    /** 对 WorkBuddy 回填的需求建议做确认或否决。 */
    suspend fun confirmCommand(id: String, confirmed: Boolean, note: String = ""): CommandState =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured() || id.isBlank()) return@withContext CommandState(reachable = false)
            val body = JSONObject().apply {
                put("confirmed", confirmed)
                put("note", note)
            }.toString()
            val request = Request.Builder()
                .url(config.baseUrl() + "/command/" + id + "/confirm")
                .post(body.toRequestBody(jsonType))
                .build()
            try {
                client.newCall(request).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    CommandState(
                        id = json.optString("id", id),
                        status = json.optString("status", ""),
                        result = json.optString("result", ""),
                        reachable = resp.isSuccessful,
                    )
                }
            } catch (_: Exception) {
                CommandState(reachable = false)
            }
        }
}
