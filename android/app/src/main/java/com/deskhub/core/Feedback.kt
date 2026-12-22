package com.deskhub.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import com.deskhub.MainActivity

/**
 * 手机端提醒：
 * - 失败：震动（短-短-长）+ 红色呼吸条 + 语音明确播报「没完成」
 * - 需要选择（brief）：轻震 + 高优先级通知栏 + 语音播报选项
 *
 * 只在"没做成"或"需要用户决策"时触发，成功结果不震动。
 */
object Feedback {

    private const val BRIEF_CHANNEL = "deskhub_brief"

    /** 失败震动：80ms - 60ms - 80ms - 60ms - 220ms */
    fun vibrateAlert(context: Context) = vibrate(context, longArrayOf(0, 80, 60, 80, 60, 220))

    /** 需求建议到达：轻震两下，提醒用户看手机做选择。 */
    fun vibrateBrief(context: Context) = vibrate(context, longArrayOf(0, 90, 120, 90))

    private fun vibrate(context: Context, pattern: LongArray) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                mgr?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator == null || !vibrator.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        } catch (_: Throwable) {
        }
    }

    /** 把 WorkBuddy 的需求理解与选项推到通知栏，黑屏也能看到并点开选择。 */
    fun notifyBrief(context: Context, text: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        BRIEF_CHANNEL,
                        "需求确认",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply { description = "WorkBuddy 需要你确认或选择执行方案" }
                )
            }
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, BRIEF_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("WorkBuddy 等你选一下")
                .setContentText(text.take(140))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .build()
            nm.notify(20261222, notif)
        } catch (_: Throwable) {
        }
    }

    /** 给失败提醒加一个明确的语音前缀，让用户一听到就知道没做成。 */
    fun alertSpeech(reason: String): String {
        val clean = reason.trim().replace(Regex("\\s+"), " ")
        return if (clean.isEmpty()) {
            "提醒：电脑没有完成这条指令，请到电脑上查看。"
        } else {
            "提醒：电脑没有完成这条指令。$clean"
        }
    }
}
