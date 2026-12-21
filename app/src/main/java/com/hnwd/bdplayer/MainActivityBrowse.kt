package com.hnwd.bdplayer

import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import org.json.JSONObject
import org.json.JSONTokener
import androidx.core.view.isVisible
import androidx.core.content.edit

/**
 * 浏览主流程：刷新、网盘/夸克分页加载与账号校验。
 *
 * 从 MainActivity.kt 按域原样搬出的扩展函数：函数体与语义未改，
 * 仅把 private 提升为 internal，并用 this@? 保真原 this@MainActivity 引用。
 */

internal fun MainActivity.refresh(force: Boolean = false, cachedFirst: Boolean = false) {
    if (screen != Screen.GROUPS) staleFolder = null
    if (screen == Screen.HOME) syncHomeMonitor()
    continueCachedHomeAudio()
    if (homeCheckInFlight) {
        homeCheckToken++
        homeCheckInFlight = false
    }
    homeRefreshFeedback?.clear()
    if (screen == Screen.RECENT) {
        if (recentAccount != AccountScope.current) {
            closeRecentPage()
            return
        }
        requestId++
        refreshRecentPage()
        return
    }
    if (screen == Screen.FAVORITES) {
        refreshFavoritesPage()
        return
    }
    if (screen == Screen.DISK) {
        refreshDisk()
        return
    }
    requestId++
    clearHomeUpdatePrompt()
    homeDisplayedEntries = emptyList()
    redrawFilteredRows = null
    filterCount.text = ""
    content.removeAllViews()
    btnSortIcon.visibility = View.GONE
    btnFilterIcon.visibility = View.GONE
    showAvailableMediaFilters(emptySet())
    styleContent()
    if (screen == Screen.GROUPS && addressBookOpen) {
        renderAddressBook()
        return
    }
    if (isHomeRoot()) {
        filterBar.visibility = View.GONE
        refreshHomeMonitor(force, cachedFirst)
        return
    }
    if (!hasActiveSession()) {
        val quark = currentPageProvider() == SourceProvider.QUARK
        val providerName = if (quark) "夸克网盘" else "百度网盘"
        historyPanel.removeAllViews()
        filterBar.visibility = View.GONE
        title.text = when (screen) {
            Screen.SETTINGS -> "设置"
            Screen.DISK -> "我的网盘"
            Screen.GROUPS -> groupTabLabel()
            else -> "首页"
        }
        appSub.text = "连接${providerName}后查看内容"
        courseEntries.clear()
        renderCourseSwitch()
        updateNowPlaying()
        updateNav()
        status.text = when {
            quark -> "请先登录夸克网盘"
            checkingAccount || !ready -> "正在连接网盘并确认账号…"
            else -> "无法确认网盘账号，请登录后刷新。"
        }
        if (screen == Screen.SETTINGS) {
            settingsPage.render()
            return
        }
        content.addView(headAction("登录$providerName") {
            if (quark) quarkLoginLauncher.launch(QuarkDriveActivity.loginIntent(this))
            else showLoginDialog()
        })
        return
    }
    updateNowPlaying()
    val parent = folders.lastOrNull()
    val sourceId = browseSourceId
    val cacheKey = when {
        parent != null -> sourceFolderCacheKey(sourceId, parent)
        screen == Screen.SETTINGS -> ""
        else -> sourceRootCacheKey(sourceId)
    }
    val key = parent?.let { "${it.gid}:${it.messageId}:${it.fileId}" }.orEmpty()
    if (key != courseParentKey) {
        courseParentKey = key
        courseEntries.clear()
    }
    updateNav()
    updateFilterChips()
    // 由 addFilteredCourseRows 按实际内容决定是否显示；空列表/空目录不露出孤立筛选条。
    filterBar.visibility = View.GONE
    title.text = when (screen) {
        Screen.FAVORITES -> "收藏"
        Screen.SETTINGS -> "设置"
        Screen.DISK -> parent?.name ?: "我的网盘"
        Screen.GROUPS -> parent?.name ?: groupTabLabel()
        else -> parent?.name ?: "首页"
    }
    appSub.text = when {
        parent != null -> "第 ${folders.size} 级目录"
        screen == Screen.FAVORITES -> "仅保存在本机"
        screen == Screen.SETTINGS -> "外观、备份与本机数据"
        screen == Screen.DISK -> ""
        screen == Screen.GROUPS -> when {
            sourceKindOf(gid) == SourceKind.CONTACT -> "联系人文件库"
            sourceKindOf(gid) == SourceKind.DIRECTORY -> "我的网盘 · 关注目录"
            currentPageProvider() == SourceProvider.QUARK -> "夸克网盘 · 网盘目录"
            else -> "群组文件库"
        }
        screen == Screen.HOME -> verifiedAccountName.trim().takeIf { it.isNotEmpty() }?.let { "你好，$it" } ?: ""
        else -> ""
    }
    renderCrumbs()
    renderHomeSections()
    renderCourseSwitch()
    if (screen == Screen.GROUPS && parent == null) {
        renderSourcePicker()
        // 先按缓存决定是否露出入口；真正的检测放到根目录请求之后，避免抢 lane。
        renderHomeUpdateButton()
    }
    val cached = if (cacheKey.isNotEmpty()) courseCache.readAll(cacheKey) else emptyList()
    cacheNote = if (cached.isNotEmpty()) {
        "缓存内容 · 上次同步 ${courseCache.syncLabel(cacheKey)}"
    } else ""
    if (cached.isNotEmpty() || (cachedFirst && courseCache.readPage(cacheKey, 1) != null)) {
        if (parent != null) {
            courseEntries.clear()
            courseEntries.addAll(cached)
            renderCourse()
        } else {
            display(cached)
        }
    } else if (parent != null) {
        content.addView(headAction("← 返回上一级") {
            returnToFolder(folders.lastIndex)
        })
    }
    when {
        screen == Screen.SETTINGS -> settingsPage.render()
        parent == null && sourceId.isEmpty() -> {
            status.text = "请从网盘勾选共享来源"
        }
        cachedFirst && courseCache.readPage(cacheKey, 1) != null -> {
            when {
                parent != null -> renderChildMore(parent, cacheKey)
                screen == Screen.GROUPS -> {
                    renderRootMore(cacheKey)
                    checkGroupUpdates(gid)
                }
            }
        }
        !hasActiveSession() -> {
            status.text = if (cached.isNotEmpty()) "$cacheNote · 正在连接网盘"
            else "正在连接网盘。如果列表无法加载，请先登录。"
        }
        cacheKey.isNotEmpty() && parent == null && !force && screen == Screen.GROUPS &&
            courseCache.isFresh(cacheKey, CACHE_TTL_MS) &&
            courseCache.readPage(cacheKey, 1)?.nextCursor != null -> {
            status.text = "$cacheNote · 30 分钟内已检查"
            renderRootMore(cacheKey)
            checkGroupUpdates(gid)
        }
        parent != null -> when {
            providerOfSourceId(parent.gid) == SourceProvider.QUARK ->
                loadQuarkChildren(parent, 1, cacheKey = cacheKey)
            sourceKindOf(sourceId) == SourceKind.DIRECTORY ->
                loadBaiduDirectoryChildren(parent, 1, cacheKey = cacheKey)
            else -> loadChildren(parent, 1, cacheKey = cacheKey)
        }
        else -> when {
            providerOfSourceId(gid) == SourceProvider.QUARK -> loadQuarkRoots(cacheKey)
            sourceKindOf(gid) == SourceKind.DIRECTORY -> loadBaiduDirectoryRoots(cacheKey)
            else -> loadRoots(cacheKey)
        }
    }
}


internal fun MainActivity.refreshFavoritesPage() {
    requestId++
    clearHomeUpdatePrompt()
    updateNowPlaying()
    updateNav()
    title.text = "收藏"
    appSub.visibility = View.GONE
    historyPanel.removeAllViews()
    sectionRow.visibility = View.GONE
    filterBar.visibility = View.GONE
    btnSortIcon.visibility = View.GONE
    btnFilterIcon.visibility = View.GONE
    crumbsScroll.visibility = View.GONE
    redrawFilteredRows = null
    content.removeAllViews()
    status.text = ""
    renderFavorites()
}


/** 网盘页只切网盘；首页/群组切换后自动选中该网盘的来源目录并列出内容。 */
internal fun MainActivity.chooseProvider() {
    val current = when {
        screen == Screen.DISK -> diskProvider
        addressBookOpen -> SourceProvider.BAIDU
        else -> providerOfSourceId(gid)
    }
    val baiduReady = hasVerifiedAccount()
    val quarkReady = QuarkPersonalDrive.hasLoginCookie(
        CookieManager.getInstance().getCookie(QuarkPersonalDrive.HOME),
    )
    showChoiceSheet(
        title = "切换网盘",
        choices = listOf(
            SheetChoice(
                "百度网盘",
                meta = if (baiduReady) "已登录" else "未登录",
                checked = current == SourceProvider.BAIDU,
                tag = SourceProvider.BAIDU,
            ),
            SheetChoice(
                "夸克网盘",
                meta = if (quarkReady) "已登录" else "未登录",
                checked = current == SourceProvider.QUARK,
                tag = SourceProvider.QUARK,
            ),
        ),
        onSelect = { choice ->
            val target = choice.tag as? SourceProvider
            if (target != null && target != current) {
                applyDiskProvider(target)
            }
        },
    )
}


internal fun MainActivity.setDiskProvider(target: SourceProvider) {
    diskProvider = target
    getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("disk_provider"), target.name)
    }
}

internal fun MainActivity.applyDiskProvider(target: SourceProvider) {
    clearSelectionIfActive()
    setDiskProvider(target)
    tabFolders.remove(Screen.DISK)
    tabScroll.remove(Screen.DISK)
    if (screen != Screen.DISK || favoriteFolderRootDepth != null) {
        showScreen(Screen.DISK)
        return
    }
    folders.clear()
    courseEntries.clear()
    courseParentKey = ""
    tabFolders[Screen.DISK] = emptyList()
    refreshDisk()
}


/**
 * 夸克写操作（新建 / 移动 / 重命名 / 删除）后的刷新。
 *
 * 立刻刷一次，再对同一目录补刷一次：夸克把写操作落库到列表索引有秒级延迟，
 * 刚建完/刚移完立刻读，服务端可能还返回上一份列表——用户看到的就是
 * 「提示成功，但新建的目录没有、移走的文件还在」。补刷只在用户没有自己
 * 刷新过、也没切目录/切页时才发，避免列表无谓地闪第二次。
 */
internal fun MainActivity.refreshAfterQuarkWrite() {
    val dir = currentDiskDir()
    refresh()
    val token = requestId
    status.postDelayed({
        if (isFinishing || isDestroyed) return@postDelayed
        if (requestId != token || screen != Screen.DISK || currentDiskDir() != dir) return@postDelayed
        refresh()
    }, 900L)
}

internal fun MainActivity.refreshDisk() {
    requestId++
    courseRequestId++
    clearHomeUpdatePrompt()
    homeDisplayedEntries = emptyList()
    redrawFilteredRows = null
    filterCount.text = ""
    content.removeAllViews()
    historyPanel.removeAllViews()
    status.text = ""
    btnSortIcon.visibility = View.GONE
    btnFilterIcon.visibility = View.GONE
    showAvailableMediaFilters(emptySet())
    styleContent()
    updateNowPlaying()
    updateNav()
    if (!hasActiveSession()) {
        filterBar.visibility = View.GONE
        sectionRow.visibility = View.GONE
        title.text = "网盘"
        if (diskProvider == SourceProvider.QUARK) {
            appSub.text = "连接夸克网盘后浏览我的网盘"
            content.addView(headAction("登录夸克网盘") {
                quarkLoginLauncher.launch(QuarkDriveActivity.loginIntent(this))
            })
        } else {
            appSub.text = "连接百度网盘后浏览我的网盘"
            content.addView(headAction("登录百度网盘") { showLoginDialog() })
        }
        return
    }
    val parent = folders.lastOrNull()
    val cacheKey = when {
        diskProvider == SourceProvider.QUARK ->
            if (parent == null) "disk:quark:roots" else "disk:quark:dir:${parent.fileId}"
        parent == null -> "disk:roots"
        else -> "disk:dir:${parent.fileId}"
    }
    val key = parent?.let { "disk:${it.fileId}" }.orEmpty()
    if (key != courseParentKey) {
        courseParentKey = key
        courseEntries.clear()
    }
    updateFilterChips()
    filterBar.visibility = View.GONE
    title.text = parent?.name ?: "网盘"
    appSub.text = if (parent == null) "" else "第 ${folders.size} 级目录"
    renderCrumbs()
    renderCourseSwitch()
    val cached = courseCache.readAll(cacheKey)
    cacheNote = if (cached.isNotEmpty()) {
        "缓存内容 · 上次同步 ${courseCache.syncLabel(cacheKey)}"
    } else ""
    if (cached.isNotEmpty()) {
        courseEntries.clear()
        courseEntries.addAll(cached)
        renderCourse()
        status.text = cacheNote
    } else if (parent != null) {
        content.addView(headAction("← 返回上一级") {
            returnToFolder(folders.lastIndex)
        })
    }
    if (diskProvider == SourceProvider.QUARK) {
        loadQuarkDiskPage(parent?.fileId ?: QuarkPersonalDrive.ROOT, parent?.path ?: "/", cacheKey)
    } else {
        loadDiskPage(parent?.path ?: "/", 1, cacheKey)
    }
}


/**
 * 夸克网盘列表：首版一次取 200 条、不分页、不写缓存。
 * 目录下钻沿用 folders 栈，父目录 fid 直接作为 pdir_fid。
 */
internal fun MainActivity.loadQuarkDiskPage(dirFid: String, parentPath: String, cacheKey: String) {
    status.text = "正在读取夸克网盘…"
    val request = ++requestId
    AppIo.execute {
        val result = runCatching {
            val session = QuarkPersonalDrive.openSession() ?: throw QuarkLoginRequired()
            val page = session.execute(session.list(dirFid, 1, 200))
            page.items.map { quarkEntry(it, DISK_SOURCE_ID, EntryOrigin.DISK, parentPath) }
        }
        runOnUiThread {
            if (request != requestId || isFinishing || isDestroyed) return@runOnUiThread
            result.onFailure { error ->
                status.text = "无法读取夸克网盘：${error.message ?: "未知错误"}"
                if (courseEntries.isEmpty()) {
                    content.addView(headAction("重新登录夸克网盘") {
                        quarkLoginLauncher.launch(QuarkDriveActivity.loginIntent(this))
                    })
                }
            }.onSuccess { entries ->
                courseEntries.clear()
                courseEntries.addAll(entries)
                renderCourse()
                status.text = if (entries.isEmpty()) "此目录暂无内容" else ""
            }
        }
    }
}


internal fun MainActivity.ensureBdstoken(
    onReady: (String) -> Unit,
    onFailure: () -> Unit,
    lane: RequestLane = RequestLane.LIST,
    requestCurrent: () -> Boolean = { true },
    attempt: Int = 0,
) {
    if (bdstoken.isNotEmpty()) {
        onReady(bdstoken)
        return
    }
    val account = verifiedAccount
    load(
        PanApi.groupListSession(), lane = lane, statusHint = "正在连接我的网盘…",
        onCancelled = onFailure, onFailure = onFailure, requestCurrent = requestCurrent,
    ) { json ->
        val session = json.getJSONObject("result")
        if (session.optString("uk") != account) {
            verifyAndRefresh()
            onFailure()
            return@load
        }
        val token = session.optString("bdstoken")
        if (token.isNotBlank() && !session.isNull("bdstoken")) {
            bdstoken = token
            onReady(token)
            return@load
        }
        // 空 token 只说明会话还没同步，等一会儿再问一次，别直接判成登录失效。
        if (BaiduTokenLogic.hasAttemptLeft(attempt) && account == verifiedAccount && requestCurrent()) {
            shell.postDelayed({
                if (account != verifiedAccount || !requestCurrent()) onFailure()
                else ensureBdstoken(onReady, onFailure, lane, requestCurrent, attempt + 1)
            }, BaiduTokenLogic.nextDelayMs(attempt))
            return@load
        }
        if (lane == RequestLane.LIST) status.text = "网盘会话还没就绪，请稍后重试。"
        onFailure()
    }
}


internal fun MainActivity.loadDiskPage(dir: String, page: Int, cacheKey: String, previousButton: View? = null) {
    val expectedParentKey = courseParentKey
    val tokenRequestGeneration = courseRequestId
    fun isCurrentDirectory() = screen == Screen.DISK && diskProvider == SourceProvider.BAIDU &&
        courseParentKey == expectedParentKey
    fun isCurrentTokenRequest() = isCurrentDirectory() && courseRequestId == tokenRequestGeneration
    ensureBdstoken(
        onReady = { token ->
            if (!isCurrentTokenRequest()) return@ensureBdstoken
            val request = BaiduPersonalDrive(token).list(dir, page, 100)
            load(
                request.url, lane = RequestLane.COURSE,
                statusHint = if (page == 1 && courseCache.readAll(cacheKey).isEmpty()) {
                    "正在读取我的网盘…"
                } else null,
                onCancelled = { previousButton?.isEnabled = true },
                onFailure = {
                    previousButton?.isEnabled = true
                    if (page == 1 && courseCache.readAll(cacheKey).isEmpty()) {
                        status.text = "读取我的网盘失败，请刷新重试。"
                    }
                },
                requestCurrent = ::isCurrentDirectory,
            ) { json ->
                val (entries, hasMore) = request.decode(json)
                val changed = courseCache.writeIfChanged(
                    cacheKey, page, entries, if (hasMore) "more" else "",
                )
                if (changed || !hasMore) courseCache.clearAfter(cacheKey, page)
                diskIndexCache = null
                val all = courseCache.readAll(cacheKey)
                courseEntries.clear()
                courseEntries.addAll(all)
                cacheNote = "已同步 ${courseCache.syncLabel(cacheKey)}"
                renderCourse()
                if (all.isEmpty()) content.addView(label("此目录暂无内容", 12f))
                filterBar.visibility = if (!selectionMode && !toolbarFilterMode() &&
                    hasFilterOptions(all)
                ) View.VISIBLE else View.GONE
                renderDiskMore(dir, cacheKey)
                // 计数行已带同步时间；无更新不必再单占一行。
                status.text = if (toolbarFilterMode()) "" else
                    if (!changed && page == 1) "$cacheNote · 无更新" else cacheNote
            }
        },
        onFailure = {
            previousButton?.isEnabled = true
            if (isCurrentTokenRequest() && courseCache.readAll(cacheKey).isEmpty()) {
                status.text = "无法读取我的网盘，请登录后重试。"
            }
        },
        requestCurrent = ::isCurrentTokenRequest,
    )
}


internal fun MainActivity.renderDiskMore(dir: String, cacheKey: String) {
    val (page, cached) = courseCache.lastPage(cacheKey) ?: return
    if (cached.nextCursor != "more") return
    val more = headAction("加载更多") {}
    more.setBackgroundResource(R.drawable.bg_load_more)
    more.setTextColor(color(R.color.ink3))
    more.setOnClickListener {
        more.isEnabled = false
        loadDiskPage(dir, page + 1, cacheKey, more)
    }
    content.addView(more)
}


internal fun MainActivity.loadRoots(
    key: String,
    page: Int = 1,
    cursor: String = "",
    previousButton: View? = null,
) {
    val group = gid
    load(
        PanApi.roots(group, cursor),
        post = rootNeedsPost(sourceKindOf(group)),
        statusHint = if (page == 1 && cacheNote.isNotEmpty()) "$cacheNote · 正在检查更新" else null,
        onCancelled = {
            previousButton?.isEnabled = true
        },
        onFailure = {
            previousButton?.isEnabled = true
            if (page == 1) {
                cacheFailure(key)
                renderRootMore(key)
            }
        },
    ) { json ->
        val entries = PanApi.parseRoots(json, group)
        val next = nextRootCursor(json, group, cursor)
        courseCache.writeIfChanged(key, page, entries, next)
        courseCache.clearAfter(key, page)
        cacheNote = "已同步 ${courseCache.syncLabel(key)}"
        content.removeAllViews()
        renderSourcePicker()
        display(courseCache.readAll(key))
        renderRootMore(key)
        checkStaleFolderAtRoot(entries, next.isNotEmpty())
        if (page == 1) {
            renderHomeUpdateButton()
            checkGroupUpdates(group)
        }
        val pagination = if (rootPaginationIsRecords(sourceKindOf(group))) json.getJSONObject("records") else json
        if (next.isEmpty() && PanApi.hasMore(pagination)) {
            status.text = "网盘未返回可用的分页游标，请刷新后重试。"
        }
    }
}


internal fun MainActivity.nextRootCursor(json: JSONObject, sourceId: String, cursor: String): String {
    if (rootCursorIsRecords(sourceKindOf(sourceId))) {
        val records = json.getJSONObject("records")
        return records.optString("cursor", "").takeIf {
            PanApi.hasMore(records) && !records.isNull("cursor") && it != cursor
        }.orEmpty()
    }
    return json.optString("last_msg_time").takeIf {
        val time = it.toLongOrNull()
        PanApi.hasMore(json) && time != null && time > 0 &&
            time < (cursor.toLongOrNull() ?: Long.MAX_VALUE)
    }.orEmpty()
}


/**
 * 夸克来源的目录列表（群组/首页的「监控目录」）。走 QuarkPersonalDrive 原生 HTTP，
 * 结果转 PanEntry 后复用百度侧的缓存/渲染（CourseCache/display/renderCourse）。
 */
internal fun MainActivity.loadQuarkRoots(
    key: String,
    page: Int = 1,
    previousButton: View? = null,
) {
    val sourceId = gid
    status.text = if (page == 1 && cacheNote.isNotEmpty()) "$cacheNote · 正在检查更新" else "正在读取夸克目录…"
    val token = ++requestId
    AppIo.execute {
        val result = runCatching {
            val session = QuarkPersonalDrive.openSession() ?: throw QuarkLoginRequired()
            session.execute(session.list(rawSourceId(sourceId), page, 100))
        }
        runOnUiThread {
            previousButton?.isEnabled = true
            if (token != requestId || isDestroyed || isFinishing) {
                return@runOnUiThread
            }
            result.onFailure { error ->
                status.text = when (error) {
                    is QuarkLoginRequired -> "请先登录夸克网盘"
                    is IllegalStateException -> error.message ?: "读取夸克目录失败"
                    else -> "读取夸克目录失败，请稍后重试"
                }
                if (page == 1) {
                    cacheFailure(key)
                    renderRootMore(key)
                }
            }.onSuccess { pageData ->
                val entries = pageData.items.map { quarkEntry(it, sourceId) }
                val changed = courseCache.writeIfChanged(key, page, entries, if (pageData.hasMore) "more" else "")
                if (changed || !pageData.hasMore) courseCache.clearAfter(key, page)
                cacheNote = "已同步 ${courseCache.syncLabel(key)}"
                content.removeAllViews()
                renderSourcePicker()
                display(courseCache.readAll(key))
                status.text = cacheNote
                renderRootMore(key)
            }
        }
    }
}


/** 夸克子目录列表（从监控目录下钻）。 */
internal fun MainActivity.loadQuarkChildren(
    parent: PanEntry,
    page: Int,
    previousButton: View? = null,
    cacheKey: String = "",
) {
    val key = cacheKey.ifEmpty { "dir:${parent.gid}:${parent.messageId}:${parent.fileId}" }
    val sourceId = parent.gid
    status.text = if (page == 1 && cacheNote.isNotEmpty()) "$cacheNote · 正在检查更新" else "正在读取…"
    val token = ++requestId
    AppIo.execute {
        val result = runCatching {
            val session = QuarkPersonalDrive.openSession() ?: throw QuarkLoginRequired()
            session.execute(session.list(parent.fileId, page, 100))
        }
        runOnUiThread {
            previousButton?.isEnabled = true
            if (token != requestId) return@runOnUiThread
            result.onFailure { error ->
                if (page == 1) cacheFailure(key)
                status.text = when (error) {
                    is QuarkLoginRequired -> "请先登录夸克网盘"
                    else -> "读取夸克目录失败，请稍后重试"
                }
            }.onSuccess { pageData ->
                val entries = pageData.items.map {
                    quarkEntry(it, sourceId, EntryOrigin.GROUP, parent.path)
                }
                val hasMore = pageData.hasMore && entries.isNotEmpty()
                val changed = courseCache.writeIfChanged(key, page, entries, if (hasMore) "more" else "")
                if (changed || !hasMore) courseCache.clearAfter(key, page)
                courseEntries.clear()
                courseEntries.addAll(courseCache.readAll(key))
                cacheNote = "已同步 ${courseCache.syncLabel(key)}"
                renderCourse()
                if (!changed && !toolbarFilterMode()) status.text = "$cacheNote · 无更新"
                renderChildMore(parent, key)
            }
        }
    }
}


internal fun MainActivity.renderRootMore(key: String) {
    val (page, cached) = courseCache.lastPage(key) ?: return
    val cursor = cached.nextCursor?.takeIf { it.isNotEmpty() } ?: return
    val more = headAction("加载更多") {}
    more.setBackgroundResource(R.drawable.bg_load_more)
    more.setTextColor(color(R.color.ink3))
    more.setOnClickListener {
        more.isEnabled = false
        when {
            providerOfSourceId(gid) == SourceProvider.QUARK -> loadQuarkRoots(key, page + 1, more)
            sourceKindOf(gid) == SourceKind.DIRECTORY -> loadBaiduDirectoryRoots(key, page + 1, more)
            else -> loadRoots(key, page + 1, cursor, more)
        }
    }
    content.addView(more)
}


internal fun MainActivity.invalidateAccount(preserveCachedHomeAudio: Boolean = false) {
    homeRefreshFeedback?.clear()
    pdfPreviewRef?.close()
    documentPreviewRef?.close()
    imagePreviewRef?.close()
    accountProbeId++
    courseRequestId++
    automaticCourseLoad = null
    historyRefreshPending = false
    searchSectionRef?.dismiss()
    renewalRequestId++
    homeCheckToken++
    homeCheckInFlight = false
    lastHomeCheckAt = 0L
    renewingPlaybackId = null
    if (!preserveCachedHomeAudio || pendingAudioRequest?.cachedHome == null) {
        cancelPendingAudioRequest()
    }
    requestId++
    checkingAccount = false
    verifiedAccount = ""
    verifiedAccountName = ""
    verifiedAccountAvatar = ""
    bdstoken = ""
    diskIndexCache = null
    diskSearchFingerprints.clear()
    writeRequestId++
    deleteCheckRequestId++
    resetSectionGuards()
    mediaLinks.dismissAnyCaptcha()
    videoResolver.cancel()
    renewalResolver.cancel()
    videoLoading = null
    finishLoad()
    dismissVideoOpenError()
}


internal fun MainActivity.verifyAndRefresh(force: Boolean = false) {
    invalidateAccount(preserveCachedHomeAudio = true)
    checkingAccount = true
    if (native.isVisible) refresh()
    probeAccount { changed, confirmed ->
        checkingAccount = false
        if (!confirmed && pendingAudioRequest?.cachedHome != null) {
            failAudioRequest("无法确认网盘账号，请登录后重试。")
        }
        if (loginPending && confirmed) {
            loginPending = false
            if (pickingSource) openContacts() else showApp()
        } else if (native.isVisible) {
            refresh(force = force || changed)
        }
        onShareAccountChecked()
    }
}


internal fun MainActivity.probeAccount(onDone: (Boolean, Boolean) -> Unit) {
    val probe = accountProbeId
    val key = "__groupPlayerUk$probe"
        val script = """
            (() => {
              if (location.origin !== 'https://pan.baidu.com') return false;
              const r = { ready: false };
              window.$key = r;
              fetch(${JSONObject.quote(PanApi.viewer())}, { credentials: 'same-origin', cache: 'no-store', headers: {'X-Requested-With':'XMLHttpRequest'} })
                .then(async resp => { r.body = await resp.text(); })
                .catch(() => { r.body = ''; })
                .finally(() => { r.ready = true; });
              return true;
            })()
        """.trimIndent()
    web.evaluateJavascript(script) { started ->
        if (probe != accountProbeId || isDestroyed) return@evaluateJavascript
        if (started != "true") {
            onDone(false, false)
            return@evaluateJavascript
        }
        var tries = 0
        var finished = false
        fun finish(changed: Boolean, confirmed: Boolean = false) {
            if (finished || isDestroyed) return
            finished = true
            onDone(changed, confirmed)
        }
        fun poll() {
            if (isDestroyed || probe != accountProbeId) return
            if (tries++ > 50) {
                web.evaluateJavascript("delete window.$key", null)
                finish(false)
                return
            }
            web.evaluateJavascript(
                "(() => { const r = window.$key; if (!r || !r.ready) return null; delete window.$key; return r.body || ''; })()",
            ) { raw ->
                if (probe != accountProbeId || isDestroyed) return@evaluateJavascript
                if (raw == null || raw == "null") {
                    web.postDelayed({ poll() }, 200)
                    return@evaluateJavascript
                }
                val body = runCatching { JSONTokener(raw).nextValue()?.toString() }.getOrNull().orEmpty()
                val result = runCatching {
                    val json = JSONObject(body)
                    if (json.optInt("errno", -1) == 0) json.optJSONObject("result") else null
                }.getOrNull()
                val uk = result?.optString("uk").orEmpty()
                val confirmed = uk.matches(Regex("[0-9]{1,24}"))
                verifiedAccount = uk.takeIf { confirmed }.orEmpty()
                verifiedAccountName = if (confirmed) {
                    result?.optString("netdisk_name").orEmpty().ifBlank {
                        result?.optString("username").orEmpty()
                    }
                } else ""
                verifiedAccountAvatar = if (confirmed) result?.optString("avatar_url").orEmpty() else ""
                val changed = confirmed && AccountScope.set(this@probeAccount, uk)
                if (confirmed) controller?.let {
                    it.sendCustomCommand(AudioPlaybackService.SYNC_ACCOUNT, Bundle.EMPTY)
                    renewBackgroundAudio(it)
                }
                if (changed) {
                    videoPage?.close()
                    closeAudioPage()
                    folders.clear()
                    folderPositionsByScreen.clear()
                    tabFolders.clear()
                    tabScroll.clear()
                    favoritesOrigin = Screen.HOME
                    favoriteFolderRootDepth = null
                    screen = Screen.HOME
                    recent = true
                    bdstoken = ""
                    diskIndexCache = null
                    diskSearchFingerprints.clear()
                    courseEntries.clear()
                    courseParentKey = ""
                    pendingQueue = pendingQueue?.takeIf { videoToRestore?.account == verifiedAccount }
                    PlaybackQueueState.clear()
                    toast("已切换账号，数据按账号隔离")
                    setActiveGroup(readActiveSource())
                }
                finish(changed, confirmed)
                verifyPendingDownload()
                if (confirmed) {
                    restoreVideoIfReady()
                    if (!changed) controller?.let {
                        syncAudioAnchor(it)
                        advanceAudioIfEnded(it)
                    }
                }
            }
        }
        poll()
    }
}


internal fun MainActivity.cacheFailure(key: String) {
    if (key.isEmpty()) return
    val label = courseCache.syncLabel(key)
    if (label.isEmpty()) return
    cacheNote = "显示缓存内容 · 上次同步 $label"
    status.text = "${status.text}\n$cacheNote"
}


internal fun MainActivity.loadChildren(
    parent: PanEntry,
    page: Int,
    previousButton: View? = null,
    cacheKey: String = "",
) {
    val key = cacheKey.ifEmpty { "dir:${parent.gid}:${parent.messageId}:${parent.fileId}" }
    val url = PanApi.children(parent, page)
    load(
        url,
        post = true,
        statusHint = if (page == 1 && courseCache.syncLabel(key).isNotEmpty()) {
            "$cacheNote · 正在检查更新"
        } else null,
        onCancelled = { previousButton?.isEnabled = true },
        onFailure = {
            previousButton?.isEnabled = true
            if (page == 1) cacheFailure(key)
        },
        // errno 要自己判断：-3 是群组目录的消息引用失效，需要走人工重定位，
        // 不能像普通错误那样只挂一句「网盘请求失败」。
        acceptAnyErrno = true,
    ) { json ->
        val errno = json.optInt("errno", 0)
        if (errno != 0) {
            previousButton?.isEnabled = true
            if (page == 1 && errno == -3 && parent.isGroupFolder()) {
                showStaleFolder(parent)
            } else {
                status.text = apiError(url, errno, json)
                if (page == 1) cacheFailure(key)
            }
            return@load
        }
        // 用户从群组根手动进入目录时，用这次的新引用把收藏里的旧快照换掉；
        // 从收藏本身进入时新旧相同，replaceByPath 是空操作。
        if (page == 1) favorites.replaceByPath(parent)
        val entries = PanApi.parseChildren(json, parent)
        val hasMore = PanApi.hasMore(json) && entries.isNotEmpty()
        val changed = courseCache.writeIfChanged(key, page, entries, if (hasMore) "more" else "")
        if (changed || !hasMore) courseCache.clearAfter(key, page)
        courseEntries.clear()
        courseEntries.addAll(courseCache.readAll(key))
        cacheNote = "已同步 ${courseCache.syncLabel(key)}"
        renderCourse()
        if (!changed && !toolbarFilterMode()) status.text = "$cacheNote · 无更新"
        renderChildMore(parent, key)
    }
}


private const val STALE_FOLDER_ACTION = "stale-folder-action"
private const val STALE_FOLDER_REMOVE = "stale-folder-remove"


/**
 * 群组目录的 msg_id / fs_id 失效（shareinfo 返回 -3）。
 *
 * 不自动猜目录，也不清缓存：缓存列表继续可看，状态行给一个「去群组重新定位」入口，
 * 让用户自己回到群组根目录找。用户手动进入同名 path 的目录后，loadChildren 成功回调
 * 会用新引用替换收藏快照，下一次从收藏进入就恢复正常。
 */
private fun MainActivity.showStaleFolder(parent: PanEntry) {
    staleFolder = parent
    status.text = "目录引用已失效，群主可能已更新或删除"
    content.findViewWithTag<View>(STALE_FOLDER_ACTION)?.let { content.removeView(it) }
    val action = headAction("去群组重新定位") { relocateToGroup(parent) }
    action.tag = STALE_FOLDER_ACTION
    content.addView(action, 0)
    contentScroll.scrollTo(0, 0)
}


/** 回到该目录所属群组的根目录，由用户手动找到并进入；不自动按文件名猜。 */
private fun MainActivity.relocateToGroup(parent: PanEntry) {
    val sourceId = shareSources()
        .firstOrNull { rawSourceId(it.id) == rawSourceId(parent.gid) }?.id
        ?: parent.gid
    if (sourceId != gid) setActiveGroup(sourceId)
    staleFolder = parent
    favoriteFolderRootDepth = null
    addressBookOpen = false
    screen = Screen.GROUPS
    recent = false
    transferredOnly = false
    folders.clear()
    courseEntries.clear()
    courseParentKey = ""
    contentScroll.scrollTo(0, 0)
    refresh(force = true)
}


/**
 * 群组根加载完成后检查失效目录：找到就提示用户点进去（进入后收藏自动修好）；
 * 当前页没有且还有下一页就提示继续翻；确定没有了才给「移除收藏」。
 */
private fun MainActivity.checkStaleFolderAtRoot(entries: List<PanEntry>, hasMore: Boolean) {
    val stale = staleFolder ?: return
    if (screen != Screen.GROUPS || folders.isNotEmpty()) return
    // 老收藏可能没存 path，没法按 path 判断，只能让用户按名字自己找，不能误报“已不存在”。
    if (stale.path.isBlank()) {
        status.text = "请手动找到「${stale.name}」并进入"
        return
    }
    if (entries.any { it.directory && sameFolderPath(it.path, stale.path) }) {
        status.text = "已找到「${stale.name}」，点它进入即可恢复收藏"
        staleFolder = null
        return
    }
    if (hasMore) {
        status.text = "当前页没有「${stale.name}」，继续加载更多后再找"
        return
    }
    status.text = "「${stale.name}」已不存在，可移除收藏"
    content.findViewWithTag<View>(STALE_FOLDER_REMOVE)?.let { content.removeView(it) }
    val remove = headAction("移除收藏") {
        favorites.removeAll(listOf(stale))
        staleFolder = null
        refresh()
    }
    remove.tag = STALE_FOLDER_REMOVE
    content.addView(remove, 0)
}


internal fun MainActivity.renderChildMore(parent: PanEntry, key: String) {
    val (page, cached) = courseCache.lastPage(key) ?: return
    if (cached.nextCursor.isNullOrEmpty()) return
    val more = headAction("加载更多") {}
    more.setBackgroundResource(R.drawable.bg_load_more)
    more.setTextColor(color(R.color.ink3))
    more.setOnClickListener {
        more.isEnabled = false
        when {
            providerOfSourceId(parent.gid) == SourceProvider.QUARK -> loadQuarkChildren(parent, page + 1, more, key)
            sourceKindOf(gid) == SourceKind.DIRECTORY -> loadBaiduDirectoryChildren(parent, page + 1, more, key)
            else -> loadChildren(parent, page + 1, more, key)
        }
    }
    content.addView(more)
}


internal fun MainActivity.renderSourcePicker() {
    val sources = shareSources()
    val name = sources.firstOrNull { it.id == gid }?.name
    sourceName.text = name ?: "选择文件库"
    sourceButton.contentDescription = name?.let { "切换文件库，当前为 $it" } ?: "选择文件库"
    val monitor = sources.firstOrNull { it.id == homeMonitorId }
    val monitorVisible = isHomeRoot() && monitor != null
    homeMonitorPicker.visibility = if (monitorVisible) View.VISIBLE else View.GONE
    // 目录条与列表行刻意不同构：小图标 + 名称 + 类型 + 「切换」，避免看成两条一样的行。
    dirBarName.text = monitor?.name.orEmpty()
    dirBarMeta.text = monitor?.let { sourceMetaOf(it) }.orEmpty()
    homeMonitorPicker.contentDescription = monitor?.let { "切换首页来源，当前为 ${it.name}" }
    homeMonitorRefresh.visibility = if (monitorVisible) View.VISIBLE else View.GONE
}


internal fun MainActivity.display(entries: List<PanEntry>, preserveMediaFilter: Boolean = false) {
    status.text = when {
        entries.isEmpty() -> "文件库暂无内容"
        toolbarFilterMode() -> ""
        else -> cacheNote
    }
    sectionTitle.text = "文件"
    addFilteredCourseRows(entries, sortable = listSortable(), preserveMediaFilter = preserveMediaFilter)
}
