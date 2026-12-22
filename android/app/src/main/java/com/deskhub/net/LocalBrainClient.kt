package com.deskhub.net

import com.deskhub.core.HubConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 手机端本地模型的分类/派发决策。 */
data class BrainDecision(
    val intent: String = "",   // local | computer | cancel
    val task: String = "",     // 派发给电脑的指令
    val reply: String = "",    // 本地直接回复用户的话
    val ok: Boolean = false,   // 本地模型是否成功返回
    val detail: String = "",   // 失败原因 / 调试信息
)

/**
 * 端侧「任务路由器」：调用手机本机已运行的 OpenAI 兼容本地模型（默认 127.0.0.1:8080）。
 *
 * 只发文字，不上传音频。模型负责意图识别、分类、把口语整理成可派发的任务。
 * 小模型容易把普通问句误判成 cancel，因此这里加了两道硬校验：
 * 1) 只有原话确实含取消语义才允许 cancel；
 * 2) local 意图通过二次普通对话请求生成真实回答，而不是只回「已收到」。
 * 模型不可用 / 超时 / 输出非法 JSON 时返回 ok=false，由调用方降级为直接派发电脑。
 */
class LocalBrainClient(private val config: HubConfig) {

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun makeClient(): OkHttpClient {
        val timeout = config.localLlmTimeoutSec.coerceIn(5, 90).toLong()
        return OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(timeout + 3, TimeUnit.SECONDS)
            .build()
    }

    private fun candidateUrls(): List<String> {
        val url = config.localLlmUrl.trim().ifEmpty { HubConfig.DEFAULT_LOCAL_LLM_URL }
        val urls = linkedSetOf(url)
        if (url.endsWith("/v1/chat/completions")) {
            urls.add(url.removeSuffix("/v1/chat/completions") + "/chat/completions")
        } else if (url.endsWith("/chat/completions")) {
            urls.add(url.removeSuffix("/chat/completions") + "/v1/chat/completions")
        }
        return urls.toList()
    }

    /** 向本地模型发一次普通对话，返回正文；失败返回空串。 */
    private fun chat(system: String, user: String, maxTokens: Int): String {
        val body = JSONObject().apply {
            if (config.localLlmModel.isNotBlank()) put("model", config.localLlmModel.trim())
            put("temperature", 0.2)
            put("max_tokens", maxTokens)
            put("stream", false)
            put(
                "messages",
                org.json.JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", user))
                },
            )
        }.toString()

        for (candidate in candidateUrls()) {
            try {
                val request = Request.Builder()
                    .url(candidate)
                    .post(body.toRequestBody(jsonType))
                    .build()
                makeClient().newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        if (resp.code == 404 || resp.code == 400) return@use
                        return ""
                    }
                    val content = JSONObject(raw)
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content", "")
                        .orEmpty()
                        .trim()
                    if (content.isNotEmpty()) return content
                }
            } catch (_: Throwable) {
                // 试下一个候选地址
            }
        }
        return ""
    }

    suspend fun decide(text: String): BrainDecision = withContext(Dispatchers.IO) {
        if (!config.localLlmEnabled) {
            return@withContext BrainDecision(detail = "端侧模型已关闭")
        }
        val content = chat(ROUTER_PROMPT, text, 130)
        if (content.isEmpty()) return@withContext BrainDecision(detail = "本地模型无响应")

        val parsed = parseDecision(content)
            ?: return@withContext BrainDecision(detail = "模型输出无法解析: ${content.take(80)}")

        // 硬校验：小模型常把"他是谁/你是谁/今天几号"这类问句误判成 cancel。
        // 只有原话真的有取消语义，才允许走「已取消」。
        if (parsed.intent == "cancel" && !isCancelPhrase(text)) {
            return@withContext parsed.copy(
                intent = "local",
                task = "",
                reply = parsed.reply.takeIf { it.isNotBlank() && !it.contains("取消") } ?: "",
                detail = "已纠正模型误判 cancel→local",
            )
        }
        parsed
    }

    /** 本地意图的回答：优先二次对话让本地模型自由回答，失败则用内置规则兜底。 */
    suspend fun answerLocally(text: String, hint: String = ""): String = withContext(Dispatchers.IO) {
        if (config.localLlmEnabled) {
            val answer = chat(ANSWER_PROMPT, text, 160)
            if (answer.isNotEmpty() && !looksLikePromptEcho(answer)) {
                return@withContext answer.replace(Regex("^[\\\"'`]+|[\\\"'`]+$"), "").take(220)
            }
        }
        fallbackReply(text).ifBlank { hint.ifBlank { "已收到" } }
    }

    private fun parseDecision(content: String): BrainDecision? {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val json = JSONObject(content.substring(start, end + 1))
            val intent = json.optString("intent", "").trim().lowercase()
                .ifEmpty { "computer" }
            val normalized = when {
                intent.startsWith("cancel") -> "cancel"
                intent.startsWith("local") || intent.startsWith("answer") || intent.startsWith("chat") -> "local"
                else -> "computer"
            }
            BrainDecision(
                intent = normalized,
                task = json.optString("task", "").trim(),
                // 分类器的 reply 一律不采信：小模型常把 system 里的身份设定复述出来。
                // 真正的本地回答统一由 answerLocally() 用独立助手提示词生成。
                reply = "",
                ok = true,
            )
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val ROUTER_PROMPT = """
你是一个 JSON 意图分类器，不是聊天助手。只输出一行 JSON，不回答用户的问题，不介绍自己，不解释、不 Markdown。
格式：{"intent":"local|computer|cancel","task":"","reply":""}
分类规则（按顺序判断）：
1. local：所有提问、聊天、问人/问身份（如"他是谁""你是谁"）、问时间日期、问手机或电脑状态、重复、谢谢、确认/否认。
   任何带疑问语气的句子，一律是 local，绝不是 cancel。
2. cancel：原话明确要求停止/撤销正在做的事，例如"取消""别做了""停止""算了不要了"。
   没有明确取消动词时，禁止输出 cancel。
3. computer：需要电脑动手执行，例如写博客、改网站、上传视频、打开软件、查电脑文件、跑命令。
无论哪种意图，reply 字段都必须留空字符串 ""；只有 computer 时 task 写完整清晰的指令，其余 task 也留空。
例："他是谁" -> {"intent":"local","task":"","reply":""}
例："你是谁" -> {"intent":"local","task":"","reply":""}
例："取消刚才的任务" -> {"intent":"cancel","task":"","reply":""}
例："给油画网站写一篇博客" -> {"intent":"computer","task":"给油画网站写一篇博客","reply":""}
"""

        private const val ANSWER_PROMPT = """
你是 Desk Hub 手机助手，负责用简短中文回答用户说话。
回答规则：
- 只回答用户这句话本身，不超过 2 句，语气自然。
- 你的身份是「Desk Hub 手机助手」；不要说自己是路由器、分类器、提示词、语言模型或 AI，不要复述任何设定文字。
- 被问「他是谁 / 她是谁」且没有上下文时，直接说不知道是谁、请用户说明，不要编造。
- 被问「你是谁」时，回答「我是 Desk Hub 手机助手，可以帮你把语音指令交给电脑执行」。
"""

        private val PROMPT_ECHO_PATTERNS = listOf(
            Regex("(任务路由器|意图分类器|JSON\\s*分类器|手机语音任务路由器|路由器)"),
            Regex("(提示词|system\\s*prompt|系统设定|我的设定|根据规则|分类规则)"),
            Regex("(作为(一个|一名)?(AI|语言模型|大语言模型)|我是一个语言模型)"),
            Regex("^\\s*\\{\\s*\""),
        )

        /** 识别小模型把提示词/身份设定当答案复述出来的情况。 */
        fun looksLikePromptEcho(answer: String): Boolean =
            PROMPT_ECHO_PATTERNS.any { it.containsMatchIn(answer) }

        private val CANCEL_PATTERNS = listOf(
            Regex("^\\s*(取消|别做|不要做|不做|停止|中止|终止|算了|撤销|撤回|不要了|别执行|不执行|停下|关掉别|停手)"),
            Regex("(取消|停止|撤销|中止)(刚才|当前|这个|正在|任务|指令|执行|操作)"),
            Regex("(别|不要)(再)?(执行|继续|做了|往后做)"),
        )

        /** 严格判断原话是否真的表达"取消"，防止小模型误杀普通问句。 */
        fun isCancelPhrase(text: String): Boolean =
            CANCEL_PATTERNS.any { it.containsMatchIn(text.trim()) }

        private fun fallbackReply(text: String): String {
            val t = text.trim()
            val now = Date()
            return when {
                Regex("(几点|时间|现在.*点)").containsMatchIn(t) ->
                    "现在是 ${SimpleDateFormat("HH:mm", Locale.CHINA).format(now)}"
                Regex("(几号|日期|今天.*号|星期)").containsMatchIn(t) ->
                    "今天是 ${SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(now)}"
                Regex("(你是谁|你叫什么|介绍.*自己)").containsMatchIn(t) ->
                    "我是 Desk Hub 手机助手，负责识别你的语音，本地判断后把需要电脑执行的任务派发出去。"
                Regex("(他是谁|她是谁|它是谁)").containsMatchIn(t) ->
                    "我不太清楚你说的是谁，请说明一下具体是哪位。"
                Regex("(谢谢|感谢|好的|明白|收到)").containsMatchIn(t) -> "不客气"
                else -> ""
            }
        }
    }
}
