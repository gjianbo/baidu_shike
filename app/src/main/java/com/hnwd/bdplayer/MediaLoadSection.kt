package com.hnwd.bdplayer

import android.os.SystemClock

/**
 * 统一「解析中」浮条的接线层。
 *
 * 一条不变式：**阶段只能从这里写**。各 Section 只允许调 `reportLoadProgress` /
 * `reportLoadDone` 两个出口，不许自己碰浮条，也不许再往列表状态行写「正在…」的进度文案。
 *
 * 这样「谁在报进度」只有一个答案：看 `openingLoad` 有没有值。
 */

/**
 * 开始一次打开请求。同一个文件重复点击会被上层去重，这里不判重。
 *
 * @param onCancel 取消动作。取址类传各 Section 的 `close()`，播放类传各自的中止逻辑；
 * 写操作（不可取消）传 null，浮条会自动把「取消」藏起来。
 */
internal fun MainActivity.beginLoad(entry: PanEntry, onCancel: (() -> Unit)? = null) {
    paintRecentLoadRow(openingLoad?.key, active = false)
    val kind = PanApi.kindOf(entry)
    val key = entryKey(entry)
    openingLoadAt = SystemClock.elapsedRealtime()
    openingLoad = MediaLoad(entry.name, key, isPlayback = kind == MediaKind.AUDIO || kind == MediaKind.VIDEO)
    paintRecentLoadRow(key, active = true)
    loadStrips.forEach { it.bindCancel(onCancel) }
    renderLoadStrips()
}

/** 推进阶段 / 更新进度 / 给一句补充说明；没有活跃请求时是空操作。 */
internal fun MainActivity.updateLoad(
    stage: LoadStage? = null,
    done: Long? = null,
    total: Long? = null,
    note: String? = null,
) {
    val current = openingLoad ?: return
    openingLoad = current.copy(
        stage = stage ?: current.stage,
        done = done ?: current.done,
        total = total ?: current.total,
        note = note,
    )
    renderLoadStrips()
}

/**
 * 本次打开结束：进了下一屏、失败了、或被取消。
 *
 * 成功与失败都要调 —— 漏掉一处，浮条就会一直挂在屏幕上，这是这套方案唯一的高危点。
 */
internal fun MainActivity.finishLoad() {
    val current = openingLoad ?: return
    paintRecentLoadRow(current.key, active = false)
    openingLoad = null
    openingLoadAt = 0L
    renderLoadStrips()
}

internal fun MainActivity.renderLoadStrips() {
    val load = openingLoad
    val startedAt = openingLoadAt
    loadStrips.forEach { strip -> strip.render(load, startedAt) }
}
