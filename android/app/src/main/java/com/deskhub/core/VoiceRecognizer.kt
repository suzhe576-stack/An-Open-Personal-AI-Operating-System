package com.deskhub.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 手机端离线中英双语语音识别（sherpa-onnx 流式 zipformer small bilingual，模型在 assets 里）。
 *
 * 用法：
 *   1. init(onReady, onError) 预加载模型（约 1–2 秒，放后台线程）
 *   2. start(onPartial, onDone, onError) 开始聆听：16kHz 单声道 PCM → 流式识别
 *      - 说话停顿约 1.2s 自动端点结束，或调用 stop() 手动结束
 *      - 结束回调 onDone(识别文本)；没听清回调 onError
 *   3. stop() / release()
 *
 * 只做本地识别：音频不落盘、不上传；最终只把识别出的文字发给电脑。
 */
class VoiceRecognizer(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listening = AtomicBoolean(false)

    @Volatile
    private var recognizer: OnlineRecognizer? = null

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var activeStream: OnlineStream? = null

    val isReady: Boolean get() = recognizer != null
    val isListening: Boolean get() = listening.get()

    /** 预加载识别器（幂等，可重复调用）。 */
    fun init(onReady: () -> Unit, onError: (String) -> Unit) {
        if (recognizer != null) {
            mainHandler.post(onReady)
            return
        }
        thread(name = "sherpa-init") {
            try {
                val config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = SAMPLE_RATE,
                        featureDim = 80,
                    ),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = "$MODEL_DIR/encoder-epoch-99-avg-1.int8.onnx",
                            decoder = "$MODEL_DIR/decoder-epoch-99-avg-1.onnx",
                            joiner = "$MODEL_DIR/joiner-epoch-99-avg-1.int8.onnx",
                        ),
                        tokens = "$MODEL_DIR/tokens.txt",
                        numThreads = 2,
                        debug = false,
                        modelType = "zipformer",
                    ),
                    endpointConfig = EndpointConfig(
                        rule1 = EndpointRule(false, 2.0f, 0.0f),   // 静音 2.0s 结束
                        rule2 = EndpointRule(true, 1.2f, 0.0f),    // 说过话后静音 1.2s 结束
                        rule3 = EndpointRule(false, 0.0f, 15.0f),  // 最长 15s
                    ),
                    enableEndpoint = true,
                    decodingMethod = "greedy_search",
                )
                recognizer = OnlineRecognizer(context.assets, config)
                mainHandler.post(onReady)
            } catch (t: Throwable) {
                mainHandler.post { onError("语音模型加载失败: ${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    /** 开始聆听。结束后（自动端点或 stop()）回调 onDone / onError（主线程）。 */
    fun start(
        onPartial: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val rec = recognizer
        if (rec == null) {
            onError("语音模型尚未就绪")
            return
        }
        if (!listening.compareAndSet(false, true)) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            listening.set(false)
            onError("缺少麦克风权限")
            return
        }

        worker = thread(name = "sherpa-listen") {
            var audioRecord: AudioRecord? = null
            var stream: OnlineStream? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                val bufSize = maxOf(minBuf * 2, SAMPLE_RATE) // 至少 1 秒缓冲
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    listening.set(false)
                    mainHandler.post { onError("麦克风初始化失败") }
                    return@thread
                }
                audioRecord.startRecording()
                stream = rec.createStream()
                activeStream = stream

                val shortBuf = ShortArray(1600) // 100ms @16kHz
                val startMs = System.currentTimeMillis()
                var lastPartial = ""
                var finalText = ""

                while (listening.get()) {
                    val n = audioRecord.read(shortBuf, 0, shortBuf.size)
                    if (n <= 0) continue
                    val samples = FloatArray(n) { shortBuf[it] / 32768f }
                    stream.acceptWaveform(samples, SAMPLE_RATE)
                    while (rec.isReady(stream)) rec.decode(stream)

                    val text = rec.getResult(stream).text.trim()
                    if (text != lastPartial) {
                        lastPartial = text
                        mainHandler.post { onPartial(text) }
                    }
                    if (rec.isEndpoint(stream)) {
                        if (text.isNotEmpty()) {
                            finalText = text
                            break
                        }
                        rec.reset(stream)
                    }
                    if (System.currentTimeMillis() - startMs > MAX_LISTEN_MS) {
                        finalText = text
                        break
                    }
                }

                if (finalText.isEmpty() && listening.get()) {
                    // 手动 stop()：再取一次当前结果
                    while (rec.isReady(stream)) rec.decode(stream)
                    finalText = rec.getResult(stream).text.trim()
                }
                listening.set(false)
                if (finalText.isNotEmpty()) {
                    mainHandler.post { onDone(finalText) }
                } else {
                    mainHandler.post { onError("没有听清，请再说一次") }
                }
            } catch (t: Throwable) {
                listening.set(false)
                mainHandler.post { onError("语音识别出错: ${t.message ?: t.javaClass.simpleName}") }
            } finally {
                activeStream = null
                try {
                    audioRecord?.stop()
                } catch (_: Throwable) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Throwable) {
                }
                try {
                    stream?.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** 手动停止（已说的话会按当前识别结果回调 onDone）。 */
    fun stop() {
        listening.set(false)
    }

    fun release() {
        listening.set(false)
        try {
            recognizer?.release()
        } catch (_: Throwable) {
        }
        recognizer = null
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val MAX_LISTEN_MS = 15_000L
        private const val MODEL_DIR = "sherpa-onnx-streaming-zipformer-small-bilingual-zh-en"
    }
}
