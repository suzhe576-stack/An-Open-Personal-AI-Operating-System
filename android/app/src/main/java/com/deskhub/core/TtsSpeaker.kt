package com.deskhub.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 系统 TextToSpeech 封装：
 * - 初始化后优先简体中文，缺失则退回英文（不崩）；
 * - speak() 在播报自然结束或出错/被停止时回调 onDone；
 * - 引擎尚未就绪时最多等待 ~800ms，超时也会回调，避免卡住状态机。
 *
 * 说明：本公开版本使用手机系统自带的 TTS 引擎（如小爱），不包含任何远程合成或第三方音色资产。
 */
class TtsSpeaker(context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    private var pendingCallback: (() -> Unit)? = null
    private val utteranceId = "desk_hub_handoff"

    init {
        val engine = TextToSpeech(context.applicationContext) { status ->
            handleInit(status)
        }
        tts = engine
    }

    private fun handleInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val engine = tts ?: return
        val lang = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }
        engine.setSpeechRate(0.98f)
        engine.setPitch(1.0f)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finishUtterance() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { finishUtterance() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finishUtterance() }
        })
        ready = true
    }

    /** 播报一段文本；结束时（或失败/被停止）在回调 onDone（主线程）。 */
    fun speak(text: String, onDone: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone()
            return
        }
        pendingCallback = onDone
        if (!ready) {
            mainHandler.postDelayed({
                if (ready) doSpeak(clean) else finishUtterance()
            }, 800L)
            return
        }
        doSpeak(clean)
    }

    private fun doSpeak(text: String) {
        val engine = tts
        if (engine == null) {
            finishUtterance()
            return
        }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    /** 立刻停止当前播报。 */
    fun stop() {
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
        ready = false
        pendingCallback = null
    }

    private fun finishUtterance() {
        val cb = pendingCallback
        pendingCallback = null
        if (cb != null) {
            mainHandler.post(cb)
        }
    }
}
