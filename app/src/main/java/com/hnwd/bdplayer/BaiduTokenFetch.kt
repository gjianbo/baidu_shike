package com.hnwd.bdplayer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * 百度 bdstoken 的取用节奏。页面刚起来的几秒里会话可能还没同步，
 * 空 token 只说明「还没好」，不能直接当成登录失效。
 */
internal object BaiduTokenLogic {
    /** 取 token 的最多尝试次数，间隔按 [nextDelayMs] 递增。 */
    const val ATTEMPTS = 4

    fun nextDelayMs(attempt: Int): Long = 300L * (attempt + 1)

    fun hasAttemptLeft(attempt: Int): Boolean = attempt < ATTEMPTS - 1
}

/** 取 bdstoken：空 token 时按 [BaiduTokenLogic] 的节奏重试，仍取不到才抛错。 */
internal fun fetchBdstoken(cookie: String, userAgent: String, client: OkHttpClient): String {
    var token = ""
    for (attempt in 0 until BaiduTokenLogic.ATTEMPTS) {
        val body = client.newCall(
            Request.Builder().url(PanApi.groupListSession())
                .header("Cookie", cookie).header("User-Agent", userAgent).build(),
        ).execute().use { it.body?.string().orEmpty() }
        token = runCatching {
            JSONObject(body).optJSONObject("result")?.optString("bdstoken").orEmpty()
        }.getOrDefault("")
        if (token.isNotBlank() || !BaiduTokenLogic.hasAttemptLeft(attempt)) break
        Thread.sleep(BaiduTokenLogic.nextDelayMs(attempt))
    }
    if (token.isBlank()) throw IOException("网盘会话还没就绪，请稍后重试")
    return token
}
