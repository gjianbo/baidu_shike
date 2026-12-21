@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hnwd.bdplayer

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import java.net.HttpURLConnection
import java.net.URL
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import androidx.core.net.toUri

internal data class QuarkFile(
    val id: String,
    val name: String,
    val directory: Boolean,
    val size: Long = 0,
    /** 更新时间（毫秒），取 l_updated_at 退化到 l_created_at；用于「最新更新」客户端排序。 */
    val mtime: Long = 0,
    /** 看图大图预签名地址（免 Cookie，约 3h）；为空时回落原文件下载。 */
    val previewUrl: String = "",
)
internal data class QuarkPlayback(val uri: Uri, val hls: Boolean) {
    fun mediaSource(context: Context, item: MediaItem): MediaSource {
        val http = OkHttpDataSource.Factory(QuarkPersonalDrive.fileClient)
            .setUserAgent(WebSettings.getDefaultUserAgent(context))
            .setDefaultRequestProperties(mapOf("Referer" to QuarkPersonalDrive.HOME))
        val media = item.buildUpon().setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else null).build()
        return DefaultMediaSourceFactory(http).createMediaSource(media)
    }

}
internal class QuarkLoginRequired : Exception("请登录夸克网盘后重试")
internal class QuarkMutationPending : Exception("网盘仍在处理，请稍后刷新确认结果")
internal class QuarkApiError(val code: Int, message: String) : IllegalStateException(message)

internal class QuarkPersonalDrive private constructor(
    private val cookie: String, private val userAgent: String?, private val transfer: Boolean = false,
) :
    PersonalDriveProtocol<QuarkFile, QuarkFile> {

    private var transferCookie = cookie

    val sessionKey: String by lazy {
        // __puus may be issued or refreshed by a read. Prefer the login credential when available.
        val login = cookie.split(';').asSequence().map(String::trim)
            .firstOrNull { it.startsWith("__pus=") && it.substringAfter('=').isNotBlank() }
        checkNotNull(TransferSession.quarkSessionId(login ?: cookie))
    }

    companion object {
        const val HOME = "https://pan.quark.cn/"
        const val ROOT = "0"
        private const val API = "https://drive-pc.quark.cn/1/clouddrive"

        // UC 账号登录成功后才会种到 .quark.cn 域的会话标记。
        // 匿名访问也会带 ctoken / b-user-id / _UP_* 等 Cookie，不能用「Cookie 非空」判断已登录。
        private val SESSION_COOKIES = setOf("__pus", "__puus")

        /** API 响应里下发的最新 __puus；WebView CookieManager 的域解析不稳定时作为保底。 */
        @Volatile
        private var latestPuus: String? = null

        /**
         * 媒体直链请求用的完整会话 Cookie：以 CookieManager 为准，若其中缺 __puus
         * 则补上 [latestPuus]。夸克 CDN 只认 __puus，缺了播放/下载直链一律 412。
         */
        fun mediaCookie(url: String): String? {
            val fromManager = runCatching { CookieManager.getInstance().getCookie(url) }
                .getOrNull().orEmpty()
            val puus = latestPuus
            return when {
                puus.isNullOrBlank() -> fromManager.takeIf { it.isNotBlank() }
                fromManager.contains("__puus=") -> fromManager
                else -> listOfNotNull(fromManager.takeIf { it.isNotBlank() }, "__puus=$puus")
                    .joinToString("; ").takeIf { it.isNotBlank() }
            }
        }

        val fileClient = OkHttpClient.Builder()
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                val url = request.url.toString()
                val next = request.newBuilder().removeHeader("Cookie")
                // 按实际请求地址读取会话，跨域重定向不转发夸克 Cookie。
                if (isMediaUri(url.toUri())) {
                    mediaCookie(url)?.let { next.header("Cookie", it) }
                }
                chain.proceed(next.build())
            }
            .build()

        fun fileRequest(uri: Uri, userAgent: String): Request {
            require(isMediaUri(uri))
            return Request.Builder().url(uri.toString())
                .header("User-Agent", userAgent)
                .header("Referer", HOME)
                .build()
        }

        fun isMediaUri(uri: Uri): Boolean =
            uri.scheme == "https" && uri.host.orEmpty().endsWith(".quark.cn", ignoreCase = true) &&
                uri.userInfo == null

        fun hasLoginCookie(cookie: String?): Boolean {
            if (cookie.isNullOrBlank()) return false
            return cookie.split(';').any { part ->
                val name = part.substringBefore('=').trim()
                val value = part.substringAfter('=', "").trim()
                name in SESSION_COOKIES && value.isNotEmpty()
            }
        }

        /**
         * 夸克在 API 响应里下发 __puus（Domain=quark.cn），播放/下载直链的 CDN 鉴权只认它：
         * 缺了 __puus 时直链一律 412 Precondition Failed。HttpURLConnection 不会把 Set-Cookie
         * 写回 WebView CookieManager，这里显式回流，让 [fileClient] 拦截器与系统下载器
         * 都能取到最新会话（__pus 只是登录标记，单独带仍会 412）。
         */
        private fun syncSessionCookies(connection: HttpURLConnection) {
            val lines = connection.headerFields.entries
                .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }?.value.orEmpty()
            val manager = CookieManager.getInstance()
            var changed = false
            lines.forEach { line ->
                val pair = line.substringBefore(';')
                val name = pair.substringBefore('=').trim()
                if (name !in SESSION_COOKIES) return@forEach
                val value = pair.substringAfter('=', "").trim()
                if (name == "__puus" && value.isNotEmpty()) latestPuus = value
                val normalized = if (line.contains("Domain=", ignoreCase = true)) line
                    else "$line; Domain=quark.cn; Path=/"
                // 后台线程调用 WebView CookieManager；失败也不影响取址，latestPuus 仍会兜底。
                runCatching { manager.setCookie(HOME, normalized) }
                changed = true
            }
            if (changed) runCatching { manager.flush() }
        }

        fun forTransfer(session: TransferSession, userAgent: String): QuarkPersonalDrive {
            require(session.provider == SourceProvider.QUARK)
            return QuarkPersonalDrive(session.cookie, userAgent, transfer = true)
        }

        fun openSession(userAgent: String? = null): QuarkPersonalDrive? =
            CookieManager.getInstance().getCookie("$API/file/sort")
                ?.takeIf { hasLoginCookie(it) }?.let { QuarkPersonalDrive(it, userAgent) }
    }

    override fun list(directory: String, page: Int, size: Int) =
        // `_t` 时间戳用于穿透缓存：file/sort 的 URL 原本是固定的（只有 pdir_fid），
        // 新建/移动/删除后立刻重读，服务端或 CDN 会直接把上一份列表返回，
        // 表现就是「提示成功但列表没变，手动刷新才出来」。
        read("file/sort", page, size, "pdir_fid" to directory, "fetch_all_file" to "1",
            "_fetch_sub_dirs" to "0", "_t" to System.currentTimeMillis().toString())

    override fun search(keyword: String, page: Int, size: Int) =
        read("file/search", page, size, "q" to keyword, "_is_hl" to "0")

    fun imagePreviewUrl(fileId: String, name: String): String =
        execute(search(name, page = 1, size = 50)).items
            .firstOrNull { it.id == fileId && !it.directory }?.previewUrl.orEmpty()

    private fun read(path: String, page: Int, size: Int, vararg query: Pair<String, String>): DriveRead<QuarkFile> {
        return DriveRead(url(path, "_page" to "$page", "_size" to "$size", "_fetch_total" to "1",
            "_sort" to "file_type:asc,file_name:asc", *query)) { json ->
            val data = json.getJSONObject("data")
            val list = data.getJSONArray("list")
            val items = List(list.length()) { index ->
                val item = list.getJSONObject(index)
                QuarkFile(
                    id = item.getString("fid"),
                    name = item.getString("file_name"),
                    directory = item.getBoolean("dir"),
                    size = item.optLong("size", 0L),
                    mtime = item.optLong("l_updated_at", 0L).takeIf { it > 0 }
                        ?: item.optLong("l_created_at", 0L),
                    previewUrl = item.optString("preview_url"),
                )
            }
            val metadata = data.optJSONObject("metadata") ?: json.optJSONObject("metadata")
            val actualSize = metadata?.optInt("_size", size)?.takeIf { it > 0 } ?: size
            val total = metadata?.optLong("_total", -1) ?: -1
            val hasMore = items.isNotEmpty() &&
                if (total >= 0) (page - 1L) * actualSize + items.size < total else items.size >= actualSize
            DrivePage(items, hasMore)
        }
    }

    fun create(parent: String, name: String) {
        complete(post("file", JSONObject().put("pdir_fid", parent).put("file_name", name)
            .put("dir_path", "").put("dir_init_lock", false)))
    }

    fun rename(fileId: String, name: String) {
        post("file/rename", JSONObject().put("fid", fileId).put("file_name", name))
    }

    fun move(file: QuarkFile, parent: String) = moveFiles(listOf(file.id), parent)

    fun delete(file: QuarkFile) = deleteFiles(listOf(file.id))

    /** 批量移动：`file/move` 的 filelist 本就是数组，多个 fid 一次提交（接口分析 §2.6）。 */
    fun moveFiles(fids: List<String>, parent: String) {
        complete(post("file/move", mutationFiles(fids).put("to_pdir_fid", parent)))
    }

    fun deleteFiles(fids: List<String>) {
        val submitted = post("file/delete", mutationFiles(fids))
        awaitQuarkDelete(submitted) { taskId -> readTask(taskId).optJSONObject("data") }
    }

    /**
     * 创建分享：`POST /1/clouddrive/share`。
     * 请求体按已验证的第三方 SDK 契约取最简集合：fid_list / title / url_type / expired_type。
     * `url_type=1` 是公开链接，提取码由服务端决定（私密链接时由服务端生成并通过 data.passcode 返回），
     * 客户端不传 passcode；expired_type 见 [QUARK_SHARE_PERIODS]。
     * 返回原始响应，链接 / 提取码由 [parseQuarkShare] 容错解析。
     */
    fun shareRaw(fids: List<String>, title: String, expiredType: Int): JSONObject =
        request(url("share"), JSONObject()
            .put("fid_list", JSONArray().apply { fids.forEach { put(it) } })
            .put("title", title)
            .put("url_type", 1)
            .put("expired_type", expiredType))

    /**
     * 创建分享的完整链路（真机实测）：
     * ① POST /share 只返回 data.task_id + task_sync:false，不给链接；
     * ② GET /task?task_id=...&retry_index=0 轮询到 data.share_id；
     * ③ POST /share/password {share_id} 换到 data.share_url（私密链接另有 data.passcode）。
     * 若哪天 /share 直接同步返回 share_url，则跳过 ②③ 兼容处理。
     */
    fun createShare(fids: List<String>, title: String, expiredType: Int): JSONObject {
        val created = shareRaw(fids, title, expiredType)
        val taskId = quarkShareTaskId(created)
        if (taskId.isEmpty()) return created
        val shareId = pollShareId(taskId)
        val final = request(url("share/password"), JSONObject().put("share_id", shareId))
        return final
    }

    private fun pollShareId(taskId: String): String {
        repeat(QUARK_TASK_ATTEMPTS) {
            val json = readTask(taskId)
            val shareId = quarkShareId(json)
            if (shareId.isNotEmpty()) return shareId
            Thread.sleep(QUARK_TASK_POLL_MS)
        }
        error("分享任务处理超时，请稍后在「我分享的」中查看")
    }

    private fun readTask(taskId: String): JSONObject =
        request(url("task", "task_id" to taskId, "retry_index" to "0"))

    private fun mutationFiles(fids: List<String>) = JSONObject().put("action_type", 1)
        .put("filelist", JSONArray().apply { fids.forEach { put(it) } })
        .put("exclude_fids", JSONArray())

    private fun complete(data: JSONObject) {
        if (!data.optBoolean("finish", false)) throw QuarkMutationPending()
    }

    fun playback(file: QuarkFile, video: Boolean, quality: VideoQuality = VideoQuality.AUTO): QuarkPlayback {
        if (!video) return QuarkPlayback(download(file), false)
        val data = post("file/v2/play", JSONObject().put("fid", file.id)
            .put("resolutions", "normal,low,high,super,2k,4k").put("supports", "fmp4,m3u8"))
        val info = selectQuarkVideoInfo(data, quality) ?: error("当前没有可播放的视频地址")
        val uri = signedUri(info.getString("url"))
        val type = info.optString("hls_type")
        return QuarkPlayback(uri, (type.isNotBlank() && type != "none") ||
            uri.path.orEmpty().endsWith(".m3u8", ignoreCase = true))
    }

    fun download(file: QuarkFile): Uri {
        val items = request(url("file/download"), JSONObject().put("fids", JSONArray().put(file.id)))
            .getJSONArray("data")
        val item = (0 until items.length()).map { items.getJSONObject(it) }
            .firstOrNull { it.optString("fid") == file.id } ?: error("网盘未返回原文件地址")
        return signedUri(item.getString("download_url"))
    }

    fun downloadForTransfer(file: QuarkFile): DownloadLinkResolver.Link {
        check(transfer)
        return DownloadLinkResolver.Link(download(file), transferCookie)
    }

    fun pdfLink(fileId: String): Uri =
        signedUri(post("pdf/preview", JSONObject().put("fid", fileId)).getString("download_url"))

    private fun signedUri(value: String): Uri {
        val uri = value.toUri()
        check(isMediaUri(uri)) {
            "网盘返回了无效的文件地址"
        }
        return uri
    }

    private fun url(path: String, vararg query: Pair<String, String>): String =
        "$API/$path".toUri().buildUpon().appendQueryParameter("pr", "ucpro")
            .appendQueryParameter("fr", "pc").apply {
                query.forEach { (key, value) -> appendQueryParameter(key, value) }
            }.build().toString()

    private fun post(path: String, body: JSONObject): JSONObject =
        request(url(path), body).getJSONObject("data")

    fun <T> execute(read: DriveRead<T>): DrivePage<T> = read.decode(request(read.url))

    private fun request(url: String, body: JSONObject? = null): JSONObject {
        require(url.startsWith("$API/"))
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Cookie", cookie)
            connection.setRequestProperty("Accept", "application/json")
            userAgent?.let { connection.setRequestProperty("User-Agent", it) }
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            if (status == 401) throw QuarkLoginRequired()
            if (transfer) {
                val cookies = cookie.split(';').map(String::trim).associateByTo(linkedMapOf()) { it.substringBefore('=') }
                connection.headerFields.entries.firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                    ?.value.orEmpty().forEach { line ->
                        val pair = line.substringBefore(';').trim()
                        val name = pair.substringBefore('=')
                        if (name in SESSION_COOKIES) {
                            if (pair.substringAfter('=', "").isBlank()) cookies.remove(name)
                            else cookies[name] = pair
                        }
                    }
                transferCookie = cookies.values.joinToString("; ") { it.trim() }
            } else {
                syncSessionCookies(connection)
            }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val json = stream?.bufferedReader()?.use { reader ->
                runCatching { JSONObject(reader.readText()) }.getOrNull()
            }
            val code = json?.optInt("code", -1) ?: -1
            if (code == 21001) throw QuarkLoginRequired()
            if (code == 21002) error("视频正在转码，请稍后重试")
            val details = if (code == -1) "" else "，错误码 $code"
            val serverMessage = json?.optString("message").orEmpty()
            if (status !in 200..299 || code != 0 || json == null) {
                throw QuarkApiError(code, buildString {
                    append("夸克请求失败（HTTP $status$details）")
                    if (serverMessage.isNotBlank()) append("：$serverMessage")
                })
            }
            return json
        } finally {
            connection.disconnect()
        }
    }
}
