package com.hnwd.bdplayer

import java.net.URI
import java.util.Locale

/**
 * 视频收集器的纯逻辑层：分享文本 → 平台/视频 ID → 目标路径校验。
 * 不碰 Android / OkHttp / 网络，可在 JVM 单测里直接跑；下载交给转发服务器，这里只做链接识别。
 */
internal object VideoCollectorLogic {
    private const val MAX_SHARE_TEXT_LENGTH = 65_536
    private const val MAX_MEDIA_URL_LENGTH = 16_384

    enum class Platform { BILIBILI, X, DOUYIN, XIAOHONGSHU, WEIBO, TIKTOK, YOUTUBE }

    data class Parsed(
        val platform: Platform,
        val id: String,
        val canonicalUrl: String,
        val apiUrl: String,
        val suggestedName: String,
    )

    /**
     * URL 里的 ID 约定：B 站 BV 号大小写敏感且固定 12 位；aid 为纯数字；
     * X 的状态 ID 为纯数字；抖音长链 ID 为纯数字，短链是一段 code。
     * 用白名单字符而不是 `.*`，否则会把后面的路径/查询串一起吞掉。
     */
    private val BILIBILI_BV = Regex("""BV[0-9A-Za-z]{10}""")
    private val BILIBILI_AV = Regex("""av\d{1,15}""")
    private val BILIBILI_SHORT = Regex("""/[A-Za-z0-9]{4,32}""")
    private val X_STATUS = Regex("""^/(?:[A-Za-z0-9_]+|i/web)/status/(\d{5,25})(?:/|$)""")
    private val DOUYIN_VIDEO = Regex("""/video/(\d{8,25})""")
    private val DOUYIN_SHARE_VIDEO = Regex("""/share/video/(\d{8,25})""")
    private val DOUYIN_SHORT = Regex("""v\.douyin\.com/([A-Za-z0-9_-]{4,40})""")
    private val XHS_NOTE = Regex("""/(?:explore|discovery/item)/([0-9a-fA-F]{16,32})""")
    private val XHS_SHORT = Regex("""/(?:(?:o|a|m)/)?([A-Za-z0-9_-]{4,40})""")
    private val YOUTUBE_ID = Regex("""[A-Za-z0-9_-]{11}""")
    private val YOUTUBE_VIDEO = Regex("""/(?:shorts|live|embed)/([A-Za-z0-9_-]{11})""")

    private val WEIBO_POST = Regex("""/(?:[0-9]{4,20}|status|detail)/([A-Za-z0-9]{5,25})""")
    private val WEIBO_VIDEO = Regex("""/tv/show/(1034:[0-9]{5,25})""")
    private val TIKTOK_VIDEO = Regex("""/(?:@[A-Za-z0-9_.-]+/video|embed)/([0-9]{8,25})""")
    private val TIKTOK_SHORT = Regex("""/(?:t/)?([A-Za-z0-9]{4,24})""")

    private fun parsedOrNull(platform: Platform, id: String, canonical: String, name: String): Parsed =
        Parsed(platform, id, canonical, canonical, name)

    /**
     * 从分享文本里抽取第一个可识别的视频链接。分享语里常同时含短链、表情与中文说明，
     * 所以先找出所有 http(s) URL，再逐个按平台规则解析，命中即返回。
     */
    fun parse(text: String): Parsed? {
        val shareText = text.take(MAX_SHARE_TEXT_LENGTH)
        val urls = Regex("""https?://[^\s<>"'（）【】，。；！、]+""", RegexOption.IGNORE_CASE).findAll(shareText)
        for (match in urls) {
            if (text.length > shareText.length && match.range.last == shareText.lastIndex) continue
            val clean = match.value.trimEnd(',', '.', ';', '!', ')', ']', '》', '」', '』')
            if (clean.length > MAX_MEDIA_URL_LENGTH) continue
            val uri = runCatching { URI(clean) }.getOrNull() ?: continue
            if (uri.rawUserInfo != null || uri.port != -1) continue
            val host = uri.host?.lowercase(Locale.US) ?: continue
            val path = uri.rawPath.orEmpty().trimEnd('/')
            when (host) {
                "bilibili.com", "www.bilibili.com", "m.bilibili.com", "b23.tv" -> {
                    val id = if (host == "b23.tv") path.removePrefix("/")
                        else path.takeIf { it.startsWith("/video/") }?.removePrefix("/video/") ?: continue
                    if (BILIBILI_BV.matches(id) || BILIBILI_AV.matches(id)) {
                        val page = uri.rawQuery.orEmpty().split('&')
                            .singleOrNull { it.startsWith("p=") }
                            ?.substringAfter('=')?.toIntOrNull()?.takeIf { it > 0 }
                        val query = page?.let { "?p=$it" }.orEmpty()
                        return parsedOrNull(Platform.BILIBILI, id, "https://www.bilibili.com/video/$id/$query", "B站-$id")
                    }
                    if (host == "b23.tv" && BILIBILI_SHORT.matches(path)) {
                        return parsedOrNull(Platform.BILIBILI, id, "https://b23.tv/$id", "B站-$id")
                    }
                }
                "x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com" -> {
                    X_STATUS.find(path)?.let { status ->
                        val id = status.groupValues[1]
                        return parsedOrNull(Platform.X, id, "https://x.com/i/status/$id", "X-$id")
                    }
                }
                "weibo.com", "www.weibo.com", "m.weibo.cn" -> {
                    val id = (WEIBO_POST.matchEntire(path) ?: WEIBO_VIDEO.matchEntire(path))?.groupValues?.get(1)
                        ?: continue
                    return parsedOrNull(Platform.WEIBO, id, "https://$host$path", "微博-$id")
                }
                "tiktok.com", "www.tiktok.com", "vm.tiktok.com", "vt.tiktok.com" -> {
                    val shortHost = host == "vm.tiktok.com" || host == "vt.tiktok.com"
                    val short = if (shortHost || path.startsWith("/t/")) TIKTOK_SHORT.matchEntire(path) else null
                    val id = (short ?: if (!shortHost) TIKTOK_VIDEO.matchEntire(path) else null)?.groupValues?.get(1)
                        ?: continue
                    val canonicalHost = if (shortHost) host else "www.tiktok.com"
                    return parsedOrNull(Platform.TIKTOK, id, "https://$canonicalHost$path/", "TikTok-$id")
                }
                "xiaohongshu.com", "www.xiaohongshu.com", "m.xiaohongshu.com", "xhslink.com", "xhslink.cn" -> {
                    val shortHost = host == "xhslink.com" || host == "xhslink.cn"
                    val id = (if (shortHost) XHS_SHORT else XHS_NOTE).matchEntire(path)?.groupValues?.get(1) ?: continue
                    val canonicalHost = if (shortHost) host else "www.xiaohongshu.com"
                    val canonicalPath = if (shortHost) path else path.substringBeforeLast('/') + "/" + id.lowercase(Locale.ROOT)
                    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
                    val canonicalUrl = "https://$canonicalHost$canonicalPath$query"
                    if (canonicalUrl.length > MAX_MEDIA_URL_LENGTH) continue
                    return parsedOrNull(Platform.XIAOHONGSHU, id, canonicalUrl, "小红书-${id.take(12)}")
                }
                "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtube-nocookie.com" -> {
                    val id = when {
                        host == "youtu.be" -> path.removePrefix("/")
                        path == "/watch" && host != "www.youtube-nocookie.com" -> uri.rawQuery.orEmpty().split('&')
                            .singleOrNull { it.startsWith("v=") }?.substringAfter('=')
                        else -> YOUTUBE_VIDEO.matchEntire(path)?.groupValues?.get(1)
                    }?.takeIf(YOUTUBE_ID::matches) ?: continue
                    return parsedOrNull(Platform.YOUTUBE, id, "https://www.youtube.com/watch?v=$id", "YouTube-$id")
                }
                "douyin.com", "www.douyin.com", "v.douyin.com" -> {
                    if (host == "douyin.com" || host == "www.douyin.com") {
                        val id = DOUYIN_VIDEO.matchEntire(path.trimEnd('/'))?.groupValues?.get(1)
                            ?: if (path.trimEnd('/') == "/jingxuan") {
                                uri.rawQuery.orEmpty().split('&').filter { it.substringBefore('=') == "modal_id" }
                                    .singleOrNull()?.substringAfter('=', "")?.takeIf { it.matches(Regex("[0-9]{8,25}")) }
                            } else null
                        if (id != null) return parsedOrNull(Platform.DOUYIN, id, "https://www.douyin.com/video/$id", "抖音-$id")
                    } else if (host == "v.douyin.com") {
                        val id = DOUYIN_SHORT.matchEntire("v.douyin.com${path.trimEnd('/')}")?.groupValues?.get(1)
                        if (id != null) return parsedOrNull(Platform.DOUYIN, id, "https://v.douyin.com/$id/", "抖音-$id")
                    }
                }
                "www.iesdouyin.com" -> {
                    val id = DOUYIN_SHARE_VIDEO.matchEntire(path.trimEnd('/'))?.groupValues?.get(1) ?: continue
                    return parsedOrNull(Platform.DOUYIN, id, "https://www.douyin.com/video/$id", "抖音-$id")
                }
            }
        }
        return null
    }

    /**
     * 子目录是一层目录名（选择器逐层下钻，不允许一次填多级路径）。
     * 空表示直接存默认根；拒绝绝对路径、`..` 跳转与网盘不支持的字符。
     */
    fun collectorSubDirValid(subDir: String): Boolean {
        if (subDir.isEmpty()) return true
        if (subDir.startsWith('/') || subDir.startsWith('\\')) return false
        if (subDir.split('/', '\\').any { it == ".." }) return false
        return diskNameError(subDir) == null
    }

    /** 从网盘返回的完整路径推导相对路径，拒绝无关目录与越界路径。 */
    fun collectorRelativeDir(rootDir: String, selectedDir: String): String? {
        val root = rootDir.trimEnd('/').ifBlank { "/" }
        val selected = selectedDir.trimEnd('/').ifBlank { "/" }
        if (root == selected) return ""
        val prefix = root.trimEnd('/') + "/"
        if (!selected.startsWith(prefix)) return null
        return selected.removePrefix(prefix).takeIf(::validRelativeDir)
    }

    private fun validRelativeDir(path: String): Boolean =
        path.split('/').all { it.isNotEmpty() && collectorSubDirValid(it) }

    fun collectorBaiduDir(rootDir: String, subDir: String): String {
        val root = rootDir.trimEnd('/').ifBlank { "/" }
        if (subDir.isEmpty() || !validRelativeDir(subDir)) return root
        return "${root.trimEnd('/')}/$subDir"
    }

    /** 平台显示名，用于剪贴板提示这类只给用户看的一句话。 */
    fun platformLabel(platform: Platform): String = when (platform) {
        Platform.BILIBILI -> "B站"
        Platform.X -> "X"
        Platform.DOUYIN -> "抖音"
        Platform.XIAOHONGSHU -> "小红书"
        Platform.WEIBO -> "微博"
        Platform.TIKTOK -> "TikTok"
        Platform.YOUTUBE -> "YouTube"
    }

    fun collectorOutputPrefix(platform: String): String = when (platform) {
        "BILIBILI" -> "B站-"
        "X" -> "X-"
        "DOUYIN" -> "抖音-"
        "XIAOHONGSHU" -> "小红书-"
        "WEIBO" -> "微博-"
        "TIKTOK" -> "TikTok-"
        "YOUTUBE" -> "YouTube-"
        else -> "视频-"
    }

    fun collectorDownloadedName(custom: String?, fileName: String, platform: String, url: String): String {
        val title = fileName.substringBeforeLast('.').removePrefix(collectorOutputPrefix(platform)).trim()
        val fallback = parse(url)?.suggestedName ?: "分享视频"
        return collectorFileName(custom, title.takeUnless { it.isBlank() || it.equals("NA", ignoreCase = true) } ?: fallback)
    }

    /** 自定义名可带扩展名；引擎标题已经去掉扩展名，保留标题中的句点。 */
    fun collectorFileName(custom: String?, title: String?): String {
        val customName = custom?.trim()?.takeIf(String::isNotBlank)
            ?.let { it.substringBeforeLast('.').ifBlank { it } }
        // 用户自己起的名字只做非法字符处理，不删话题/URL——那是他的表达。
        if (customName != null) return DownloadLogic.safeName(customName).take(60)
        val raw = title?.takeIf(String::isNotBlank) ?: return "视频"
        // 平台标题交给统一清洗：去掉话题、URL、尾部 ID 和平台前缀。
        return ShareNameLogic.shareBaseName(raw, stripPlatformPrefix = false).ifBlank { "视频" }
    }
}
