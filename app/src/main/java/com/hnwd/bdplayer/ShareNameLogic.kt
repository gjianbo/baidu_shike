package com.hnwd.bdplayer

import java.util.Locale

/**
 * 分享/下载文件名的清洗规则：只处理展示名和**新下载**的落盘名，
 * 不改已有文件，也不在分享时重命名用户的 Downloads 文件。
 *
 * 处理顺序（与单测一致）：
 * 拆扩展名 → 删 URL → 删话题/提及 → 删尾部 ID → 删平台前缀 →
 * 折叠空白/分隔符 → 去非法字符 → 截断 → 空名兜底。
 */
internal object ShareNameLogic {

    /** 中文标题的截断长度；英文按最后一个空格回退，避免截在单词中间。 */
    const val MAX_BASE = 40

    private const val FALLBACK = "分享视频"

    private val KNOWN_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "avi", "flv", "wmv", "webm", "m4v", "ts",
        "mp3", "m4a", "aac", "wav", "flac", "ogg",
        "jpg", "jpeg", "png", "webp", "gif",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md",
        "zip", "rar", "7z",
    )

    private val EXTENSION = Regex("""\.([A-Za-z0-9]{1,8})$""")
    private val URL = Regex("""(?i)\b(?:https?://|www\.)\S+""")
    // 前面是 ASCII 字母/数字时不删，保护 C# 这类标题；中文紧贴的 #话题 仍会删。
    private val HASHTAG = Regex("""(?<![A-Za-z0-9])#[\p{L}\p{N}_-]+""")
    private val MENTION = Regex("""(?<![A-Za-z0-9])@[\p{L}\p{N}_.-]+""")
    private val TRAILING_ID = Regex("""\s*[\[\(（【]\s*[A-Za-z0-9_-]{6,}\s*[\]\)）】]\s*$""")
    private val PLATFORM_PREFIX = Regex(
        """^(?:抖音|快手|小红书|视频号|哔哩哔哩|B站|YouTube)\s*[-_|:：]\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val ILLEGAL = Regex("""[/\\:*?"<>|\p{Cntrl}]""")
    private val MULTI_SPACE = Regex("""\s{2,}""")
    private val EDGE_TRIM = charArrayOf(
        ' ', '-', '_', '|', '·', ',', '，', '.', '。', ':', '：', ';', '；',
    )

    data class Cleaned(val base: String, val extension: String, val truncated: Boolean)

    fun clean(raw: String, stripPlatformPrefix: Boolean = true): Cleaned {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Cleaned(FALLBACK, "", false)

        val match = EXTENSION.find(trimmed)
        val extension = match?.groupValues?.get(1)?.lowercase(Locale.US)
            ?.takeIf { it in KNOWN_EXTENSIONS }.orEmpty()
        var base = if (extension.isEmpty()) trimmed else trimmed.substring(0, match!!.range.first)

        // 尾部 ID 可能叠了多个（标题 + 平台 id），循环几次全部去掉。
        repeat(3) { base = base.replace(TRAILING_ID, "") }
        base = base.replace(URL, " ")
        base = base.replace(HASHTAG, " ")
        base = base.replace(MENTION, " ")
        // 分享名去掉「抖音 -」这类前缀；分享下载的落盘名要保留「B站-」作为来源标识。
        if (stripPlatformPrefix) base = base.replace(PLATFORM_PREFIX, "")
        base = base.replace(ILLEGAL, "_")
        base = base.replace(MULTI_SPACE, " ")
        base = base.replace(Regex("""\s*([|·])\s*"""), " $1 ")
        base = base.replace(Regex("""\s{2,}"""), " ")
        base = base.trim(*EDGE_TRIM)
        if (base.isEmpty()) return Cleaned(FALLBACK, extension, false)

        val (truncatedBase, truncated) = truncate(base)
        return Cleaned(truncatedBase, extension, truncated)
    }

    /** 只要清洗后的主体，扩展名由调用方自己拼。 */
    fun shareBaseName(raw: String, stripPlatformPrefix: Boolean = true): String =
        clean(raw, stripPlatformPrefix).base

    /** 落盘/分享用的完整文件名（保留扩展名）。 */
    fun shareFileName(raw: String): String = clean(raw).let {
        if (it.extension.isEmpty()) it.base else "${it.base}.${it.extension}"
    }

    /** 列表展示用：不带扩展名，截断时补 `…`。 */
    fun shareDisplayName(raw: String): String = clean(raw).let {
        if (it.truncated) "${it.base}…" else it.base
    }

    private fun truncate(text: String): Pair<String, Boolean> {
        if (text.length <= MAX_BASE) return text to false
        val cut = text.take(MAX_BASE)
        val space = cut.lastIndexOf(' ')
        val base = if (space >= MAX_BASE * 2 / 3) cut.substring(0, space) else cut
        val cleaned = base.trim(*EDGE_TRIM).ifEmpty { cut.trim(*EDGE_TRIM) }
        return cleaned to true
    }
}
