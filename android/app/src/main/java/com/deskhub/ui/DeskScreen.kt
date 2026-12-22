package com.deskhub.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deskhub.core.DeskPhase
import com.deskhub.core.HubUiState

@Composable
fun DeskHubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFFFB347),
            onPrimary = Color.Black,
            background = Color.Black,
            surface = Color(0xFF111214),
            onSurface = Color(0xFFEDEDED),
        ),
        content = content,
    )
}

/**
 * 主界面：纯黑背景 + 底部细窄呼吸光带。
 * - IDLE_PRESENT / MUTED_PHYSICAL：全黑（光带熄灭）
 * - AWAY_HANDOFF：微弱柔白呼吸
 * - RETURN_PENDING：缓慢琥珀色呼吸（等待点按确认）
 * 单击 = 确认/跳过，长按 = 打开配置。
 */
@Composable
fun BreathingScreen(
    state: HubUiState,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onMicClick: () -> Unit = {},
) {
    val transition = rememberInfiniteTransition(label = "desk_hub_breath")
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onLongPress = { onLongPress() },
                )
            },
    ) {
        when (state.phase) {
            DeskPhase.IDLE_PRESENT, DeskPhase.MUTED_PHYSICAL -> Unit

            DeskPhase.AWAY_HANDOFF -> {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 30.dp)
                        .width(210.dp)
                        .height(5.dp)
                        .background(
                            color = Color(0xFFF4F7FF).copy(alpha = 0.10f + 0.40f * breath),
                            shape = RoundedCornerShape(50),
                        ),
                )
            }

            DeskPhase.RETURN_PENDING -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 30.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (!state.ttsSpeaking) {
                        Text(
                            text = "轻触确认",
                            color = Color(0x40FFE0A3),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(220.dp)
                            .height(5.dp)
                            .background(
                                color = Color(0xFFFFB347).copy(alpha = 0.22f + 0.60f * breath),
                                shape = RoundedCornerShape(50),
                            ),
                    )
                }
            }
        }

        // ---- 失败提醒红灯：即使浮层没注意，底部也会有红色呼吸光带 ----
        if (state.voiceStage == "error") {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
                    .width(240.dp)
                    .height(6.dp)
                    .background(
                        color = Color(0xFFFF4D4D).copy(alpha = 0.25f + 0.65f * breath),
                        shape = RoundedCornerShape(50),
                    ),
            )
        }

        // ---- 语音指令浮层：识别文字 / 执行状态 / 结果 ----
        if (state.voiceStage.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp)
                    .padding(bottom = 118.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (state.voiceStage) {
                    "listening" -> {
                        Text(
                            text = "正在听…",
                            color = Color(0x99FFFFFF),
                            fontSize = 12.sp,
                        )
                        if (state.voicePartial.isNotBlank()) {
                            Text(
                                text = state.voicePartial,
                                color = Color.White,
                                fontSize = 18.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }

                    "thinking" -> {
                        Text(
                            text = "本地模型判断中…",
                            color = Color(0xFFC7B8FF),
                            fontSize = 13.sp,
                        )
                        if (state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = state.voiceCommandText,
                                color = Color(0x99FFFFFF),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    "sending" -> Text(
                        text = "正在发送…",
                        color = Color(0xCCFFFFFF),
                        fontSize = 14.sp,
                    )

                    "running" -> {
                        Text(
                            text = state.voiceRoute.ifBlank { "电脑执行中…" },
                            color = Color(0xFFFFC66D),
                            fontSize = 13.sp,
                        )
                        if (state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = state.voiceCommandText,
                                color = Color(0x99FFFFFF),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    "waiting" -> {
                        Text(
                            text = state.voiceRoute.ifBlank { "已收到 · 等 WorkBuddy 给建议" },
                            color = Color(0xFFB8D8FF),
                            fontSize = 13.sp,
                        )
                        if (state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = state.voiceCommandText,
                                color = Color(0x99FFFFFF),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    "brief" -> {
                        Text(
                            text = "WorkBuddy 需求理解与建议",
                            color = Color(0xFFB8D8FF),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = state.voiceResult,
                            color = Color.White,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            text = "说「选一 / 选二」做选择，「就这么办」默认第一项",
                            color = Color(0xAAFFFFFF),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        if (state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = "你说：${state.voiceCommandText}",
                                color = Color(0x66FFFFFF),
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    "done" -> {
                        Text(
                            text = state.voiceRoute.ifBlank { "已完成" },
                            color = Color(0xFF9CE6A8),
                            fontSize = 12.sp,
                        )
                        Text(
                            text = state.voiceResult,
                            color = Color.White,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        if (state.voiceRoute.startsWith("本地") && state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = "你说：${state.voiceCommandText}",
                                color = Color(0x66FFFFFF),
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }

                    "error" -> {
                        Text(
                            text = "未完成 · 需要你处理",
                            color = Color(0xFFFF6B6B),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (state.voiceCommandText.isNotBlank()) {
                            Text(
                                text = "指令：${state.voiceCommandText}",
                                color = Color(0x99FFFFFF),
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        Text(
                            text = state.voiceError,
                            color = Color(0xFFFFB3B3),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Text(
                            text = "点按屏幕关闭提醒",
                            color = Color(0x66FFFFFF),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
            }
        }

        // ---- 右下角麦克风按钮：点一下开始听，再点一下结束并发送 ----
        if (state.voiceStage.isEmpty() || state.voiceStage == "listening") {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 24.dp)
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.voiceListening) Color(0x33FFB347) else Color(0x14FFFFFF),
                    )
                    .clickable { onMicClick() },
                contentAlignment = Alignment.Center,
            ) {
                MicGlyph(
                    tint = if (state.voiceListening) Color(0xFFFFB347) else Color(0x99FFFFFF),
                )
            }
        }
    }
}

/** 简易麦克风图标（Canvas 绘制，避免引入图标库）。 */
@Composable
private fun MicGlyph(tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 2.dp.toPx())
        // 麦克风头
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.06f),
            size = Size(w * 0.32f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.16f),
            style = stroke,
        )
        // 支架弧线
        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.26f),
            size = Size(w * 0.60f, h * 0.48f),
            style = stroke,
        )
        // 竖杆
        drawLine(
            color = tint,
            start = Offset(w * 0.50f, h * 0.76f),
            end = Offset(w * 0.50f, h * 0.94f),
            strokeWidth = 2.dp.toPx(),
        )
    }
}

/** 联调配置页：首次启动或长按屏幕进入。 */
@Composable
fun ConfigPanel(
    initialHost: String,
    initialPort: String,
    initialDeviceId: String,
    initialAwaySec: String,
    manualMuted: Boolean,
    initialLocalLlmEnabled: Boolean,
    initialLocalLlmUrl: String,
    initialLocalLlmModel: String,
    initialLocalLlmTimeout: String,
    state: HubUiState,
    onManualMuteChange: (Boolean) -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onSaveAndClose: (
        host: String,
        port: Int,
        deviceId: String,
        awaySec: Int,
        localLlmEnabled: Boolean,
        localLlmUrl: String,
        localLlmModel: String,
        localLlmTimeout: Int,
    ) -> Unit,
    onClose: () -> Unit,
) {
    var host by remember(initialHost) { mutableStateOf(initialHost) }
    var port by remember(initialPort) { mutableStateOf(initialPort) }
    var deviceId by remember(initialDeviceId) { mutableStateOf(initialDeviceId) }
    var awaySec by remember(initialAwaySec) { mutableStateOf(initialAwaySec) }
    var localLlmEnabled by remember(initialLocalLlmEnabled) { mutableStateOf(initialLocalLlmEnabled) }
    var localLlmUrl by remember(initialLocalLlmUrl) { mutableStateOf(initialLocalLlmUrl) }
    var localLlmModel by remember(initialLocalLlmModel) { mutableStateOf(initialLocalLlmModel) }
    var localLlmTimeout by remember(initialLocalLlmTimeout) { mutableStateOf(initialLocalLlmTimeout) }

    val portValue = port.toIntOrNull()
    val awayValue = awaySec.toIntOrNull()
    val timeoutValue = localLlmTimeout.toIntOrNull()
    val valid = host.isNotBlank() &&
        portValue != null && portValue in 1..65535 &&
        awayValue != null && awayValue in 5..3600 &&
        timeoutValue != null && timeoutValue in 5..90

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D0E10))
            .padding(horizontal = 22.dp)
            .padding(top = 32.dp, bottom = 20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Desk Hub V1 · 联调配置",
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
        Text(
            text = "状态: ${state.phase.name} · muted=${state.muted} · " +
                "reachable=${state.serverReachable} · " +
                "服务${if (state.serviceRunning) "运行中" else "未启动"}",
            fontSize = 11.sp,
            color = Color(0xFF8B8F98),
        )
        if (state.lastEvent.isNotBlank()) {
            Text(
                text = "最近事件: ${state.lastEvent}",
                fontSize = 11.sp,
                color = Color(0xFF6E737D),
            )
        }
        if (state.lastError.isNotBlank()) {
            Text(
                text = "错误: ${state.lastError}",
                fontSize = 11.sp,
                color = Color(0xFFFF6B6B),
            )
        }

        OutlinedTextField(
            value = host,
            onValueChange = { host = it.trim() },
            label = { Text("电脑局域网 IP（如 192.168.1.20）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            value = port,
            onValueChange = { value -> port = value.filter { it.isDigit() } },
            label = { Text("端口（默认 8787）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = deviceId,
            onValueChange = { deviceId = it },
            label = { Text("设备 ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = awaySec,
            onValueChange = { value -> awaySec = value.filter { it.isDigit() } },
            label = { Text("离开判定秒数（测试 30–60，正式 300）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )

        OutlinedTextField(
            value = localLlmUrl,
            onValueChange = { localLlmUrl = it.trim() },
            label = { Text("手机本地模型接口（OpenAI 兼容）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("启用端侧模型分类/派发", color = Color(0xFFD5D7DC), fontSize = 13.sp)
            Switch(checked = localLlmEnabled, onCheckedChange = { localLlmEnabled = it })
        }
        if (localLlmEnabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = localLlmModel,
                    onValueChange = { localLlmModel = it.trim() },
                    label = { Text("模型名（可留空）") },
                    singleLine = true,
                    modifier = Modifier.weight(1.3f),
                )
                OutlinedTextField(
                    value = localLlmTimeout,
                    onValueChange = { value -> localLlmTimeout = value.filter { it.isDigit() } },
                    label = { Text("超时秒") },
                    singleLine = true,
                    modifier = Modifier.weight(0.7f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("手动静音（等价物理遮挡）", color = Color(0xFFD5D7DC), fontSize = 13.sp)
            Switch(checked = manualMuted, onCheckedChange = onManualMuteChange)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = {
                    if (valid && portValue != null && awayValue != null && timeoutValue != null) {
                        onSaveAndClose(
                            host,
                            portValue,
                            deviceId,
                            awayValue,
                            localLlmEnabled,
                            localLlmUrl,
                            localLlmModel,
                            timeoutValue,
                        )
                    }
                },
                enabled = valid,
                modifier = Modifier.weight(1f),
            ) {
                Text("保存并启动")
            }

            OutlinedButton(
                onClick = onStopService,
                modifier = Modifier.weight(1f),
            ) {
                Text("停止服务")
            }
        }

        if (state.serviceRunning) {
            OutlinedButton(
                onClick = onStartService,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("重新启动采集")
            }
        }

        OutlinedButton(
            onClick = onClose,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("返回全黑界面")
        }
    }
}
