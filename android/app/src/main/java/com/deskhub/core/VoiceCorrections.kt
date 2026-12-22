package com.deskhub.core

/**
 * 语音识别后的"关键词谐音纠正"层。
 *
 * 即使双语模型偶尔把自造词听成中文谐音，也能在发给电脑前还原成正确单词，
 * 提升 "打开 workbuddy / 做一下 blog / 用 openclaw" 这类指令的命中率。
 */
object VoiceCorrections {

    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("(?i)(work\\s*buddy|workbuddy|沃克巴迪|沃克八迪|沃克巴地|沃克八弟|我可巴迪|我克巴迪|握克巴迪)") to "WorkBuddy",
        Regex("(?i)(open\\s*claw|openclaw|欧朋克劳|奥彭克劳|欧盆克劳|open\\s*克劳)") to "openclaw",
        Regex("(?i)(blogs?|不老格|布洛格|博客)") to "blog",
        Regex("(?i)(douyin|抖音|抖印|抖因)") to "抖音",
        Regex("(带或|带火|代货|代或|带伙)") to "带货",
        Regex("(七星库|七行裤|骑行库|七型裤|七型库|骑型裤|七星裤|骑形裤)") to "骑行裤",
        Regex("(?i)(paypal|贝宝|佩帕尔)") to "PayPal",
        Regex("(?i)(crab\\s*art|螃蟹画廊| Crab Art Gallery)") to "Crab Art Gallery",
    )

    fun normalize(raw: String): String {
        var text = raw.trim()
        for ((pattern, replacement) in RULES) {
            text = pattern.replace(text, replacement)
        }
        return text.replace(Regex("\\s+"), " ").trim()
    }
}
