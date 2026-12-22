package com.deskhub

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.deskhub.core.DeskHubState
import com.deskhub.core.DeskPhase
import com.deskhub.core.Feedback
import com.deskhub.core.HubConfig
import com.deskhub.core.TtsSpeaker
import com.deskhub.core.VoiceCorrections
import com.deskhub.core.VoiceRecognizer
import com.deskhub.net.CommandClient
import com.deskhub.net.LocalBrainClient
import com.deskhub.net.PresenceClient
import com.deskhub.service.DeskHubService
import com.deskhub.ui.BreathingScreen
import com.deskhub.ui.ConfigPanel
import com.deskhub.ui.DeskHubTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 屏幕常亮（纯黑界面也需要保持点亮，呼吸光带才能透过亚克力可见）
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            DeskHubTheme {
                DeskHubApp()
            }
        }
    }
}

@Composable
private fun DeskHubApp() {
    val context = LocalContext.current
    val config = remember { HubConfig(context) }
    val state by DeskHubState.ui.collectAsState()
    val scope = rememberCoroutineScope()

    val voice = remember { VoiceRecognizer(context) }
    val voiceTts = remember { TtsSpeaker(context) }
    val commandClient = remember { CommandClient(config) }
    val presenceClient = remember { PresenceClient(config) }
    val localBrain = remember { LocalBrainClient(config) }

    var voiceJob by remember { mutableStateOf<Job?>(null) }
    var voiceReady by remember { mutableStateOf(false) }

    var showConfig by remember { mutableStateOf(!config.isConfigured()) }
    var manualMuted by remember { mutableStateOf(config.manualMuted) }

    DisposableEffect(Unit) {
        onDispose {
            voice.release()
            voiceTts.shutdown()
        }
    }

    /** 统一的失败提醒：震动 + 红色呼吸条 + 语音明确播报"没完成"，并保持到用户点按关闭。 */
    fun alertFailure(reason: String) {
        Feedback.vibrateAlert(context)
        DeskHubState.update {
            it.copy(
                voiceListening = false,
                voiceStage = "error",
                voiceError = reason,
                voiceResult = "",
            )
        }
        voiceTts.speak(Feedback.alertSpeech(reason)) {}
    }

    // 预加载离线语音模型（assets 里的 sherpa-onnx 中英双语流式模型）
    LaunchedEffect(Unit) {
        voice.init(
            onReady = { voiceReady = true },
            onError = { msg -> alertFailure(msg) },
        )
    }

    fun clearVoice() {
        DeskHubState.update {
            it.copy(
                voiceListening = false,
                voicePartial = "",
                voiceStage = "",
                voiceCommandText = "",
                voiceResult = "",
                voiceError = "",
                voiceRoute = "",
                voiceBriefId = "",
            )
        }
    }

    /** 轮询指令直到 done/failed，或 WorkBuddy 回填 brief（需求理解与建议，等待确认）。 */
    suspend fun pollCommand(id: String): Pair<String, String> {
        var offlineSince = 0L
        var offlineAlerted = false
        var queuedSince = 0L
        var lastBrief = ""
        val deadline = System.currentTimeMillis() + 10 * 60 * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(2000)
            val st = commandClient.pollCommand(id)
            if (!st.reachable) {
                if (offlineSince == 0L) offlineSince = System.currentTimeMillis()
                if (!offlineAlerted && System.currentTimeMillis() - offlineSince > 20_000L) {
                    offlineAlerted = true
                    alertFailure("电脑长时间无响应，指令可能没有执行，请检查电脑端服务")
                }
                continue
            }
            offlineSince = 0L
            if (st.status == "queued") {
                if (queuedSince == 0L) queuedSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - queuedSince > 120_000L) {
                    alertFailure("WorkBuddy 还没来得及处理，指令已暂存待办，稍后打开 WorkBuddy 即可继续")
                    presenceClient.ackHandoff()
                    return "failed" to "WorkBuddy 还没来得及处理，指令已暂存待办"
                }
                continue
            }
            queuedSince = 0L
            if (st.status == "brief") {
                if (st.result == lastBrief) continue
                lastBrief = st.result
                if (st.autoAck) {
                    // 常驻监听层已秒回执：手机立刻有反馈，同时继续等 WorkBuddy 反推真实需求
                    DeskHubState.update {
                        it.copy(voiceStage = "waiting", voiceBriefId = "", voiceRoute = "已收到 · 等 WorkBuddy 给建议")
                    }
                    voiceTts.speak("已收到，等 WorkBuddy 想清楚后给你建议") {}
                    continue
                }
                Feedback.vibrateBrief(context)
                Feedback.notifyBrief(context, st.result)
                DeskHubState.update {
                    it.copy(
                        voiceStage = "brief",
                        voiceBriefId = id,
                        voiceResult = st.result,
                        voiceRoute = "WorkBuddy 需求理解与建议",
                    )
                }
                voiceTts.speak("${st.result}，说选一、选二，或就这么办默认第一项") {}
                return "brief" to st.result
            }
            if (st.status == "done" || st.status == "failed") {
                val ok = st.status == "done" && !st.needsAttention
                val text = st.result.ifBlank { if (st.status == "done") "已完成" else "执行失败" }
                return (if (ok) "done" else "failed") to text
            }
        }
        return "failed" to "执行超时，请到电脑上查看"
    }

    /** WorkBuddy 回填需求理解与选项：轻震 + 通知栏 + 语音播报，等用户在手机上做选择。 */
    fun announceBrief(id: String, text: String) {
        Feedback.vibrateBrief(context)
        Feedback.notifyBrief(context, text)
        DeskHubState.update {
            it.copy(
                voiceStage = "brief",
                voiceBriefId = id,
                voiceResult = text,
                voiceRoute = "WorkBuddy 需求理解与建议",
            )
        }
        voiceTts.speak("$text，说选一、选二，或就这么办默认第一项") {}
    }

    // 启动/回到 App 时补推漏收的需求建议（例如装新 APK 前服务端已回填的 brief）
    LaunchedEffect(Unit) {
        delay(1500)
        val pending = commandClient.fetchPendingBrief()
        if (pending.reachable && pending.id.isNotBlank() && pending.result.isNotBlank()) {
            announceBrief(pending.id, pending.result)
        }
    }

    /** 展示并播报最终执行结果（成功 6 秒自动收起，失败保持到用户点按）。 */
    suspend fun finishCommand(status: String, out: String) {
        DeskHubState.update {
            it.copy(
                voiceStage = if (status == "done") "done" else "error",
                voiceBriefId = "",
                voiceResult = if (status == "done") out else "",
                voiceError = if (status == "done") "" else out,
            )
        }
        if (status == "done") {
            voiceTts.speak(out) {
                voiceJob = scope.launch {
                    delay(6000)
                    if (DeskHubState.ui.value.voiceStage == "done") clearVoice()
                }
            }
        } else {
            alertFailure(out)
        }
        presenceClient.ackHandoff()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val camGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (camGranted && config.isConfigured()) {
            DeskHubService.start(context)
        }
    }

    fun requestPermsThenStart() {
        val needed = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            DeskHubService.start(context)
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    LaunchedEffect(Unit) {
        if (config.isConfigured()) {
            requestPermsThenStart()
        }
    }

    // ---- 语音指令：点麦克风 → 离线识别 → 发给电脑 → 轮询结果 → 播报 ----
    fun onMicClick() {
        val cur = DeskHubState.ui.value
        if (cur.voiceListening) {
            voice.stop()
            return
        }
        if (cur.voiceStage == "thinking" || cur.voiceStage == "sending" ||
            cur.voiceStage == "running"
        ) return
        if (!voiceReady) {
            alertFailure("语音模型还在加载，请稍等再试")
            return
        }
        if (cur.voiceStage == "waiting") {
            voiceJob?.cancel()
            DeskHubState.update { it.copy(voiceBriefId = "") }
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            alertFailure("请先授予麦克风权限")
            permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        voiceTts.stop()
        DeskHubState.update {
            it.copy(
                voiceListening = true,
                voicePartial = "",
                voiceStage = "listening",
                voiceCommandText = "",
                voiceResult = "",
                voiceError = "",
            )
        }
        voice.start(
            onPartial = { text ->
                DeskHubState.update { it.copy(voicePartial = text) }
            },
            onDone = { rawText ->
                val text = VoiceCorrections.normalize(rawText)
                val curState = DeskHubState.ui.value
                // 若 WorkBuddy 已回填「需求理解与建议」，先等用户确认或修正，再执行
                if (curState.voiceStage == "brief" && curState.voiceBriefId.isNotBlank()) {
                    val briefId = curState.voiceBriefId
                    val confirmWords = Regex("^(就这么办|就这个|可以|好的?|行|嗯|对|确认|开始|执行|照办|同意|没问题|ok)\\s*[。！!？?]*$", RegexOption.IGNORE_CASE)
                    val rejectWords = Regex("(不对|不是这个|改一下|换一个|重新|不要了|算了|取消|别做)")
                    val choiceRe = Regex("(?:选|要|第)\\s*([一二三1-3])\\s*(?:个|项|条|方案)?|^([一二三1-3])\\s*[。！!？?]*$")
                    val choiceNum = choiceRe.find(text.trim())?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }?.let {
                        when (it) { "一" -> 1; "二" -> 2; "三" -> 3; else -> it.toIntOrNull() }
                    }
                    if (confirmWords.containsMatchIn(text.trim()) || choiceNum != null) {
                        val note = if (choiceNum != null) "选择选项$choiceNum：$text" else "就这么办（默认第一项）"
                        DeskHubState.update {
                            it.copy(voiceStage = "running", voiceBriefId = "", voiceRoute = "已确认 · 执行中")
                        }
                        voiceJob?.cancel()
                        voiceJob = scope.launch {
                            val conf = commandClient.confirmCommand(briefId, true, note)
                            if (!conf.reachable) {
                                alertFailure("连不上电脑，确认没有送达，请重试")
                                return@launch
                            }
                            val (status, out) = pollCommand(briefId)
                            if (status == "brief") {
                                announceBrief(briefId, out)
                            } else {
                                finishCommand(status, out)
                            }
                        }
                        return@start
                    }
                    if (rejectWords.containsMatchIn(text)) {
                        DeskHubState.update {
                            it.copy(voiceStage = "done", voiceBriefId = "", voiceResult = "已放弃这条建议", voiceRoute = "已取消")
                        }
                        voiceTts.speak("已放弃这条建议") {}
                        voiceJob?.cancel()
                        voiceJob = scope.launch { commandClient.confirmCommand(briefId, false, text) }
                        return@start
                    }
                    // 用户说的是别的内容 → 放弃旧建议，当新指令处理
                    voiceJob?.cancel()
                    voiceJob = scope.launch { commandClient.confirmCommand(briefId, false, text) }
                }
                DeskHubState.update {
                    it.copy(
                        voiceListening = false,
                        voicePartial = text,
                        voiceStage = "thinking",
                        voiceCommandText = text,
                    )
                }
                voiceJob?.cancel()
                voiceJob = scope.launch {
                    // 先让手机本地千问做意图识别 / 分类 / 任务规范化
                    val decision = localBrain.decide(text)
                    if (decision.ok) {
                        when (decision.intent) {
                            "cancel" -> {
                                voiceTts.stop()
                                DeskHubState.update {
                                    it.copy(voiceStage = "done", voiceResult = "已取消", voiceError = "", voiceRoute = "已取消")
                                }
                                voiceTts.speak("已取消") {}
                                presenceClient.ackHandoff()
                                return@launch
                            }
                            "local" -> {
                                val reply = decision.reply.ifBlank { localBrain.answerLocally(text, decision.detail) }
                                DeskHubState.update {
                                    it.copy(
                                        voiceStage = "done",
                                        voiceResult = reply,
                                        voiceError = "",
                                        voiceRoute = if (decision.detail.contains("纠正")) "本地回答 · 已纠正误判" else "本地回答",
                                    )
                                }
                                voiceTts.speak(reply) {
                                    voiceJob = scope.launch {
                                        delay(6000)
                                        if (DeskHubState.ui.value.voiceStage == "done") clearVoice()
                                    }
                                }
                                return@launch
                            }
                        }
                    }
                    // 本地模型不可用 / 超时 / 判定需电脑 → 派发电脑（降级时不丢指令）
                    val dispatchText = if (decision.ok && decision.task.isNotBlank()) decision.task else text
                    DeskHubState.update {
                        it.copy(
                            voiceStage = "sending",
                            voiceCommandText = dispatchText,
                            voiceRoute = if (decision.ok) "派发电脑" else "降级直发（本地模型未响应）",
                        )
                    }
                    val sent = commandClient.sendCommand(dispatchText)
                    if (!sent.reachable || sent.id.isBlank()) {
                        alertFailure("连不上电脑，指令没有发出，请检查局域网和电脑端服务")
                        return@launch
                    }
                    DeskHubState.update { it.copy(voiceStage = "running") }

                    val (status, out) = pollCommand(sent.id)
                    if (status == "brief") {
                        announceBrief(sent.id, out)
                        return@launch
                    }
                    finishCommand(status, out)
                }
            },
            onError = { msg ->
                alertFailure(msg)
            },
        )
    }

    if (showConfig) {
        ConfigPanel(
            initialHost = config.serverHost,
            initialPort = config.serverPort.toString(),
            initialDeviceId = config.deviceId,
            initialAwaySec = config.awayThresholdSec.toString(),
            manualMuted = manualMuted,
            initialLocalLlmEnabled = config.localLlmEnabled,
            initialLocalLlmUrl = config.localLlmUrl,
            initialLocalLlmModel = config.localLlmModel,
            initialLocalLlmTimeout = config.localLlmTimeoutSec.toString(),
            state = state,
            onManualMuteChange = { muted ->
                manualMuted = muted
                config.manualMuted = muted
                DeskHubService.reloadConfig(context)
            },
            onStartService = { requestPermsThenStart() },
            onStopService = { DeskHubService.stop(context) },
            onSaveAndClose = { host, port, deviceId, awaySec, llmEnabled, llmUrl, llmModel, llmTimeout ->
                config.serverHost = host
                config.serverPort = port
                config.deviceId = deviceId
                config.awayThresholdSec = awaySec
                config.localLlmEnabled = llmEnabled
                config.localLlmUrl = llmUrl
                config.localLlmModel = llmModel
                config.localLlmTimeoutSec = llmTimeout
                DeskHubState.update { it.copy(awayThresholdSec = awaySec) }
                showConfig = false
                requestPermsThenStart()
            },
            onClose = { showConfig = false },
        )
    } else {
        BreathingScreen(
            state = state,
            onTap = {
                val cur = DeskHubState.ui.value
                if (cur.voiceStage.isNotEmpty() && cur.voiceStage != "listening") {
                    voiceTts.stop()
                    clearVoice()
                } else if (cur.phase == DeskPhase.RETURN_PENDING) {
                    DeskHubService.confirm(context)
                }
            },
            onLongPress = { showConfig = true },
            onMicClick = { onMicClick() },
        )
    }
}
