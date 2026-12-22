package com.deskhub.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.deskhub.MainActivity
import com.deskhub.R
import com.deskhub.core.DeskHubState
import com.deskhub.core.DeskPhase
import com.deskhub.core.HubConfig
import com.deskhub.core.PresenceAnalyzer
import com.deskhub.core.TtsSpeaker
import com.deskhub.net.PresenceClient
import com.deskhub.net.PresenceResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 前台保活服务：在场感知 + 状态机 + 隐私联动 + 网络上报 + TTS 播报。
 *
 * 状态机（与交接方案一致）：
 *   IDLE_PRESENT ──无脸超过阈值──▶ AWAY_HANDOFF ──再次见脸──▶ RETURN_PENDING ──点按确认──▶ IDLE_PRESENT
 *   任意状态 ──距离传感器近距/手动静音──▶ MUTED_PHYSICAL（停采、停播、上报 muted:true）
 *   MUTED_PHYSICAL ──遮挡移开/取消静音──▶ 回到 IDLE_PRESENT（若仍有待确认断点则回 RETURN_PENDING）
 */
class DeskHubService : LifecycleService(), SensorEventListener {

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var config: HubConfig
    private lateinit var client: PresenceClient

    private var tts: TtsSpeaker? = null
    private var analyzer: PresenceAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraRunning = false

    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var heartbeatJob: Job? = null

    private var currentPhase = DeskPhase.IDLE_PRESENT
    private var proximityNear = false
    private var manualMuted = false

    private var noFaceSinceElapsed = 0L

    private var handoffSummary = ""
    private var handoffPendingCount = 0

    private var serviceStartedOnce = false

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------
    override fun onCreate() {
        super.onCreate()
        config = HubConfig(this)
        client = PresenceClient(config)
        manualMuted = config.manualMuted

        createNotificationChannel()
        tts = TtsSpeaker(this)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        proximitySensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }

        startWakeLock()

        DeskHubState.update {
            it.copy(serviceRunning = true, awayThresholdSec = config.awayThresholdSec)
        }

        heartbeatJob = lifecycleScope.launch {
            while (isActive) {
                delay(HEARTBEAT_MS)
                renewWakeLockIfNeeded()
                reportCurrentState("heartbeat")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> handleStart()
            ACTION_RELOAD_CONFIG -> handleReloadConfig()
            ACTION_CONFIRM -> onUserConfirm(forceSkip = false)
            ACTION_SKIP -> onUserConfirm(forceSkip = true)
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        heartbeatJob?.cancel()
        stopCamera()
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Throwable) {
        }
        tts?.shutdown()
        tts = null
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeLock = null
        DeskHubState.update { it.copy(serviceRunning = false, ttsSpeaking = false) }
        super.onDestroy()
    }

    private fun handleStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            DeskHubState.update { it.copy(lastError = "缺少相机权限，无法启动采集") }
            stopSelf()
            return
        }
        manualMuted = config.manualMuted
        DeskHubState.update { it.copy(awayThresholdSec = config.awayThresholdSec) }
        startForegroundWithNotification()
        reconcileMuteState()
        ensureCameraStarted()
        if (!serviceStartedOnce) {
            serviceStartedOnce = true
            probeHandoffOnStart()
        }
    }

    private fun handleReloadConfig() {
        manualMuted = config.manualMuted
        DeskHubState.update { it.copy(awayThresholdSec = config.awayThresholdSec) }
        reconcileMuteState()
    }

    // ------------------------------------------------------------------
    // 相机：CameraX + ML Kit 离线人脸
    // ------------------------------------------------------------------
    private fun ensureCameraStarted() {
        if (cameraRunning || proximityNear || manualMuted) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            DeskHubState.update { it.copy(lastError = "相机权限未授予") }
            return
        }

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                @Suppress("DEPRECATION")
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val instance = PresenceAnalyzer(
                    intervalMs = { config.frameIntervalMs.toLong() },
                    onResult = { hasFace -> mainHandler.post { handleFaceResult(hasFace) } },
                )
                analyzer = instance
                analysis.setAnalyzer(ContextCompat.getMainExecutor(this), instance)

                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                cameraRunning = true
                DeskHubState.update { it.copy(lastEvent = "camera_started") }
            } catch (t: Throwable) {
                cameraRunning = false
                DeskHubState.update {
                    it.copy(lastError = "相机启动失败: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        try {
            analyzer?.close()
        } catch (_: Throwable) {
        }
        analyzer = null
        try {
            cameraProvider?.unbindAll()
        } catch (_: Throwable) {
        }
        cameraRunning = false
    }

    // ------------------------------------------------------------------
    // 在场感知 → 状态机
    // ------------------------------------------------------------------
    private fun handleFaceResult(hasFace: Boolean) {
        if (currentPhase == DeskPhase.MUTED_PHYSICAL) return

        if (hasFace) {
            noFaceSinceElapsed = 0L
            DeskHubState.update { it.copy(faceDetected = true, secondsSinceFace = 0) }
            if (currentPhase == DeskPhase.AWAY_HANDOFF) {
                onReturnDetected()
            }
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (noFaceSinceElapsed == 0L) noFaceSinceElapsed = now
        val awayMs = now - noFaceSinceElapsed
        DeskHubState.update {
            it.copy(faceDetected = false, secondsSinceFace = (awayMs / 1000L).toInt())
        }

        val thresholdMs = config.awayThresholdSec * 1000L
        val canGoAway = currentPhase == DeskPhase.IDLE_PRESENT ||
            currentPhase == DeskPhase.RETURN_PENDING
        if (canGoAway && awayMs >= thresholdMs) {
            enterAway()
        }
    }

    private fun enterAway() {
        if (currentPhase == DeskPhase.AWAY_HANDOFF) return
        tts?.stop()
        handoffSummary = ""
        handoffPendingCount = 0
        DeskHubState.update {
            it.copy(ttsSpeaking = false, hasHandoff = false, handoffSummary = "", pendingCount = 0)
        }
        setPhase(DeskPhase.AWAY_HANDOFF, "no_face_${config.awayThresholdSec}s")
    }

    /** 离座后再次见到人脸：取断点；有断点 → RETURN_PENDING（琥珀呼吸），无断点 → IDLE。 */
    private fun onReturnDetected() {
        currentPhase = DeskPhase.RETURN_PENDING
        DeskHubState.update {
            it.copy(phase = DeskPhase.RETURN_PENDING, lastEvent = "return_detected")
        }
        lifecycleScope.launch {
            val res = client.reportPresence("RETURNED", "face_detected", isEffectivelyMuted())
            DeskHubState.update { it.copy(serverReachable = res.reachable) }

            if (res.hasHandoff && res.summary.isNotBlank()) {
                handoffSummary = res.summary
                handoffPendingCount = res.pendingCount
                DeskHubState.update {
                    it.copy(
                        hasHandoff = true,
                        handoffSummary = res.summary,
                        pendingCount = res.pendingCount,
                        lastEvent = "handoff_ready",
                    )
                }
            } else {
                handoffSummary = ""
                handoffPendingCount = 0
                DeskHubState.update {
                    it.copy(hasHandoff = false, handoffSummary = "", pendingCount = 0)
                }
                if (currentPhase == DeskPhase.RETURN_PENDING) {
                    setPhase(DeskPhase.IDLE_PRESENT, "no_handoff")
                }
            }
        }
    }

    private fun setPhase(phase: DeskPhase, reason: String) {
        currentPhase = phase
        DeskHubState.update {
            it.copy(
                phase = phase,
                muted = phase == DeskPhase.MUTED_PHYSICAL,
                mutedReason = if (phase == DeskPhase.MUTED_PHYSICAL) reason else "",
                lastEvent = if (reason.isBlank()) phase.name else "${phase.name}: $reason",
            )
        }
        lifecycleScope.launch { reportCurrentState(reason) }
    }

    private suspend fun reportCurrentState(reason: String): PresenceResult {
        val res = client.reportPresence(currentPhase.toServerState(), reason, isEffectivelyMuted())
        DeskHubState.update { it.copy(serverReachable = res.reachable) }
        return res
    }

    private fun isEffectivelyMuted(): Boolean =
        proximityNear || manualMuted || currentPhase == DeskPhase.MUTED_PHYSICAL

    // ------------------------------------------------------------------
    // 隐私联动：距离传感器（物理滑片） + 手动静音
    // ------------------------------------------------------------------
    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_PROXIMITY) return
        val sensor = proximitySensor ?: return
        val value = event.values.firstOrNull() ?: return
        val near = value < sensor.maximumRange
        if (near == proximityNear) return
        proximityNear = near
        reconcileMuteState()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // no-op
    }

    private fun reconcileMuteState() {
        val wantMuted = proximityNear || manualMuted
        if (wantMuted) {
            if (currentPhase != DeskPhase.MUTED_PHYSICAL) {
                stopCamera()
                tts?.stop()
                DeskHubState.update { it.copy(ttsSpeaking = false) }
                setPhase(
                    DeskPhase.MUTED_PHYSICAL,
                    if (proximityNear) "proximity_cover" else "manual_mute",
                )
            }
        } else {
            if (currentPhase == DeskPhase.MUTED_PHYSICAL) {
                noFaceSinceElapsed = 0L
                val resumeToPending = handoffSummary.isNotBlank()
                ensureCameraStarted()
                if (resumeToPending) {
                    setPhase(DeskPhase.RETURN_PENDING, "unmuted_resume_pending")
                } else {
                    setPhase(DeskPhase.IDLE_PRESENT, "unmuted_resume")
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 确认 / 跳过 / 播报
    // ------------------------------------------------------------------
    private fun onUserConfirm(forceSkip: Boolean) {
        if (currentPhase != DeskPhase.RETURN_PENDING) return

        val speaking = DeskHubState.ui.value.ttsSpeaking
        if (forceSkip || speaking) {
            // 播报中再次点按 = 跳过
            tts?.stop()
            finishHandoff("skipped")
            return
        }

        val summary = handoffSummary.ifBlank { DeskHubState.ui.value.handoffSummary }
        if (summary.isBlank()) {
            finishHandoff("empty_summary")
            return
        }

        DeskHubState.update { it.copy(ttsSpeaking = true, lastEvent = "tts_start") }
        tts?.speak(summary) {
            finishHandoff("tts_done")
        }
    }

    private fun finishHandoff(reason: String) {
        if (currentPhase != DeskPhase.RETURN_PENDING) return
        handoffSummary = ""
        handoffPendingCount = 0
        DeskHubState.update {
            it.copy(hasHandoff = false, handoffSummary = "", pendingCount = 0, ttsSpeaking = false)
        }
        setPhase(DeskPhase.IDLE_PRESENT, reason)
        lifecycleScope.launch { client.ackHandoff() }
    }

    /** 服务刚启动时拉一次断点：如果服务端已有待交接断点，直接亮琥珀等待确认。 */
    private fun probeHandoffOnStart() {
        lifecycleScope.launch {
            val res = client.reportPresence(
                currentPhase.toServerState(),
                "service_start",
                isEffectivelyMuted(),
            )
            DeskHubState.update { it.copy(serverReachable = res.reachable) }
            if (res.reachable &&
                res.hasHandoff && res.summary.isNotBlank() &&
                currentPhase != DeskPhase.MUTED_PHYSICAL
            ) {
                handoffSummary = res.summary
                handoffPendingCount = res.pendingCount
                currentPhase = DeskPhase.RETURN_PENDING
                DeskHubState.update {
                    it.copy(
                        phase = DeskPhase.RETURN_PENDING,
                        hasHandoff = true,
                        handoffSummary = res.summary,
                        pendingCount = res.pendingCount,
                        lastEvent = "handoff_ready_on_start",
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 保活：前台通知 + WakeLock + 心跳
    // ------------------------------------------------------------------
    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Desk Hub 在场服务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持在场感知与断点交接运行"
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_deskhub)
            .setContentTitle("Desk Hub 运行中")
            .setContentText("在场感知 · 断点交接")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .build()
    }

    private fun startWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DeskHub:presence").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun renewWakeLockIfNeeded() {
        val lock = wakeLock ?: return
        try {
            if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------------
    // 对外动作入口
    // ------------------------------------------------------------------
    companion object {
        const val ACTION_START = "com.deskhub.action.START"
        const val ACTION_STOP = "com.deskhub.action.STOP"
        const val ACTION_CONFIRM = "com.deskhub.action.CONFIRM"
        const val ACTION_SKIP = "com.deskhub.action.SKIP"
        const val ACTION_RELOAD_CONFIG = "com.deskhub.action.RELOAD_CONFIG"

        private const val CHANNEL_ID = "desk_hub_foreground"
        private const val NOTIFICATION_ID = 4101
        private const val HEARTBEAT_MS = 15_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            val intent = Intent(context, DeskHubService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DeskHubService::class.java))
        }

        fun confirm(context: Context) {
            val intent = Intent(context, DeskHubService::class.java).setAction(ACTION_CONFIRM)
            context.startService(intent)
        }

        fun skip(context: Context) {
            val intent = Intent(context, DeskHubService::class.java).setAction(ACTION_SKIP)
            context.startService(intent)
        }

        fun reloadConfig(context: Context) {
            val intent = Intent(context, DeskHubService::class.java).setAction(ACTION_RELOAD_CONFIG)
            context.startService(intent)
        }
    }
}
