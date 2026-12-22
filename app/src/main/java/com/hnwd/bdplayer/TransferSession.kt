package com.hnwd.bdplayer

import android.webkit.CookieManager
import java.io.IOException
import java.security.MessageDigest

/** Credentials belong to one execution and are never written to the task record. */
internal class TransferSession private constructor(
    val provider: SourceProvider,
    val cookie: String,
) {
    fun quarkAccount(): String {
        check(provider == SourceProvider.QUARK)
        return quarkSessionId(cookie) ?: throw Failure("请登录夸克网盘后重试")
    }

    class Failure(message: String) : IOException(message)

    companion object {
        fun capture(provider: SourceProvider): TransferSession {
            val url = when (provider) {
                SourceProvider.BAIDU -> "https://pan.baidu.com"
                SourceProvider.QUARK -> "${QuarkUploadLogic.API}/file/sort"
            }
            val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
            if (cookie.isBlank() || provider == SourceProvider.QUARK && !QuarkPersonalDrive.hasLoginCookie(cookie)) {
                throw Failure("请登录${providerName(provider)}网盘后重试")
            }
            return TransferSession(provider, cookie)
        }

        fun providerName(provider: SourceProvider): String = when (provider) {
            SourceProvider.BAIDU -> "百度"
            SourceProvider.QUARK -> "夸克"
        }

        fun requireAccount(provider: SourceProvider, expected: String, actual: String, legacy: String? = null) {
            if (expected.isBlank() || actual.isBlank() || (expected != actual && expected != legacy)) {
                val message = when (provider) {
                    SourceProvider.BAIDU -> "请切回添加此任务时的百度网盘账号后重试"
                    SourceProvider.QUARK -> "夸克网盘登录会话已变更，请确认账号后重新添加任务"
                }
                throw Failure(message)
            }
        }

        /**
         * 夸克账号身份：只认登录凭据 __pus。
         * __puus 是 CDN 凭证，夸克每次接口读取都可能换一个新的（QuarkPersonalDrive.syncSessionCookies
         * 会把响应里的 __puus 写回 CookieManager），算进身份会让同一账号的 id 每读一次就变，
         * 比较时被误判成「账号已切换」。只有 __puus 没有 __pus 的旧会话退回按 __puus 算。
         */
        fun quarkSessionId(cookie: String): String? {
            val entries = cookie.split(';').map(String::trim).filter { it.substringAfter('=', "").isNotBlank() }
            val login = entries.filter { it.substringBefore('=') == "__pus" }.distinct().sorted()
            val credentials = login.ifEmpty {
                entries.filter { it.substringBefore('=') in setOf("__pus", "__puus") }.distinct().sorted()
            }
            if (credentials.isEmpty()) return null
            return sha256(credentials.joinToString(";"))
        }

        /** 旧算法（把会轮换的 __puus 也算进身份）得到的 id，只用于兼容升级前存下的下载/上传任务。 */
        fun legacyQuarkSessionId(cookie: String): String? {
            val credentials = cookie.split(';').map(String::trim).filter {
                it.substringBefore('=') in setOf("__pus", "__puus") && it.substringAfter('=', "").isNotBlank()
            }.sorted()
            if (credentials.isEmpty()) return null
            return sha256(credentials.joinToString(";"))
        }

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
