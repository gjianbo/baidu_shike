package com.hnwd.bdplayer

/**
 * 课程列表的展示名清洗：只改显示，不改 PanEntry.name / 实际文件名。
 *
 * 群组文件名常带 `.mp4`、尾部 `[7700206785436732699]` 这类消息/文件 ID，
 * 直接铺在列表里非常吵；去掉这两类噪声，标题本身（含话题标签、URL）保持原样。
 */
private val MEDIA_SUFFIX = Regex(
    "\\.(mp4|mkv|mov|avi|flv|wmv|webm|m4v|ts|mp3|m4a|aac|wav|flac|ogg)$",
    RegexOption.IGNORE_CASE,
)

/** 只去掉纯数字的长 ID，`[BV1DHsj6bEXT_p1]` 这种有语义的括号保留。 */
private val TRAILING_NUMERIC_ID = Regex("\\s*\\[\\d{6,}]\\s*$")

private val WHITESPACE = Regex("\\s+")

internal fun courseDisplayName(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    var name = trimmed.replace(MEDIA_SUFFIX, "")
    name = name.replace(TRAILING_NUMERIC_ID, "")
    name = name.replace(WHITESPACE, " ").trim()
    // 极端情况：文件名本身只有一个数字 ID，清完会空；这时退回原名，别让行变成空白。
    return name.ifEmpty { trimmed }
}
