package com.hnwd.bdplayer

import android.view.View

/**
 * 百度「网盘目录」来源的目录列表链路。
 *
 * 群组 / 联系人走 PanApi.recent/roots/children（群共享消息模型）；网盘目录走
 * BaiduPersonalDrive.list（/api/list?dir=）列**第一层、不递归**，与夸克监控目录同口径。
 * 结果转 PanEntry 后复用 CourseCache / display / renderCourse，播放下载仍靠 isDisk 链路。
 *
 * 百度个人网盘条目的 gid 为空。浏览时用活跃来源确定关注目录，用文件路径读取子目录。
 */

/** 切页、切目录或切账号后，作废浏览请求及其取会话参数的请求。 */
private fun MainActivity.baiduDirectoryRequestGuard(): () -> Boolean {
    val request = requestId
    val account = accountProbeId
    return { request == requestId && account == accountProbeId && !isDestroyed && !isFinishing }
}

private fun CourseCache.writeBaiduDirectoryPage(key: String, page: Int, data: DrivePage<PanEntry>): Boolean {
    val hasMore = data.hasMore && data.items.isNotEmpty()
    val changed = writeIfChanged(key, page, data.items, if (hasMore) "more" else "")
    if (changed || !hasMore) clearAfter(key, page)
    return changed
}

/** 首页监控目录更新读取第一层，按修改时间倒序呈现。 */
internal fun MainActivity.startBaiduDirectoryHomeCheck(
    sourceId: String,
    cacheKey: String,
    checkToken: Int,
    onRefresh: ((String?) -> Unit)?,
) {
    val dir = directorySourcePath(sourceId)
    val browseCurrent = baiduDirectoryRequestGuard()
    fun isCurrent() = checkToken == homeCheckToken && browseCurrent()
    fun cancelled() {
        if (checkToken == homeCheckToken) homeCheckInFlight = false
        onRefresh?.invoke(null)
    }
    fun failed() {
        if (!isCurrent()) {
            cancelled()
            return
        }
        failHomeMonitorCheck(cacheKey, onRefresh)
    }
    if (dir.isEmpty()) {
        failed()
        return
    }
    val pages = mutableListOf<DrivePage<PanEntry>>()
    val ids = HashSet<String>()
    fun loadPage(token: String, number: Int) {
        val request = BaiduPersonalDrive(token).list(dir, number, 100)
        load(
            request.url, lane = RequestLane.COURSE, statusHint = null,
            onCancelled = ::cancelled, onFailure = ::failed, requestCurrent = ::isCurrent,
        ) { json ->
            val page = runCatching { request.decode(json) }.getOrNull()
            if (page == null || (page.hasMore && !page.items.map { it.fileId }.any { it !in ids })) {
                failed()
                return@load
            }
            pages.add(page)
            page.items.forEach { ids.add(it.fileId) }
            if (page.hasMore) {
                loadPage(token, number + 1)
            } else {
                val root = sourceRootCacheKey(sourceId)
                pages.forEachIndexed { index, data -> courseCache.writeBaiduDirectoryPage(root, index + 1, data) }
                applyHomeRecentEntries(courseCache.readAll(root).sortedByDescending { it.modifiedAt }, cacheKey, onRefresh)
            }
        }
    }
    ensureBdstoken(
        onReady = { token -> loadPage(token, 1) },
        onFailure = ::failed,
        lane = RequestLane.COURSE,
        requestCurrent = ::isCurrent,
    )
}

/** 来源页列目录第一层，分页由「加载更多」触发。 */
internal fun MainActivity.loadBaiduDirectoryRoots(
    key: String,
    page: Int = 1,
    previousButton: View? = null,
) {
    val dir = directorySourcePath(gid)
    val isCurrent = baiduDirectoryRequestGuard()
    fun done() {
        previousButton?.isEnabled = true
    }
    fun failed() {
        done()
        if (!isCurrent()) {
            return
        }
        if (page == 1) {
            cacheFailure(key)
            renderRootMore(key)
        }
        status.text = "读取网盘目录失败，请重试"
    }
    if (dir.isEmpty()) {
        failed()
        return
    }
    ensureBdstoken(
        onReady = { token ->
            val request = BaiduPersonalDrive(token).list(dir, page, 100)
            load(
                request.url, lane = RequestLane.COURSE, statusHint = null,
                onCancelled = { done() },
                onFailure = { failed() },
                requestCurrent = isCurrent,
            ) { json ->
                done()
                val pageData = runCatching { request.decode(json) }.getOrNull()
                if (pageData == null) {
                    failed()
                    return@load
                }
                courseCache.writeBaiduDirectoryPage(key, page, pageData)
                cacheNote = "已同步 ${courseCache.syncLabel(key)}"
                content.removeAllViews()
                renderSourcePicker()
                display(courseCache.readAll(key))
                status.text = cacheNote
                renderRootMore(key)
            }
        },
        onFailure = { failed() },
        lane = RequestLane.COURSE,
        requestCurrent = isCurrent,
    )
}

/** 从已关注的目录下钻一层：用父目录的绝对路径再列一次。 */
internal fun MainActivity.loadBaiduDirectoryChildren(
    parent: PanEntry,
    page: Int,
    previousButton: View? = null,
    cacheKey: String = sourceFolderCacheKey(browseSourceId, parent),
) {
    val dir = parent.path
    val isCurrent = baiduDirectoryRequestGuard()
    fun done() {
        previousButton?.isEnabled = true
    }
    fun failed() {
        done()
        if (!isCurrent()) return
        if (page == 1) cacheFailure(cacheKey)
        status.text = "读取网盘目录失败，请重试"
    }
    if (dir.isEmpty()) {
        failed()
        return
    }
    ensureBdstoken(
        onReady = { token ->
            val request = BaiduPersonalDrive(token).list(dir, page, 100)
            load(
                request.url, lane = RequestLane.COURSE, statusHint = null,
                onCancelled = { done() }, onFailure = { failed() },
                requestCurrent = isCurrent,
            ) { json ->
                done()
                val pageData = runCatching { request.decode(json) }.getOrNull()
                if (pageData == null) {
                    failed()
                    return@load
                }
                val changed = courseCache.writeBaiduDirectoryPage(cacheKey, page, pageData)
                courseEntries.clear()
                courseEntries.addAll(courseCache.readAll(cacheKey))
                cacheNote = "已同步 ${courseCache.syncLabel(cacheKey)}"
                renderCourse()
                if (!changed) status.text = "$cacheNote · 无更新"
                renderChildMore(parent, cacheKey)
            }
        },
        onFailure = { failed() },
        lane = RequestLane.COURSE,
        requestCurrent = isCurrent,
    )
}
