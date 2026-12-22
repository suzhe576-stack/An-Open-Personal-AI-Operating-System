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

/** 服务端 /presence 的响应（断点交接包）。 */
data class PresenceResult(
    val hasHandoff: Boolean = false,
    val summary: String = "",
    val pendingCount: Int = 0,
    val allowBackgroundTakeover: Boolean = false,
    val reachable: Boolean = false,
)

/**
 * 局域网 HTTP 客户端（OkHttp）。
 * - 单次请求 2s 超时，失败返回 reachable=false，由上层按心跳重试恢复。
 * - 依赖 HubConfig 实时读取地址，配置页改完立即生效。
 */
class PresenceClient(private val config: HubConfig) {

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .writeTimeout(2, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 上报在场状态，响应里带回最新断点包。 */
    suspend fun reportPresence(
        state: String,
        reason: String,
        muted: Boolean,
    ): PresenceResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured()) return@withContext PresenceResult(reachable = false)

        val bodyJson = JSONObject().apply {
            put("device_id", config.deviceId)
            put("state", state)
            put("reason", reason)
            put("muted", muted)
            put("ts", System.currentTimeMillis() / 1000L)
        }.toString()

        val request = Request.Builder()
            .url(config.baseUrl() + "/presence")
            .post(bodyJson.toRequestBody(jsonType))
            .build()

        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext PresenceResult(reachable = false)
                val text = resp.body?.string().orEmpty()
                val json = JSONObject(text)
                PresenceResult(
                    hasHandoff = json.optBoolean("has_handoff", false),
                    summary = json.optString("summary", ""),
                    pendingCount = json.optInt("pending_count", 0),
                    allowBackgroundTakeover = json.optBoolean("allow_background_takeover", false),
                    reachable = true,
                )
            }
        } catch (_: Exception) {
            PresenceResult(reachable = false)
        }
    }

    /** 播报完成 / 跳过之后确认已读，清空服务端断点。 */
    suspend fun ackHandoff(): Boolean = withContext(Dispatchers.IO) {
        if (!config.isConfigured()) return@withContext false
        val request = Request.Builder()
            .url(config.baseUrl() + "/handoff/ack")
            .post("{}".toRequestBody(jsonType))
            .build()
        try {
            client.newCall(request).execute().use { resp -> resp.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }
}
