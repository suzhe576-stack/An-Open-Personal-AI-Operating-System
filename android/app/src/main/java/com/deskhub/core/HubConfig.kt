package com.deskhub.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 本机配置（SharedPreferences）。
 * 电脑局域网 IP、端口、防抖秒数、设备 ID、手动静音都在这里。
 */
class HubConfig(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverHost: String
        get() = prefs.getString(KEY_HOST, "") ?: ""
        set(value) = prefs.edit().putString(KEY_HOST, value.trim()).apply()

    var serverPort: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PORT, value.coerceIn(1, 65535)).apply()

    var deviceId: String
        get() = prefs.getString(KEY_DEVICE, DEFAULT_DEVICE) ?: DEFAULT_DEVICE
        set(value) {
            prefs.edit()
                .putString(KEY_DEVICE, value.trim().ifEmpty { DEFAULT_DEVICE })
                .apply()
        }

    /** 连续无脸多久判定为离开。测试 30–60s，正式 300s。 */
    var awayThresholdSec: Int
        get() = prefs.getInt(KEY_AWAY, DEFAULT_AWAY_SEC)
        set(value) = prefs.edit().putInt(KEY_AWAY, value.coerceIn(5, 3600)).apply()

    /** 手动静音（配置页开关），与距离传感器联动共同决定 MUTED_PHYSICAL。 */
    var manualMuted: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_MUTE, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_MUTE, value).apply()

    /** 抽帧间隔（毫秒），默认 2000ms。 */
    var frameIntervalMs: Int
        get() = prefs.getInt(KEY_FRAME_INTERVAL, DEFAULT_FRAME_INTERVAL_MS)
        set(value) = prefs.edit().putInt(KEY_FRAME_INTERVAL, value.coerceIn(500, 10000)).apply()

    /** 是否启用手机本地模型做意图分类/任务派发。 */
    var localLlmEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_LLM_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_LLM_ENABLED, value).apply()

    /** 手机本地模型 OpenAI 兼容接口地址。 */
    var localLlmUrl: String
        get() = prefs.getString(KEY_LOCAL_LLM_URL, DEFAULT_LOCAL_LLM_URL) ?: DEFAULT_LOCAL_LLM_URL
        set(value) = prefs.edit().putString(KEY_LOCAL_LLM_URL, value.trim()).apply()

    /** 本地模型名；留空则不传 model 字段（部分单机推理服务不需要）。 */
    var localLlmModel: String
        get() = prefs.getString(KEY_LOCAL_LLM_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LOCAL_LLM_MODEL, value.trim()).apply()

    /** 本地模型等待超时秒数。 */
    var localLlmTimeoutSec: Int
        get() = prefs.getInt(KEY_LOCAL_LLM_TIMEOUT, DEFAULT_LOCAL_LLM_TIMEOUT)
        set(value) = prefs.edit().putInt(KEY_LOCAL_LLM_TIMEOUT, value.coerceIn(5, 90)).apply()

    fun isConfigured(): Boolean = serverHost.isNotBlank() && serverPort > 0

    fun baseUrl(): String = "http://$serverHost:$serverPort"

    companion object {
        private const val PREFS_NAME = "desk_hub_prefs"
        private const val KEY_HOST = "server_host"
        private const val KEY_PORT = "server_port"
        private const val KEY_DEVICE = "device_id"
        private const val KEY_AWAY = "away_threshold_sec"
        private const val KEY_MANUAL_MUTE = "manual_muted"
        private const val KEY_FRAME_INTERVAL = "frame_interval_ms"
        private const val KEY_LOCAL_LLM_ENABLED = "local_llm_enabled"
        private const val KEY_LOCAL_LLM_URL = "local_llm_url"
        private const val KEY_LOCAL_LLM_MODEL = "local_llm_model"
        private const val KEY_LOCAL_LLM_TIMEOUT = "local_llm_timeout_sec"

        const val DEFAULT_PORT = 8787
        const val DEFAULT_DEVICE = "rn8-desk-01"
        const val DEFAULT_AWAY_SEC = 60        // 测试 30–60s
        const val PRODUCTION_AWAY_SEC = 300    // 正式 300s
        const val DEFAULT_FRAME_INTERVAL_MS = 2000
        const val DEFAULT_LOCAL_LLM_URL = "http://127.0.0.1:8080/v1/chat/completions"
        const val DEFAULT_LOCAL_LLM_TIMEOUT = 25
    }
}
