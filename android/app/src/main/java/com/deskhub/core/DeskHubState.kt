package com.deskhub.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 四个显式状态，对应交接方案的状态机。 */
enum class DeskPhase {
    /** 在座、无待交接断点：全黑息屏 */
    IDLE_PRESENT,

    /** 离开超过阈值：微弱柔白呼吸光带，允许后台接管任务 */
    AWAY_HANDOFF,

    /** 回座且存在断点：琥珀色呼吸光带，等待确认后 TTS 播报 */
    RETURN_PENDING,

    /** 物理遮挡 / 手动静音：熄灭，强制停采音视频，上报 muted:true */
    MUTED_PHYSICAL;

    /** 转成服务端协议里的 state 字符串。 */
    fun toServerState(): String = when (this) {
        IDLE_PRESENT -> "IDLE_PRESENT"
        AWAY_HANDOFF -> "AWAY"
        RETURN_PENDING -> "RETURN_PENDING"
        MUTED_PHYSICAL -> "MUTED_PHYSICAL"
    }
}

/** UI 观察到的运行时状态快照。 */
data class HubUiState(
    val phase: DeskPhase = DeskPhase.IDLE_PRESENT,
    val muted: Boolean = false,
    val mutedReason: String = "",
    val faceDetected: Boolean = false,
    val secondsSinceFace: Int = 0,
    val hasHandoff: Boolean = false,
    val handoffSummary: String = "",
    val pendingCount: Int = 0,
    val ttsSpeaking: Boolean = false,
    val serverReachable: Boolean = false,
    val lastError: String = "",
    val lastEvent: String = "",
    val serviceRunning: Boolean = false,
    val awayThresholdSec: Int = 60,

    // ---- 语音指令（手机端离线识别 → 电脑执行） ----
    val voiceListening: Boolean = false,
    val voicePartial: String = "",
    /** "" | "listening" | "thinking" | "sending" | "running" | "brief" | "done" | "error" */
    val voiceStage: String = "",
    /** 等待用户确认的需求建议所对应的指令 id。 */
    val voiceBriefId: String = "",
    val voiceCommandText: String = "",
    val voiceResult: String = "",
    val voiceError: String = "",
    /** 端侧路由结果标签，方便排查：本地回答 / 派发电脑 / 已取消 / 降级直发 */
    val voiceRoute: String = "",
)

/** 进程内单例：Service 写，Compose UI 读。 */
object DeskHubState {
    private val _ui = MutableStateFlow(HubUiState())
    val ui: StateFlow<HubUiState> = _ui.asStateFlow()

    fun update(transform: (HubUiState) -> HubUiState) {
        _ui.update(transform)
    }
}
