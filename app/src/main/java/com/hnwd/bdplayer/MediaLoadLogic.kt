package com.hnwd.bdplayer

import java.util.Locale

/**
 * 统一「解析中」浮条的数据模型与文案。
 *
 * 所有打开链路（视频 / 音频 / PDF / 文本 / 图片 / 夸克）共用同一套阶段，
 * 后台仍按类型调各自的解析接口，前端只认这三个阶段 —— 用户看到的永远是同一个界面。
 *
 * 这里只放纯数据与纯函数：View 与进度条在 [MediaLoadStrip]，接线在 MainActivity。
 */
internal enum class LoadStage {
    /** 正在取地址：查账号、要 docview / dlink / 播放清单。 */
    RESOLVING,

    /** 正在下载整份文件（PDF / 文本 / Office / 原图），能拿到 Content-Length 才有百分比。 */
    DOWNLOADING,

    /** 地址到手，正在把下一屏拉起来（阅读器 / 查看器 / 播放页），一闪即过。 */
    OPENING,
}

/** 一次打开请求的对外快照。[key] 用于丢弃迟到的旧回调；[note] 是链路自带的补充说明。 */
internal data class MediaLoad(
    val name: String,
    val key: String,
    val stage: LoadStage = LoadStage.RESOLVING,
    val done: Long = 0L,
    val total: Long = 0L,
    val note: String? = null,
    val isPlayback: Boolean = false,
)

/**
 * 浮条延迟显示阈值。
 *
 * 地址缓存命中时整条链路往往 200ms 内就结束了，立刻显示只会在屏幕上闪一下；
 * 超过这个时长才认为「用户真的在等」。
 */
internal const val LOAD_STRIP_DELAY_MS = 250L

internal fun loadShouldShow(elapsedMs: Long): Boolean = elapsedMs >= LOAD_STRIP_DELAY_MS

/** 下载百分比；总长未知返 -1（此时用流动进度线，并报告已下载体积）。 */
internal fun loadPercent(done: Long, total: Long): Int =
    if (total <= 0L || done < 0L) -1
    else (done.coerceAtMost(total) * 100L / total).toInt().coerceIn(0, 100)

internal fun loadSizeText(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", safe / 1073741824.0)
        safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1048576.0)
        safe >= 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
        else -> "$safe B"
    }
}

/** 浮条的任务阶段文案。 */
internal fun loadStageText(stage: LoadStage, done: Long = 0L, total: Long = 0L): String = when (stage) {
    LoadStage.RESOLVING -> "正在解析地址…"
    LoadStage.OPENING -> "正在打开…"
    LoadStage.DOWNLOADING -> {
        val percent = loadPercent(done, total)
        when {
            done <= 0L -> "正在下载…"
            percent < 0 -> "正在下载 ${loadSizeText(done)}"
            else -> "正在下载 $percent% · ${loadSizeText(done)} / ${loadSizeText(total)}"
        }
    }
}

/** 浮条最终显示的那一行：链路给了补充说明就用它，否则回落到阶段文案。 */
internal fun loadText(load: MediaLoad): String =
    load.note?.takeIf { it.isNotEmpty() } ?: when (load.stage) {
        LoadStage.RESOLVING -> if (load.isPlayback) "正在获取播放地址" else "正在获取文件地址"
        else -> loadStageText(load.stage, load.done, load.total)
    }
