package com.hnwd.bdplayer

import android.os.SystemClock
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible

/**
 * 统一「解析中」浮条的渲染器。
 *
 * 只负责把一份 [MediaLoad] 画出来，不持有任何业务状态、不发起任何请求 ——
 * 状态源在 MainActivity（`openingLoad`），所以同一份状态可以挂到多个宿主上：
 * 主界面挂一份、最近更新弹层挂一份。弹层盖住主界面时用户看到弹层那份，
 * 弹层关掉后主界面那份自动接上，进度不会因为「换了一页」而消失。
 */
internal class MediaLoadStrip private constructor(private val root: LinearLayout) {
    private val title = root.findViewById<TextView>(R.id.loadStripTitle)
    private val detail = root.findViewById<TextView>(R.id.loadStripDetail)
    private val bar = root.findViewById<ProgressBar>(R.id.loadStripBar)
    private val cancel = root.findViewById<TextView>(R.id.loadStripCancel)
    private var onCancel: (() -> Unit)? = null

    private var pending: MediaLoad? = null
    private val reveal = Runnable { apply(pending) }

    init {
        cancel.setOnClickListener { onCancel?.invoke() }
    }

    /** 取消动作由发起方注册（各链路已有的取消逻辑），浮条只做统一入口。 */
    fun bindCancel(action: (() -> Unit)?) {
        onCancel = action
        cancel.isVisible = action != null
    }

    /**
     * null 表示立即收起；非空则渲染当前阶段。
     *
     * [startedAt] 是这次打开请求的起始时刻：不到 [LOAD_STRIP_DELAY_MS] 先不显示，
     * 避免地址缓存命中时浮条闪一下就不见了。
     */
    fun render(load: MediaLoad?, startedAt: Long = 0L) {
        pending = load
        root.removeCallbacks(reveal)
        if (load == null) {
            root.isVisible = false
            return
        }
        val waited = SystemClock.elapsedRealtime() - startedAt
        val delay = (LOAD_STRIP_DELAY_MS - waited).coerceAtLeast(0L)
        if (delay == 0L) apply(load) else root.postDelayed(reveal, delay)
    }

    private fun apply(load: MediaLoad?) {
        if (load == null) {
            root.isVisible = false
            return
        }
        root.isVisible = true
        title.text = load.name
        detail.text = loadText(load)
        val percent = loadPercent(load.done, load.total)
        val showBar = load.stage == LoadStage.DOWNLOADING && percent >= 0
        bar.isVisible = showBar
        if (showBar) bar.progress = percent
    }

    fun detach() {
        root.removeCallbacks(reveal)
        (root.parent as? ViewGroup)?.removeView(root)
    }

    companion object {
        fun attach(host: ViewGroup): MediaLoadStrip {
            val root = LayoutInflater.from(host.context)
                .inflate(R.layout.view_media_load_strip, host, false) as LinearLayout
            host.addView(root)
            return MediaLoadStrip(root)
        }
    }
}
