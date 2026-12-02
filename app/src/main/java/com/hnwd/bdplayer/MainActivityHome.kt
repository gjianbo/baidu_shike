package com.hnwd.bdplayer

import android.app.Dialog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.net.URL

/**
 * 首页的续播和监控目录更新，以及收藏页、播放历史和账号头像。
 */

/** 首页「最近播放」最多展示的条数，避免记录一多就把「当前目录」挤出首屏。 */
private const val HOME_RECENT_LIMIT = 3

internal fun MainActivity.entrySourceName(entry: PanEntry): String =
    if (entry.isDisk) "我的网盘" else shareSources().firstOrNull { it.id == entry.gid }?.name ?: "共享文件库"


internal fun MainActivity.openSourceDirectory(entry: PanEntry) {
    clearSelectionIfActive()
    val target = when {
        entry.isDisk -> Screen.DISK
        else -> Screen.GROUPS
    }
    if (entry.isDisk && diskProvider != entry.provider) {
        setDiskProvider(entry.provider)
        tabFolders.remove(Screen.DISK)
        tabScroll.remove(Screen.DISK)
    }
    if (!entry.isDisk) {
        if (shareSources().none { it.id == entry.gid }) {
            toast("共享来源已移除，请重新关联")
            return
        }
        if (entry.gid != gid) setActiveGroup(entry.gid)
    }
    homeSourceLibraryOpen = false
    if (screen == Screen.FAVORITES) {
        favoriteFolderRootDepth = 1
        favoritesScrollY = contentScroll.scrollY
    }
    addressBookOpen = false
    if (favoriteFolderRootDepth == null) {
        tabFolders[target] = listOf(entry)
        tabScroll[target] = 0
    }
    screen = target
    recent = false
    transferredOnly = false
    folders.clear()
    folders.add(entry)
    courseEntries.clear()
    courseParentKey = ""
    contentScroll.scrollTo(0, 0)
    refresh()
}


internal const val HOME_REFRESH_FAILED = "刷新失败，请重试"

internal fun MainActivity.isHomeRoot() = screen == Screen.HOME && folders.isEmpty()

private fun MainActivity.homeMonitors(): List<ShareSource> =
    shareSources().filter { inferSourceKind(it.id, it.provider) != SourceKind.CONTACT }


/**
 * 星标一个网盘文件夹时，顺手把它登记成「网盘目录」来源。
 *
 * 首页的「当前目录」只从来源里取，而星标只是本机书签 —— 用户收藏了目录却读不到内容，
 * 就是这两套东西没打通。收藏即关注，登记后它既能进目录页签，也能被首页选到。
 */
private fun MainActivity.registerStarredFolder(entry: PanEntry) {
    val id = entry.favoriteDirectorySourceId() ?: return
    val sources = shareSources()
    if (sources.any { it.id == id }) return
    val directoryCount = sources.count {
        it.provider == entry.provider && inferSourceKind(it.id, it.provider) == SourceKind.DIRECTORY
    }
    val limit = if (entry.provider == SourceProvider.QUARK) QUARK_DIRECTORY_LIMIT else MAX_BAIDU_DIR_SOURCES
    if (directoryCount >= limit) return
    saveShareSources(
        sources + ShareSource(
            id = id,
            name = entry.name,
            provider = entry.provider,
            kind = SourceKind.DIRECTORY,
            path = entry.path.trimEnd('/'),
        ),
        gid,
    )
    // 首页还没有目录就直接用它，省掉再点一次「切换」。
    if (homeMonitorId.isEmpty()) applyHomeMonitor(id)
}

internal fun MainActivity.favoriteDirectorySourceIds(): Set<String> = shareSources()
    .filter { inferSourceKind(it.id, it.provider) == SourceKind.DIRECTORY }
    .mapTo(mutableSetOf()) { it.id }

internal fun MainActivity.isEntryFavorite(entry: PanEntry): Boolean =
    favorites.has(entry) || entry.favoriteDirectorySourceId()?.let { it in favoriteDirectorySourceIds() } == true

internal fun MainActivity.setEntriesFavorite(entries: List<PanEntry>, starred: Boolean) {
    if (starred) {
        entries.forEach { registerStarredFolder(it) }
        val registered = favoriteDirectorySourceIds()
        favorites.addAll(entries.filterNot { it.favoriteDirectorySourceId() in registered })
    } else {
        favorites.removeAll(entries)
        removeFavoriteSources(entries.mapNotNull { it.favoriteDirectorySourceId() }.toSet())
    }
}

internal fun MainActivity.clearRemovedDirectoryStars(sourceIds: Set<String>) {
    if (sourceIds.isEmpty()) return
    favorites.removeAll(favorites.all().filter { it.favoriteDirectorySourceId() in sourceIds })
}

internal fun MainActivity.syncHomeMonitor() {
    val prefs = getSharedPreferences("account_scope", Context.MODE_PRIVATE)
    val key = AccountScope.key("home_monitor_id")
    val saved = prefs.getString(key, "").orEmpty()
    // 同一目录可能被登记成「dir-…」和「baidu:dir-…」两条，按 provider + rawId 去重，保留后写入的。
    run {
        val all = shareSources()
        val deduped = all.reversed().distinctBy { it.provider to rawSourceId(it.id) }.reversed()
        if (deduped.size != all.size) saveShareSources(deduped, gid)
    }
    // 早期版本把夸克目录存成了 dir-<path>，而夸克列目录要 fid，这类来源永远读不出内容，直接清掉。
    shareSources()
        .filter { it.provider == SourceProvider.QUARK && rawSourceId(it.id).startsWith(DIR_SOURCE_PREFIX) }
        .takeIf { it.isNotEmpty() }
        ?.let { broken -> saveShareSources(shareSources() - broken.toSet(), gid) }
    // 星标过的网盘文件夹都要登记成目录来源（内部按 id 判重，幂等），
    // 不能只在「一个来源都没有」时才补 —— 少一个就会在切换列表里消失。
    favorites.all().forEach { registerStarredFolder(it) }
    val monitors = homeMonitors()
    val selected = pickHomeMonitor(monitors, saved, gid) { hasActiveSession(it) }
    val next = selected?.id.orEmpty()
    updateHomeMonitorState(next)
    // Startup can restore the prior account before its session has been checked.
    if (next != saved && (selected == null || hasActiveSession(selected.provider))) {
        prefs.edit { putString(key, next) }
    }
}


internal fun MainActivity.chooseHomeMonitor() {
    val monitors = homeMonitors()
    if (monitors.isEmpty()) {
        chooseHomeDirectories()
        return
    }
    val account = AccountScope.current
    showChoiceSheet(
        title = "切换首页目录",
        choices = monitors.map {
            SheetChoice(it.name, meta = sourceMetaOf(it), checked = it.id == homeMonitorId, tag = it.id)
        },
        onSelect = { choice ->
            val id = choice.tag as? String
            if (account == AccountScope.current && id != null && id != homeMonitorId && isHomeRoot()) {
                getSharedPreferences("account_scope", Context.MODE_PRIVATE).edit {
                    putString(AccountScope.key("home_monitor_id"), id)
                }
                refresh(force = true)
            }
        },
        footerActions = listOf("管理收藏目录" to { openFavoriteDirectories() }),
    )
}


internal fun MainActivity.selectFirstHomeSource(sources: List<ShareSource>) {
    val first = sources.firstOrNull { sourceKindOf(it.id) != SourceKind.CONTACT } ?: return
    getSharedPreferences("account_scope", Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("home_monitor_id"), first.id)
    }
}


internal fun MainActivity.refreshHomeMonitor(force: Boolean, cachedFirst: Boolean) {
    updateNowPlaying()
    updateNav()
    title.text = "首页"
    renderHomeSections(allowUnverified = checkingAccount || !ready)
    renderCourseSwitch()
    if (homeMonitorId.isEmpty()) {
        lastRenderedEntries = emptyList()
        status.text = ""
        val empty = column().apply {
            setBackgroundResource(R.drawable.bg_rec_card)
            setPadding(dp(14), dp(16), dp(14), dp(16))
        }
        empty.addView(label("还没有首页目录", 15f).apply { setTypeface(typeface, Typeface.BOLD) })
        empty.addView(label("选择要在首页查看的内容。", 12f))
        val actions = row()
        actions.addView(headAction("选网盘目录") { chooseHomeDirectories() },
            LinearLayout.LayoutParams(0, dp(45), 1f))
        actions.addView(headAction("选百度群组") {
            if (hasActiveSession(SourceProvider.BAIDU)) discoverSources(contacts = false)
            else showLoginDialog()
        }, LinearLayout.LayoutParams(0, dp(45), 1f).apply { marginStart = dp(8) })
        empty.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        content.addView(empty)
        return
    }
    val key = sourceRootCacheKey(homeMonitorId)
    val snapshotKey = "recent:$homeMonitorId"
    val page = courseCache.readPage(key, 1)
    val group = isBaiduAddressSource(homeMonitorId)
    val provider = currentPageProvider()
    val connected = hasActiveSession(provider)
    cacheNote = if (page == null) "" else "上次同步 ${courseCache.syncLabel(key)}"
    val cached = courseCache.readAll(key)
    val directoryCache = when {
        group -> cached
        page == null -> courseCache.readPage(snapshotKey, 1)?.entries.orEmpty()
        else -> cached.sortedByDescending { it.modifiedAt }
    }
    renderHomeMonitorEntries(directoryCache)
    if (group && connected) renderHomeGroupMore(homeMonitorId, key)
    renderHomeUpdateButton()
    status.text = when {
        !connected && provider == SourceProvider.BAIDU && (checkingAccount || !ready) ->
            listOf(cacheNote, "正在确认网盘账号…").filter(String::isNotEmpty).joinToString(" · ")
        !connected -> if (provider == SourceProvider.QUARK) "请先登录夸克网盘" else "请先登录百度网盘"
        cachedFirst && page != null -> if (cached.isEmpty()) "目录暂无内容" else cacheNote
        !force && !homeCheckInFlight && page != null &&
            System.currentTimeMillis() - lastHomeCheckAt < HOME_RECHECK_COOLDOWN_MS ->
            if (cached.isEmpty()) "目录暂无内容" else cacheNote
        else -> "正在检查目录更新…"
    }
    if (!connected) {
        if (provider == SourceProvider.QUARK || (ready && !checkingAccount)) {
            content.addView(headAction("前往账号设置") { showScreen(Screen.SETTINGS) })
        }
        return
    }
    // 命中缓存不再走 startHomeCheck 时，单独补一次群组「最近更新」检测（自带节流）。
    if (cachedFirst && page != null) {
        if (!homeCheckInFlight) checkGroupUpdates(homeMonitorId)
        return
    }
    if (!force && (homeCheckInFlight || (page != null &&
            System.currentTimeMillis() - lastHomeCheckAt < HOME_RECHECK_COOLDOWN_MS))) {
        if (!homeCheckInFlight) checkGroupUpdates(homeMonitorId)
        return
    }
    startHomeCheck()
}


private fun MainActivity.renderHomeMonitorEntries(entries: List<PanEntry>) {
    homeDisplayedEntries = entries
    lastRenderedEntries = entries
    content.removeAllViews()
    if (entries.isNotEmpty()) {
        // 列表不再套卡片描边：与网盘文件列表同一种形态，行靠分隔线切分即可。
        val rows = column()
        extendPlaybackQueue(entries)
        addCourseRows(rows, entries, playbackEntries = entries)
        content.addView(rows)
    }
}


internal fun MainActivity.requestBrowseRefresh() {
    if (isHomeRoot()) {
        val feedback = homeRefreshFeedback ?: return
        if (feedback.refreshing || homeMonitorId.isEmpty()) return
        if (hasActiveSession()) {
            startHomeCheck(onRefresh = feedback.begin())
            return
        }
        if (currentPageProvider() == SourceProvider.QUARK) {
            feedback.showResult("请先登录夸克网盘")
            return
        }
    }
    when {
        currentPageProvider() == SourceProvider.QUARK || hasActiveSession() -> refresh(force = true)
        ready && !checkingAccount -> verifyAndRefresh(force = true)
        !ready -> showApp()
    }
}


private fun homeRefreshMessage(added: List<PanEntry>?): String {
    if (added == null) return "同步完成"
    if (added.isEmpty()) return "没有新内容"
    return "发现 ${added.size} 条新内容"
}


private fun MainActivity.startHomeCheck(onRefresh: ((String?) -> Unit)? = null) {
    val sourceId = homeMonitorId
    val cacheKey = "recent:$sourceId"
    val checkToken = ++homeCheckToken
    homeCheckInFlight = true
    when {
        providerOfSourceId(sourceId) == SourceProvider.QUARK ||
            inferSourceKind(sourceId, providerOfSourceId(sourceId)) == SourceKind.DIRECTORY ->
            startDirectoryHomeCheck(sourceId, cacheKey, checkToken, onRefresh)
        else -> startGroupHomeCheck(sourceId, cacheKey, checkToken, onRefresh)
    }
}

/** 群组文件库独立于动态消息，后续页面仍在首页加载。 */
private fun MainActivity.startGroupHomeCheck(
    sourceId: String,
    cacheKey: String,
    checkToken: Int,
    onRefresh: ((String?) -> Unit)?,
) {
    val rootKey = sourceRootCacheKey(sourceId)
    loadHomeGroupPage(sourceId, rootKey, 1, "", { checkToken == homeCheckToken }, {
        if (checkToken == homeCheckToken) homeCheckInFlight = false
        onRefresh?.invoke(null)
    }, {
        failHomeMonitorCheck(rootKey, onRefresh)
    }) {
        load(
            PanApi.recent(sourceId),
            onCancelled = {
                if (checkToken == homeCheckToken) homeCheckInFlight = false
                onRefresh?.invoke(null)
            },
            onFailure = {
                homeCheckInFlight = false
                onRefresh?.invoke("目录已同步，更新读取失败")
            },
            requestCurrent = { checkToken == homeCheckToken },
        ) { json ->
            val fresh = PanApi.parseRecent(json)
            val previous = courseCache.readPage(cacheKey, 1)
            val known = previous?.entries.orEmpty().mapTo(HashSet(), ::entryKey)
            val added = if (previous == null) emptyList() else fresh.filter { entryKey(it) !in known }
            courseCache.writeNewFirst(cacheKey, 1, fresh)
            homeCheckInFlight = false
            lastHomeCheckAt = System.currentTimeMillis()
            recordHomeUpdates(sourceId, added)
            onRefresh?.invoke(homeRefreshMessage(added))
        }
    }
}

private fun MainActivity.loadHomeGroupPage(
    source: String,
    key: String,
    pageNumber: Int,
    cursor: String,
    current: () -> Boolean,
    cancelled: () -> Unit,
    failed: () -> Unit,
    loaded: () -> Unit = {},
) {
    load(
        PanApi.roots(source, cursor),
        post = rootNeedsPost(sourceKindOf(source)),
        onCancelled = cancelled,
        onFailure = failed,
        requestCurrent = { isHomeRoot() && homeMonitorId == source && current() },
    ) { json ->
        val next = nextRootCursor(json, source, cursor)
        val changed = courseCache.writeIfChanged(key, pageNumber, PanApi.parseRoots(json, source), next)
        if (changed || next.isEmpty()) courseCache.clearAfter(key, pageNumber)
        val entries = courseCache.readAll(key)
        val scrollY = contentScroll.scrollY
        renderHomeMonitorEntries(entries)
        renderHomeGroupMore(source, key)
        scrollAfterLayout(scrollY)
        status.text = if (entries.isEmpty()) "目录暂无内容" else "已同步 ${courseCache.syncLabel(key)}"
        loaded()
    }
}

private fun MainActivity.renderHomeGroupMore(source: String, key: String) {
    val (pageNumber, page) = courseCache.lastPage(key) ?: return
    val cursor = page.nextCursor?.takeIf(String::isNotEmpty) ?: return
    val more = headAction("加载更多") {}
    more.setOnClickListener {
        if (homeCheckInFlight) {
            toast("正在同步目录")
            return@setOnClickListener
        }
        more.isEnabled = false
        loadHomeGroupPage(source, key, pageNumber + 1, cursor, { true },
            { more.isEnabled = true },
            { more.isEnabled = true; status.text = HOME_REFRESH_FAILED })
    }
    content.addView(more)
}

private fun MainActivity.startDirectoryHomeCheck(
    sourceId: String,
    cacheKey: String,
    checkToken: Int,
    onRefresh: ((String?) -> Unit)?,
) {
    if (providerOfSourceId(sourceId) == SourceProvider.QUARK) {
        startQuarkHomeCheck(sourceId, cacheKey, checkToken, onRefresh)
    } else {
        startBaiduDirectoryHomeCheck(sourceId, cacheKey, checkToken, onRefresh)
    }
}


internal fun MainActivity.failHomeMonitorCheck(cacheKey: String, onRefresh: ((String?) -> Unit)?) {
    homeCheckInFlight = false
    status.text = HOME_REFRESH_FAILED
    cacheFailure(cacheKey)
    if (isHomeRoot() && homeDisplayedEntries.isEmpty()) {
        content.removeAllViews()
        content.addView(headAction("重试") { refresh(force = true) })
    }
    onRefresh?.invoke(HOME_REFRESH_FAILED)
}


/** 夸克目录分页读取第一层后，按修改时间生成更新列表。 */
private fun MainActivity.startQuarkHomeCheck(
    sourceId: String,
    cacheKey: String,
    checkToken: Int,
    onRefresh: ((String?) -> Unit)?,
) {
    val request = ++requestId
    AppIo.execute {
        val result = runCatching {
            val session = QuarkPersonalDrive.openSession() ?: throw QuarkLoginRequired()
            // 夸克的目录来源 id 里存的是 fid（pdir_fid 才是 list 的参数），不是路径。
            val directory = rawSourceId(sourceId)
            val pages = mutableListOf<DrivePage<QuarkFile>>()
            val ids = HashSet<String>()
            var pageNumber = 1
            do {
                check(request == requestId) { "已取消目录刷新" }
                val page = session.execute(session.list(directory, pageNumber++, 100))
                val previousSize = ids.size
                page.items.forEach { ids.add(it.id) }
                check(!page.hasMore || ids.size > previousSize) { "夸克未返回下一页文件" }
                pages.add(page)
            } while (page.hasMore)
            pages
        }
        runOnUiThread {
            if (checkToken != homeCheckToken || request != requestId || isDestroyed || isFinishing) {
                if (checkToken == homeCheckToken) homeCheckInFlight = false
                onRefresh?.invoke(null)
                return@runOnUiThread
            }
            result.onSuccess { pages ->
                val rootKey = sourceRootCacheKey(sourceId)
                pages.forEachIndexed { index, page ->
                    val entries = page.items.map { quarkEntry(it, sourceId) }
                    courseCache.writeIfChanged(rootKey, index + 1, entries, if (page.hasMore) "more" else "")
                }
                courseCache.clearAfter(rootKey, pages.size)
                val recent = courseCache.readAll(rootKey).sortedByDescending { it.modifiedAt }
                applyHomeRecentEntries(recent, cacheKey, onRefresh)
            }.onFailure {
                failHomeMonitorCheck(cacheKey, onRefresh)
            }
        }
    }
}


internal fun MainActivity.maybeCheckHomeInBackground() {
    if (!isHomeRoot() || homeMonitorId.isEmpty() || homeCheckInFlight ||
        homeRefreshFeedback?.refreshing == true ||
        inferSourceKind(homeMonitorId, currentPageProvider()) == SourceKind.CONTACT
    ) return
    if (!hasActiveSession()) return
    if (System.currentTimeMillis() - lastHomeCheckAt < HOME_RECHECK_COOLDOWN_MS) return
    if (courseCache.readPage(sourceRootCacheKey(homeMonitorId), 1) == null) return
    startHomeCheck()
}


internal fun MainActivity.applyHomeRecentEntries(
    fresh: List<PanEntry>,
    cacheKey: String,
    onRefresh: ((String?) -> Unit)?,
) {
    homeCheckInFlight = false
    lastHomeCheckAt = System.currentTimeMillis()
    val added = directoryUpdates(fresh, courseCache.readDirectoryVersions(cacheKey))
    courseCache.writeRecentDirectory(cacheKey, fresh)
    val scrollY = contentScroll.scrollY
    if (fresh != homeDisplayedEntries) {
        renderHomeMonitorEntries(fresh)
        scrollAfterLayout(scrollY)
    }
    cacheNote = "已同步 ${courseCache.syncLabel(cacheKey)}"
    status.text = if (fresh.isEmpty()) "目录暂无内容" else cacheNote
    recordHomeUpdates(cacheKey.removePrefix("recent:"), added)
    onRefresh?.invoke(homeRefreshMessage(added))
}

private fun MainActivity.recordHomeUpdates(sourceId: String, entries: List<PanEntry>) {
    if (entries.isNotEmpty()) {
        val key = AccountScope.key(sourceId)
        val old = homeUpdates[key].orEmpty()
        val detectedAt = System.currentTimeMillis()
        homeUpdates[key] = (entries.map { it to detectedAt } + old).distinctBy { entryKey(it.first) }
    }
    renderHomeUpdateButton()
}

internal fun MainActivity.clearHomeUpdatePrompt() {
    shell.findViewById<View>(R.id.homeUpdates).visibility = View.GONE
}

/** 更新入口对应的来源：首页取关注来源，群组文件库根页取当前群组，其余页面无。 */
private fun MainActivity.updateSourceId(): String = when {
    isHomeRoot() -> homeMonitorId
    screen == Screen.GROUPS && !addressBookOpen && folders.isEmpty() && sourceKindOf(gid) == SourceKind.GROUP -> gid
    else -> ""
}

internal fun MainActivity.renderHomeUpdateButton() {
    val source = updateSourceId()
    val banner = shell.findViewById<View>(R.id.homeUpdates)
    if (source.isEmpty()) {
        banner.visibility = View.GONE
        return
    }
    val key = AccountScope.key(source)
    val pending = homeUpdates[key].orEmpty()
    val group = sourceKindOf(source) == SourceKind.GROUP
    // 群组只要存在最近更新内容就给出入口，检测到新条目时再带上计数。
    val known = if (group) courseCache.readPage("recent:$source", 1)?.entries.orEmpty() else emptyList()
    val shift = shareSources().firstOrNull { it.id == source }
    val kindLabel = shift?.let { sourceKindShortLabel(it) } ?: if (group) "群组" else ""
    val state = updateBannerState(pending.size, known.size, group, kindLabel)
    banner.visibility = if (state.visible) View.VISIBLE else View.GONE
    banner.findViewById<TextView>(R.id.updateTitle).text = state.title
    banner.findViewById<TextView>(R.id.updateMeta).text = state.meta
    banner.setOnClickListener { showHomeUpdates(key, source) }
}

/**
 * 群组文件库的「最近更新」检测：根目录加载完成后串行发起，避免与列表请求抢 lane。
 * 首次拉取没有基线，只写缓存不报更新；之后对比缓存得出新增条目。
 */
internal fun MainActivity.checkGroupUpdates(
    sourceId: String,
    force: Boolean = false,
    onDone: ((String?) -> Unit)? = null,
) {
    if (sourceId.isEmpty() || sourceKindOf(sourceId) != SourceKind.GROUP) {
        onDone?.invoke(null)
        return
    }
    val account = AccountScope.current
    val scopedSource = AccountScope.key(sourceId, account)
    if (!hasActiveSession(SourceProvider.BAIDU) || updateSourceId() != sourceId ||
        (updateCheckInFlight?.let { it.first == scopedSource && it.second == requestId } == true)
    ) {
        onDone?.invoke(null)
        return
    }
    val now = System.currentTimeMillis()
    if (!force && now - (updateCheckAt[scopedSource] ?: 0L) < HOME_RECHECK_COOLDOWN_MS) {
        onDone?.invoke(null)
        return
    }
    val request = scopedSource to (requestId + 1)
    updateCheckInFlight = request
    fun finish() {
        if (updateCheckInFlight === request) updateCheckInFlight = null
    }
    val key = "recent:$sourceId"
    load(
        PanApi.recent(sourceId),
        onCancelled = {
            finish()
            onDone?.invoke(null)
        },
        onFailure = {
            finish()
            onDone?.invoke("更新读取失败，请稍后重试")
        },
        requestCurrent = {
            updateCheckInFlight === request && AccountScope.current == account && updateSourceId() == sourceId
        },
    ) { json ->
        finish()
        val fresh = runCatching { PanApi.parseRecent(json) }.getOrNull()
        if (fresh == null) {
            onDone?.invoke("更新读取失败，请稍后重试")
            return@load
        }
        val previous = courseCache.readPage(key, 1)
        val known = previous?.entries.orEmpty().mapTo(HashSet(), ::entryKey)
        val added = if (previous == null) emptyList() else fresh.filter { entryKey(it) !in known }
        courseCache.writeNewFirst(key, 1, fresh)
        updateCheckAt[scopedSource] = System.currentTimeMillis()
        recordHomeUpdates(sourceId, added)
        onDone?.invoke(if (added.isEmpty()) "已是最新" else "发现 ${added.size} 条新内容")
    }
}

/**
 * 最近更新条目的长按菜单。
 *
 * 「跳到所在目录」按条目自己的 path 算父目录再进去，不是无脑回到来源根 ——
 * 群组与百度目录来源的 path 是完整路径，深层文件也能精确落到所在文件夹；
 * 夸克条目只存文件名，取不到父目录时才回落到来源根。
 * 群组条目多给一个「转存到网盘」，因为它不在任何网盘目录里。
 */
private fun MainActivity.showRecentEntryActions(
    entry: PanEntry,
    sourceId: String,
    playback: List<PanEntry>,
    pool: List<PanEntry>,
) {
    val source = shareSources().firstOrNull { it.id == sourceId }
    val starred = isEntryFavorite(entry)
    val choices = buildList {
        add(SheetChoice("打开", meta = if (entry.directory) "进入文件夹" else "", tag = "open"))
        if (source != null) add(SheetChoice("跳到所在目录", meta = source.name, tag = "jump"))
        if (DownloadLogic.canDownload(entry)) add(SheetChoice("下载", tag = "download"))
        if (groupTransferBatches(listOf(entry)).isNotEmpty()) {
            add(SheetChoice("转存到网盘", meta = "保存到拾课转存", tag = "transfer"))
        }
        add(SheetChoice(if (starred) "取消收藏" else "收藏", tag = "star"))
        add(SheetChoice("详情", tag = "detail"))
    }
    showChoiceSheet(
        title = entry.name,
        subtitle = recentEntryFolder(entry.path, entry.name),
        choices = choices,
        onSelect = { choice ->
            when (choice.tag) {
                "open" -> openEntry(entry, playback, currentPlaybackListKey())
                "jump" -> jumpToEntryFolder(entry, source, pool)
                "download" -> downloads.start(listOf(entry))
                "transfer" -> diskWrites.promptTransfer(listOf(entry))
                "star" -> {
                    toggleFavorite(entry)
                    renderHomeUpdateButton()
                }
                "detail" -> showEntryDetail(entry)
            }
        },
    )
}


/**
 * 跳到条目所在的文件夹。
 *
 * 群组 / 夸克的子目录要靠父目录的 fileId 才能列，而条目只带 path —— 所以优先在**最近更新列表里
 * 找路径最深的祖先目录**（那份列表本身就带 fileId，比如「01.更新中的栏目」），跳进去比回到根近。
 * 列表里没有这样的祖先时：百度目录来源可以按 path 直接列；其余退回来源根。
 *
 * @param pool 最近更新的全部条目（不受当前筛选影响），用来找祖先目录。
 */
private fun MainActivity.jumpToEntryFolder(
    entry: PanEntry,
    source: ShareSource?,
    pool: List<PanEntry>,
) {
    if (source == null) return
    val parentPath = entry.path.substringBeforeLast('/', "").trimEnd('/')
    val ancestor = if (parentPath.isEmpty()) {
        null
    } else {
        pool.filter { candidate ->
            candidate.directory && candidate.fileId.isNotEmpty() && candidate.path.isNotEmpty() &&
                parentPath.startsWith(candidate.path.trimEnd('/')) && candidate.path != entry.path
        }.maxByOrNull { it.path.length }
    }
    if (ancestor != null) {
        openSourceDirectory(ancestor)
        return
    }
    // 百度目录来源列目录只认 path，可以直接定位到父目录。
    val pathLocatable = source.provider == SourceProvider.BAIDU &&
        sourceKindOf(source.id) == SourceKind.DIRECTORY
    if (pathLocatable && parentPath.isNotEmpty() && parentPath != entry.path) {
        openSourceDirectory(
            entry.copy(
                name = parentPath.substringAfterLast('/').ifEmpty { source.name },
                path = parentPath,
                directory = true,
                fileId = "",
            ),
        )
        return
    }
    // 兜底：同来源就停在当前目录栈，否则回来源根。
    if (source.id == gid || source.id == homeMonitorId) {
        val target = if (entry.isDisk) Screen.DISK else Screen.GROUPS
        if (screen == target && favoriteFolderRootDepth != null) {
            refresh()
            return
        }
        if (entry.isDisk && diskProvider != entry.provider) setDiskProvider(entry.provider)
        tabFolders[target] = folders.toList()
        tabScroll[target] = contentScroll.scrollY
        showScreen(target)
        return
    }
    openFavoriteDirectory(source)
}


private fun MainActivity.showHomeUpdates(key: String, source: String) {
    fun loadEntries(): List<Pair<PanEntry, Long>> = homeUpdates[key].orEmpty().ifEmpty {
        // 群组只显示入口、没有新条目时，直接展示已知的最近更新列表。
        courseCache.readPage("recent:$source", 1)?.entries.orEmpty().map {
            it to if (it.modifiedAt in 1 until 10_000_000_000L) it.modifiedAt * 1_000 else it.modifiedAt
        }
    }.sortedByDescending { it.second }
    var entries = loadEntries()
    val account = AccountScope.current
    val shift = shareSources().firstOrNull { it.id == source }
    val kindLabel = shift?.let { sourceKindShortLabel(it) }
        ?: if (sourceKindOf(source) == SourceKind.GROUP) "群组" else ""
    val view = layoutInflater.inflate(R.layout.dialog_recent_updates, null, false)
    val dialog = Dialog(this)
    fun contextCurrent() = account == AccountScope.current && updateSourceId() == source

    val subtitle = view.findViewById<TextView>(R.id.recentSubtitle)
    val list = view.findViewById<ListView>(R.id.recentList)
    val empty = view.findViewById<TextView>(R.id.recentEmpty)
    val readAll = view.findViewById<TextView>(R.id.recentReadAll)
    val filters = view.findViewById<LinearLayout>(R.id.recentFilters)
    val chips = linkedMapOf<MediaFilter, TextView>()
    var rows: List<RecentUpdateRow> = emptyList()
    var playback: List<PanEntry> = emptyList()
    // getView 会被反复调用（200 条的列表滚动一次就是几百次），这里缓存一份集合，
    // 逐行只做 in 查找 —— 与 addCourseRows 的做法一致。星标切换后重算（低频）。
    var favoriteKeys = favorites.all().map(::entryKey).toSet()
    var favoriteDirs = favoriteDirectorySourceIds()
    fun isStarredNow(entry: PanEntry): Boolean =
        entryKey(entry) in favoriteKeys ||
            entry.favoriteDirectorySourceId()?.let { it in favoriteDirs } == true
    val todayStart = dayStartOf(System.currentTimeMillis())
    val yesterdayStart = dayStartOf(todayStart - 1)
    val dayKey: (Long) -> Long = ::dayStartOf
    val dayLabel: (Long) -> String = { recentDayLabel(it, todayStart, yesterdayStart) }

    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is RecentUpdateRow.DayHeader) 0 else 1
        override fun isEnabled(position: Int) = rows[position] is RecentUpdateRow.EntryRow
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            when (val row = rows[position]) {
                is RecentUpdateRow.DayHeader -> {
                    val cell = convertView ?: layoutInflater.inflate(R.layout.item_recent_day, parent, false)
                    (cell as TextView).text = recentDayTitle(row.label, row.count)
                    cell
                }
                is RecentUpdateRow.EntryRow -> {
                    val cell = convertView ?: layoutInflater.inflate(R.layout.item_recent_update, parent, false)
                    val entry = row.entry
                    paintMediaIcon(cell.findViewById(R.id.recentIcon), PanApi.kindOf(entry), entry.directory)
                    cell.findViewById<TextView>(R.id.recentName).text = entry.name
                    cell.findViewById<TextView>(R.id.recentMeta).text = recentEntryMeta(
                        mediaKindLabel(PanApi.kindOf(entry), entry.directory, formatOf(entry)),
                        recentClock(row.detectedAt),
                    )
                    cell.findViewById<TextView>(R.id.recentSource).text =
                        "来源 " + recentEntryFolder(entry.path, entry.name)
                    val star = cell.findViewById<ImageView>(R.id.recentStar)
                    paintFavorite(star, isStarredNow(entry))
                    star.setOnClickListener {
                        if (contextCurrent() && hasVerifiedAccount()) {
                            val nowStarred = toggleFavorite(entry)
                            favoriteKeys = favorites.all().map(::entryKey).toSet()
                            favoriteDirs = favoriteDirectorySourceIds()
                            paintFavorite(star, nowStarred)
                        }
                    }
                    // 长按监听会让 cell 变成 longClickable，View.onTouchEvent 返回 true 后
                    // ListView 收不到事件，onItemClick 就不会触发 —— 所以点击也交给 cell 自己处理。
                    cell.setOnClickListener {
                        if (!contextCurrent()) return@setOnClickListener
                        // 音频/视频要先取播放地址（1~3 秒）。这期间不关弹层，只在副标题给个提示，
                        // 等播放页真正起来时由播放侧 dismiss —— 否则关掉弹层会露出底层页面，
                        // 看起来像「点播放跳回首页」。目录/文档/图片没有等待期，照旧立即关闭。
                        val kind = PanApi.kindOf(entry)
                        val waitsForPlayer = kind == MediaKind.AUDIO || kind == MediaKind.VIDEO
                        if (!waitsForPlayer) dialog.dismiss()
                        openEntry(entry, playback, currentPlaybackListKey())
                        if (waitsForPlayer) {
                            browseDialogHint?.invoke(
                                if (kind == MediaKind.AUDIO) "正在获取播放地址…" else "正在获取播放清单…",
                            )
                        }
                    }
                    cell.setOnLongClickListener {
                        if (!contextCurrent()) return@setOnLongClickListener true
                        dialog.dismiss()
                        showRecentEntryActions(entry, source, playback, entries.map { it.first })
                        true
                    }
                    cell.findViewById<View>(R.id.recentDivider).visibility =
                        if (position == rows.lastIndex) View.GONE else View.VISIBLE
                    cell
                }
            }
    }
    list.adapter = adapter

    var activeFilter = MediaFilter.ALL

    // 播放提示会临时改写副标题，恢复时要拿回原来的计数文案。
    var baseSubtitle: CharSequence? = null
    browseDialogHint = { hint ->
        if (dialog.isShowing) {
            if (hint == null) {
                baseSubtitle?.let { subtitle.text = it }
                baseSubtitle = null
            } else {
                if (baseSubtitle == null) baseSubtitle = subtitle.text
                subtitle.text = hint
            }
        }
    }

    fun render(filter: MediaFilter) {
        activeFilter = filter
        baseSubtitle = null
        chips.forEach { (kind, chip) -> setTabActive(chip, kind == filter) }
        val shown = entries.filter { filter.includes(PanApi.kindOf(it.first)) }
        playback = shown.map { it.first }
        rows = recentUpdateRows(shown, dayKey, dayLabel)
        subtitle.text = recentUpdateSubtitle(shift?.name.orEmpty(), kindLabel, shown.size)
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }

    MediaFilter.entries.forEach { filter ->
        val chip = headAction(filter.label) { render(filter) }
        chips[filter] = chip
        filters.addView(chip, LinearLayout.LayoutParams(-2, dp(44)).apply {
            marginEnd = dp(5)
            marginStart = if (filter == MediaFilter.ALL) 0 else dp(5)
        })
    }

    // 点击由 item 自己的 OnClickListener 处理（见 getView），这里不再重复注册。
    readAll.setOnClickListener {
        if (!contextCurrent()) return@setOnClickListener
        val displayed = entries.toSet()
        val remaining = homeUpdates[key].orEmpty().filterNot { it in displayed }
        if (remaining.isEmpty()) homeUpdates.remove(key) else homeUpdates[key] = remaining
        renderHomeUpdateButton()
        readAll.text = "已读"
        readAll.isEnabled = false
    }
    view.findViewById<ImageView>(R.id.recentClose).setOnClickListener { dialog.dismiss() }
    // 下拉刷新：群组直接重新拉一次最近更新；首页关注的是网盘目录时走目录检测。
    val swipe = view.findViewById<SwipeRefreshLayout>(R.id.recentRefresh)
    swipe.setColorSchemeColors(color(R.color.accentInk))
    swipe.setProgressBackgroundColorSchemeColor(color(R.color.surface))
    // 系统刷新圈固定画在容器顶部、不推开子视图，所以刷新期间给列表补一段等高的上内边距，
    // 否则圆圈会压住第一行的标题。
    val listTop = list.paddingTop
    val refreshBand = dp(46)
    fun reserveBand(active: Boolean) {
        val target = if (active) listTop + refreshBand else listTop
        if (list.paddingTop != target) list.setPadding(list.paddingLeft, target, list.paddingRight, list.paddingBottom)
    }
    swipe.setOnRefreshListener {
        if (!contextCurrent() || !hasActiveSession(providerOfSourceId(source))) {
            swipe.isRefreshing = false
            return@setOnRefreshListener
        }
        fun finish(message: String?) {
            swipe.isRefreshing = false
            reserveBand(false)
            if (isDestroyed || isFinishing || !contextCurrent()) return
            // 刷新后重新取一遍：有新条目时 homeUpdates 已带上它们，否则回落到缓存列表。
            entries = loadEntries()
            render(activeFilter)
            if (message != null) toast(message)
        }
        when {
            sourceKindOf(source) == SourceKind.GROUP -> {
                reserveBand(true)
                checkGroupUpdates(source, force = true) { finish(it) }
            }
            isHomeRoot() && !homeCheckInFlight -> {
                reserveBand(true)
                startHomeCheck(onRefresh = { finish(it) })
            }
            else -> {
                swipe.isRefreshing = false
                toast("当前来源暂不支持刷新")
            }
        }
    }
    // 已经站在同一个群组文件库的根目录上时，就不再给「打开目录」这个原地跳转。
    val alreadyThere = screen == Screen.GROUPS && folders.isEmpty() && updateSourceId() == source
    view.findViewById<View>(R.id.recentFooter).visibility = if (alreadyThere) View.GONE else View.VISIBLE
    view.findViewById<TextView>(R.id.recentOpenDir).setOnClickListener {
        if (!contextCurrent()) return@setOnClickListener
        dialog.dismiss()
        if (gid != source) setActiveGroup(source)
        tabFolders.remove(Screen.GROUPS)
        tabScroll.remove(Screen.GROUPS)
        addressBookOpen = false
        showScreen(Screen.GROUPS)
        homeSourceLibraryOpen = true
    }
    render(MediaFilter.ALL)
    showBrowseDialog(dialog, view)
}

private fun MainActivity.showBrowseDialog(dialog: Dialog, view: View) {
    browsePageDialog?.dismiss()
    browsePageDialog = dialog
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setContentView(centeredContent(view))
    dialog.setOnDismissListener {
        if (browsePageDialog === dialog) {
            browsePageDialog = null
            browseDialogHint = null
        }
    }
    dialog.window?.setBackgroundDrawable(color(R.color.bg).toDrawable())
    dialog.show()
    sizeBrowsePage(dialog)
}

internal fun MainActivity.sizeBrowsePage(dialog: Dialog) {
    val wide = navigationLayout != MainNavigationLayout.BOTTOM
    dialog.window?.apply {
        clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        if (wide) addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        else clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        setGravity(if (wide) Gravity.END or Gravity.TOP else Gravity.CENTER)
        val width = if (wide && shell.width > 0) shell.width else WindowManager.LayoutParams.MATCH_PARENT
        setLayout(width, WindowManager.LayoutParams.MATCH_PARENT)
    }
}


internal fun MainActivity.resumeFromHistory(entry: PanEntry, replay: Boolean = false) {
    playbackDirectory(entry, null)?.let { (queueKey, queue) ->
        openEntry(entry, queue, queueKey, replay)
        return
    }
    val listKey = PlaybackQueueState.listKey
    val directoryQueue = PlaybackQueueState.sourceEntries.filter {
        it.origin == entry.origin && it.gid == entry.gid
    }
    val isDirectory = listKey == "G:${entry.gid}" ||
        listKey?.startsWith("G:${entry.gid}:") == true ||
        listKey?.startsWith("D:") == true
    if (isDirectory && directoryQueue.any { sameEntry(it, entry) }) {
        openEntry(entry, directoryQueue, listKey, replay)
    } else {
        openEntry(entry, listOf(entry), replay = replay)
    }
}


/**
 * 首页「最近播放」与播放历史页共用的记录集合：已完成与未完成混在一起，按最近播放倒序。
 * 刚打开就退出产生的零进度记录（未完成且 seconds<=0）没有续播价值，直接过滤，
 * 这样首页、历史页与清空统计用的是同一口径。
 */
internal fun MainActivity.currentHistoryItems(): List<AudioHistoryItem> =
    (audioHistory.recentAcrossGroups() + videoHistory.recentAcrossGroups())
        .filter { it.completed || it.seconds > 0 }
        .sortedByDescending { it.updatedAt }


internal fun MainActivity.historyMeta(item: AudioHistoryItem, sourceNames: Map<String, String>): String {
    val isVideo = PanApi.kindOf(item.entry) == MediaKind.VIDEO
    val progress: String? = when {
        item.completed -> if (isVideo) "已看完" else "已听完"
        item.seconds > 0 -> "${if (isVideo) "看到" else "听到"} ${formatAudioTime(item.seconds)}"
        else -> null
    }
    val source = if (item.entry.isDisk) "我的网盘" else sourceNames[item.entry.gid]
    return listOfNotNull(source, progress).joinToString(" · ")
}


internal fun MainActivity.renderHomeSections(allowUnverified: Boolean = false) {
    historyPanel.removeAllViews()
    if (!isHomeRoot()) return
    historyRefreshPending = false
    val recentItems = if (hasVerifiedAccount() || (allowUnverified && AccountScope.current.isNotEmpty())) {
        currentHistoryItems().take(HOME_RECENT_LIMIT)
    } else emptyList()
    val header = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(10))
        addView(TextView(this@renderHomeSections).apply {
            text = "最近播放"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(color(R.color.ink))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(this@renderHomeSections).apply {
            text = "播放历史 ›"
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(36)
            setPadding(dp(8), 0, 0, 0)
            setTextColor(color(R.color.accentInk))
            setBackgroundResource(android.R.drawable.list_selector_background)
            isFocusable = true
            setOnClickListener { showPlayHistory() }
        })
    }
    historyPanel.addView(header)
    if (recentItems.isEmpty()) {
        historyPanel.addView(label("暂无播放记录", 13f))
        return
    }
    val resumeList = column().apply { setBackgroundResource(R.drawable.bg_rec_card) }
    recentItems.forEach { item ->
        val isVideo = PanApi.kindOf(item.entry) == MediaKind.VIDEO
        val card = layoutInflater.inflate(R.layout.view_rec_card, resumeList, false)
        card.findViewById<ImageView>(R.id.recIcon).apply {
            setImageResource(if (isVideo) R.drawable.ic_video else R.drawable.ic_music)
            setBackgroundResource(if (isVideo) R.drawable.bg_fmt_video else R.drawable.bg_fmt_audio)
            setColorFilter(color(R.color.accentInk))
        }
        val name = card.findViewById<TextView>(R.id.recName)
        name.text = item.entry.name
        card.findViewById<TextView>(R.id.recMeta).text = when {
            item.completed -> if (isVideo) "已看完" else "已听完"
            item.duration > 0 -> "${formatAudioTime(item.seconds)} / ${formatAudioTime(item.duration)}"
            else -> "${if (isVideo) "看到" else "听到"} ${formatAudioTime(item.seconds)}"
        }
        card.findViewById<android.widget.ProgressBar>(R.id.recProgress).apply {
            visibility = if (item.duration > 0) View.VISIBLE else View.GONE
            progress = item.progressPercent
        }
        // 首条不再单独放大：播放按钮、标题字号、行高与其余条目保持一致。
        card.setOnClickListener { resumeFromHistory(item.entry, replay = item.completed) }
        resumeList.addView(card)
    }
    historyPanel.addView(resumeList)
}


internal fun MainActivity.showPlayHistory() {
    val account = AccountScope.current
    fun historyItems() = if (hasVerifiedAccount()) currentHistoryItems() else emptyList()
    var items = historyItems()
    val sourceNames = shareSources().associate { it.id to it.name }
    val view = layoutInflater.inflate(R.layout.dialog_play_history, null, false)
    val subtitle = view.findViewById<TextView>(R.id.historySubtitle)
    fun updateSubtitle() { subtitle.text = if (items.isEmpty()) "暂无播放记录" else "共 ${items.size} 条 · 点选播放" }
    updateSubtitle()
    val list = view.findViewById<ListView>(R.id.historyList)
    val dialog = Dialog(this)
    val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: layoutInflater.inflate(R.layout.item_play_history, parent, false)
            val item = items[position]
            paintMediaIcon(row.findViewById<ImageView>(R.id.historyIcon), PanApi.kindOf(item.entry), false)
            row.findViewById<TextView>(R.id.historyName).text = item.entry.name
            row.findViewById<TextView>(R.id.historyMeta).text = historyMeta(item, sourceNames)
            row.findViewById<View>(R.id.historyDivider).visibility =
                if (position == items.lastIndex) View.GONE else View.VISIBLE
            row.findViewById<View>(R.id.historyMore).apply {
                contentDescription = "${item.entry.name}，更多操作"
                setOnClickListener { anchor ->
                    PopupMenu(dialog.context, anchor, Gravity.END).apply {
                        menu.add("删除记录")
                        setOnMenuItemClickListener {
                            if (account == AccountScope.current && hasVerifiedAccount()) {
                                val entry = item.entry
                                if (PanApi.kindOf(entry) == MediaKind.VIDEO) {
                                    val progress = getSharedPreferences("video_progress", android.content.Context.MODE_PRIVATE)
                                    videoHistory.scoped(account).remove(entry, progress)
                                } else {
                                    audioHistory.scoped(account).remove(entry)
                                }
                                content.findViewWithTag<View>(entryKey(entry))
                                    ?.findViewById<View>(R.id.itemFoot)?.visibility = View.GONE
                                items = historyItems()
                                updateSubtitle()
                                notifyDataSetChanged()
                                renderHomeSections()
                                toast("已删除播放记录")
                            }
                            true
                        }
                    }.show()
                }
            }
            return row
        }
    }
    list.adapter = adapter
    view.findViewById<ImageView>(R.id.historyClose).setOnClickListener { dialog.dismiss() }
    view.findViewById<TextView>(R.id.historyClear).setOnClickListener {
        showHistoryCleanupOptions {
            items = historyItems()
            updateSubtitle()
            adapter.notifyDataSetChanged()
        }
    }
    list.setOnItemClickListener { _, _, position, _ ->
        val item = items.getOrNull(position) ?: return@setOnItemClickListener
        dialog.dismiss()
        if (account == AccountScope.current && hasVerifiedAccount()) {
            resumeFromHistory(item.entry, replay = item.completed)
        }
    }
    showBrowseDialog(dialog, view)
}


@Suppress("DEPRECATION")
/**
 * 收藏页：两个页签。
 * - 目录：`share_sources` 里除联系人以外的来源（来源即收藏），可点开浏览、长按移除、底部添加。
 * - 文件：原来的文件级星标收藏。
 * 首页归属不在这里表达 —— 首页是哪一个只在首页下拉里切换，靠 `home_monitor_id` 记住。
 */
internal fun MainActivity.renderFavorites() {
    status.text = ""
    val page = layoutInflater.inflate(R.layout.view_favorites_page, content, false) as LinearLayout
    val list = page.findViewById<LinearLayout>(R.id.favList)
    val empty = page.findViewById<View>(R.id.favEmpty)
    val emptyIcon = page.findViewById<ImageView>(R.id.favEmptyIcon)
    val emptyTitle = page.findViewById<TextView>(R.id.favEmptyTitle)
    val emptyBody = page.findViewById<TextView>(R.id.favEmptyBody)
    val emptyAction = page.findViewById<TextView>(R.id.favGoBrowse)
    // ToolBar：左侧分段控件 + 右侧元信息，与网盘同一套规格。
    val count = TextView(this).apply {
        textSize = 11.5f
        setTextColor(color(R.color.ink3))
    }
    val track = row().apply {
        setBackgroundResource(R.drawable.bg_segment_track)
        setPadding(dp(3), dp(3), dp(3), dp(3))
    }
    FavoriteTab.entries.forEach { tab ->
        val item = headAction(if (tab == FavoriteTab.DIRECTORY) "目录" else "文件") {
            if (favoriteTab == tab) return@headAction
            favoriteTab = tab
            content.removeAllViews()
            renderFavorites()
        }
        setSegmentActive(item, favoriteTab == tab)
        track.addView(item, LinearLayout.LayoutParams(-2, dp(34)).apply {
            if (tab == FavoriteTab.FILE) marginStart = dp(2)
        })
    }
    val toolBar = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        // 与首页/设置的首块、网盘分段对齐：大标题底部到首块顶部保持同一高度。
        setPadding(0, 0, 0, 0)
    }
    // 分段控件按内容宽度（与网盘一致），计数靠右；撑满会变成两个大开关。
    toolBar.addView(track, LinearLayout.LayoutParams(-2, -2))
    toolBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    toolBar.addView(count, LinearLayout.LayoutParams(-2, -2))
    page.addView(toolBar, 0)
    val directories = favoriteDirectories(shareSources())
    // 星标既能标文件也能标文件夹：文件夹归「目录」页签，别混在文件列表里。
    val starred = if (hasVerifiedAccount()) favorites.all() else emptyList()
    // 已登记成「网盘目录」来源的，会在上面的分组里出现，这里不重复列一次。
    val registeredIds = directories.mapTo(mutableSetOf()) { it.id }
    val starredFolders = starred.filter { entry ->
        entry.directory && entry.favoriteDirectorySourceId() !in registeredIds
    }
    val starredFiles = starred.filterNot { it.directory }
    if (favoriteTab == FavoriteTab.DIRECTORY) {
        // 目录页签不是列表重绘场景，清掉文件页签遗留的重绘回调。
        redrawFilteredRows = null
        count.text = buildString {
            append("已关注 ${directories.size} 个")
            if (starredFolders.isNotEmpty()) append(" · 文件夹 ${starredFolders.size} 个")
        }
        empty.visibility =
            if (directories.isEmpty() && starredFolders.isEmpty()) View.VISIBLE else View.GONE
        emptyIcon.setImageResource(R.drawable.ic_folder)
        emptyTitle.text = "还没有关注的目录"
        emptyBody.text = "添加一个目录，它会出现在首页，可随时切换。"
        emptyAction.text = "添加目录"
        emptyAction.setOnClickListener { addFavoriteDirectory() }
        if (directories.isNotEmpty() || starredFolders.isNotEmpty()) {
            list.removeAllViews()
            favoriteDirectorySections(directories).forEach { section ->
                list.addView(favoriteSectionHeader(section.heading, section.members.size))
                val card = column()
                section.members.forEachIndexed { index, source ->
                    card.addView(favoriteDirectoryRow(source, last = index == section.members.lastIndex))
                }
                list.addView(card)
            }
            if (starredFolders.isNotEmpty()) {
                list.addView(favoriteSectionHeader("收藏的文件夹", starredFolders.size))
                val card = column()
                starredFolders.forEachIndexed { index, entry ->
                    card.addView(favoriteFolderRow(entry, last = index == starredFolders.lastIndex))
                }
                list.addView(card)
            }
            list.addView(favoriteOutlineButton("＋ 添加目录") { addFavoriteDirectory() })
        }
    } else {
        val items = starredFiles
        count.text = "共 ${items.size} 项 · 仅保存在本机"
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        emptyIcon.setImageResource(R.drawable.ic_star)
        emptyTitle.text = "还没有收藏的文件"
        emptyBody.text = if (starredFolders.isNotEmpty()) {
            "收藏的文件夹在「目录」页签里。"
        } else {
            "在文件右侧点一下星标，就会出现在这里，方便下次直接找到。"
        }
        emptyAction.text = "回到首页"
        emptyAction.setOnClickListener { showScreen(Screen.HOME) }
        val transferred = if (items.any { !it.isDisk }) transferredIndex() else emptySet()
        redrawFilteredRows = {
            if (items.isNotEmpty()) {
                list.removeAllViews()
                addCourseRows(list, items, transferred)
            }
        }
        redrawFilteredRows?.invoke()
    }
    content.addView(page)
    renderCourseSwitch()
}


private fun MainActivity.favoriteSectionHeader(heading: String, size: Int): View = row().apply {
    gravity = Gravity.CENTER_VERTICAL
    setPadding(0, dp(18), 0, dp(8))
    addView(TextView(this@favoriteSectionHeader).apply {
        text = heading
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(R.color.ink))
    }, LinearLayout.LayoutParams(0, -2, 1f))
    addView(TextView(this@favoriteSectionHeader).apply {
        text = "$size 个"
        textSize = 11.5f
        setTextColor(color(R.color.ink3))
    })
}


/**
 * 收藏的文件夹：与上面的来源目录行同构（图标/名称/副信息/行高/分隔线都一致），
 * 只有右侧图标不同 —— 来源行是箭头，这里是被点亮的星标，点一下取消收藏。
 */
private fun MainActivity.favoriteFolderRow(entry: PanEntry, last: Boolean): View {
    val cell = layoutInflater.inflate(R.layout.item_address_source, content, false)
    cell.findViewById<ImageView>(R.id.addressIcon).apply {
        setImageResource(R.drawable.ic_folder)
        setBackgroundResource(R.drawable.bg_fmt_folder)
        setColorFilter(color(R.color.folderInk))
    }
    cell.findViewById<TextView>(R.id.addressName).text = entry.name
    cell.findViewById<TextView>(R.id.addressMeta).apply {
        text = "${TransferSession.providerName(entry.provider)}网盘 · 目录"
        visibility = View.VISIBLE
    }
    cell.findViewById<ImageView>(R.id.addressGo).apply {
        // 已收藏 = 实心星，与列表行里的星标状态保持一致。
        paintFavorite(this, true)
        setColorFilter(color(R.color.folderInk))
        isClickable = true
        setOnClickListener { toggleFavorite(entry) }
    }
    cell.findViewById<View>(R.id.addressDivider).visibility =
        if (last) View.GONE else View.VISIBLE
    cell.setOnClickListener { openEntry(entry, listOf(entry)) }
    return cell
}


/** 目录行与通讯录同款：图标 + 名称 + 类型副信息 + 箭头；点开浏览，长按移除。 */
private fun MainActivity.favoriteDirectoryRow(source: ShareSource, last: Boolean): View {
    val cell = layoutInflater.inflate(R.layout.item_address_source, content, false)
    val group = inferSourceKind(source.id, source.provider) == SourceKind.GROUP
    cell.findViewById<ImageView>(R.id.addressIcon).apply {
        setImageResource(if (group) R.drawable.ic_users else R.drawable.ic_folder)
        setBackgroundResource(R.drawable.bg_fmt_folder)
        setColorFilter(color(R.color.folderInk))
    }
    cell.findViewById<TextView>(R.id.addressName).text = source.name
    cell.findViewById<TextView>(R.id.addressMeta).apply {
        text = sourceMetaOf(source)
        visibility = View.VISIBLE
    }
    cell.findViewById<View>(R.id.addressDivider).visibility =
        if (last) View.GONE else View.VISIBLE
    cell.setOnClickListener { openFavoriteDirectory(source) }
    cell.setOnLongClickListener {
        confirmRemoveFavoriteDirectory(source)
        true
    }
    return cell
}


private fun MainActivity.favoriteOutlineButton(text: String, action: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 13.5f
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(R.color.ink))
        setBackgroundResource(R.drawable.bg_outline_button)
        isClickable = true
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(20) }
    }


/** 首页下拉的「管理收藏目录」：管理统一在收藏页目录页签。 */
internal fun MainActivity.openFavoriteDirectories() {
    favoriteTab = FavoriteTab.DIRECTORY
    if (screen == Screen.FAVORITES) {
        content.removeAllViews()
        renderFavorites()
    } else {
        openFavorites()
    }
}


private const val ADD_DIRECTORY_BY_FOLDER = "add-directory-folder"
private const val ADD_DIRECTORY_BY_GROUP = "add-directory-group"


internal fun MainActivity.addFavoriteDirectory() {
    showChoiceSheet(
        title = "添加目录",
        subtitle = "目录会出现在首页，可随时切换",
        choices = listOf(
            SheetChoice("网盘目录", meta = "百度 / 夸克，从根目录勾选", tag = ADD_DIRECTORY_BY_FOLDER),
            SheetChoice("百度群组", meta = "从群组列表勾选", tag = ADD_DIRECTORY_BY_GROUP),
        ),
        onSelect = { choice ->
            when (choice.tag) {
                ADD_DIRECTORY_BY_FOLDER -> chooseHomeDirectories()
                else -> if (hasActiveSession(SourceProvider.BAIDU)) discoverSources(contacts = false)
                else showLoginDialog()
            }
        },
    )
}


internal fun MainActivity.openFavoriteDirectory(source: ShareSource) {
    clearSelectionIfActive()
    if (shareSources().none { it.id == source.id }) {
        toast("目录已被移除")
        refresh()
        return
    }
    if (screen == Screen.FAVORITES) {
        favoriteFolderRootDepth = 0
        favoritesScrollY = contentScroll.scrollY
    }
    homeSourceLibraryOpen = false
    addressBookOpen = false
    if (source.id != gid) setActiveGroup(source.id)
    screen = Screen.GROUPS
    recent = false
    transferredOnly = false
    folders.clear()
    courseEntries.clear()
    courseParentKey = ""
    contentScroll.scrollTo(0, 0)
    refresh(force = true)
}


private fun MainActivity.confirmRemoveFavoriteDirectory(source: ShareSource) {
    AlertDialog.Builder(this)
        .setTitle("移除「${source.name}」？")
        .setMessage("不会删除网盘里的文件。移除后它不再出现在收藏和来源里。")
        .setNegativeButton("取消", null)
        .setPositiveButton("移除") { _, _ -> removeFavoriteDirectory(source) }
        .show()
}


private fun MainActivity.removeFavoriteDirectory(source: ShareSource) {
    if (!removeFavoriteSources(setOf(source.id))) return
    toast("已移除「${source.name}」")
    refreshFavoritesPage()
}

private fun MainActivity.removeFavoriteSources(sourceIds: Set<String>): Boolean {
    if (sourceIds.isEmpty()) return false
    val sources = shareSources()
    val remaining = sources.filterNot { it.id in sourceIds }
    if (remaining.size == sources.size) return false
    clearRemovedDirectoryStars(sourceIds)
    val nextActive = sourceIds.fold(gid) { active, id -> nextActiveAfterRemove(remaining, active, id) }
    val nextHome = sourceIds.fold(homeMonitorId) { home, id -> nextHomeAfterRemove(remaining, home, id) }
    saveShareSources(remaining, nextActive)
    if (nextActive != gid) setActiveGroup(nextActive)
    applyHomeMonitor(nextHome)
    return true
}


/** 首页挂哪个目录只由首页下拉决定；这里只在移除目录后修正落盘值。 */
private fun MainActivity.updateHomeMonitorState(id: String): Boolean {
    if (id == homeMonitorId) return false
    homeMonitorId = id
    homeCheckToken++
    homeCheckInFlight = false
    lastHomeCheckAt = 0L
    if (screen == Screen.HOME) folders.clear()
    folderPositionsByScreen.remove(Screen.HOME)
    tabFolders.remove(Screen.HOME)
    tabScroll.remove(Screen.HOME)
    return true
}

private fun MainActivity.applyHomeMonitor(id: String) {
    if (!updateHomeMonitorState(id)) return
    getSharedPreferences("account_scope", Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("home_monitor_id"), id)
    }
}


@Suppress("DEPRECATION")
/**
 * 账号头像：
 * - 接口提供 avatar_url 时加载真实头像；
 * - 否则用昵称/账号首字母生成字母头像（百度网盘 gettemplatevariable 不返回头像地址）。
 */
internal fun MainActivity.renderAccountAvatar(target: ImageView) {
    val url = verifiedAccountAvatar.trim()
    if (url.isNotEmpty()) {
        target.setImageResource(R.drawable.ic_cloud)
        target.scaleType = ImageView.ScaleType.FIT_CENTER
        target.setPaddingRelative(dp(14), dp(14), dp(14), dp(14))
        AppIo.execute {
            val bitmap = runCatching {
                val conn = java.net.URL(url).openConnection()
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                conn.getInputStream().use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            if (bitmap != null) runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                target.setPaddingRelative(0, 0, 0, 0)
                target.scaleType = ImageView.ScaleType.CENTER_CROP
                target.setImageBitmap(bitmap)
            }
        }
        return
    }
    if (!hasVerifiedAccount()) {
        target.setImageResource(R.drawable.ic_cloud)
        target.scaleType = ImageView.ScaleType.FIT_CENTER
        target.setPaddingRelative(dp(14), dp(14), dp(14), dp(14))
        return
    }
    val label = verifiedAccountName.trim().ifEmpty { verifiedAccount }
    val initial = label.firstOrNull()?.uppercaseChar()?.toString() ?: "拾"
    target.background = null
    target.setPaddingRelative(0, 0, 0, 0)
    target.scaleType = ImageView.ScaleType.FIT_CENTER
    target.setImageBitmap(letterAvatar(initial))
}


/** 生成圆形字母头像。 */
internal fun MainActivity.letterAvatar(initial: String): android.graphics.Bitmap {
    val size = 96
    val bitmap = createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.color = color(R.color.accent)
    canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
    paint.color = color(R.color.onAccent)
    paint.textAlign = android.graphics.Paint.Align.CENTER
    paint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    paint.textSize = size * 0.46f
    val metrics = paint.fontMetrics
    canvas.drawText(initial, size / 2f, size / 2f - (metrics.ascent + metrics.descent) / 2f, paint)
    return bitmap
}


/**
 * 播放历史清空入口：先选时间范围，再二次确认。
 * 历史页与设置页共用这一套，避免两处口径分叉。
 */
private fun MainActivity.showHistoryCleanupOptions(onFinished: (() -> Unit)? = null) {
    val account = AccountScope.current
    val ranges = HistoryCleanupRange.values()
    AlertDialog.Builder(this)
        .setTitle("清空播放历史")
        .setItems(ranges.map { it.label }.toTypedArray()) { _, which ->
            if (account != AccountScope.current) return@setItems
            confirmHistoryCleanup(ranges[which], onFinished)
        }
        .setNegativeButton("取消", null)
        .show()
}

private fun MainActivity.confirmHistoryCleanup(
    range: HistoryCleanupRange,
    onFinished: (() -> Unit)?,
) {
    if (!hasVerifiedAccount()) {
        toast("请先登录网盘账号")
        return
    }
    val account = AccountScope.current
    val cutoff = HistoryCleanupLogic.cutoff(System.currentTimeMillis(), range)
    val audio = audioHistory.scoped(account)
    val video = videoHistory.scoped(account)
    val progress = getSharedPreferences("video_progress", Context.MODE_PRIVATE)
    val count = HistoryCleanupLogic.matchingCount(
        audio.recentAcrossGroups() + video.recentAcrossGroups(), { it.updatedAt }, cutoff,
    )
    val all = range == HistoryCleanupRange.ALL
    if (count == 0 && !all) {
        toast(HistoryCleanupLogic.resultMessage(0))
        return
    }
    AlertDialog.Builder(this)
        .setTitle("清空播放历史")
        .setMessage(HistoryCleanupLogic.confirmMessage(range, count))
        .setNegativeButton("取消", null)
        .setPositiveButton("删除") { _, _ ->
            if (account != AccountScope.current) return@setPositiveButton
            AppIo.execute {
                val removed = audio.pruneBefore(cutoff) + video.pruneBefore(cutoff, progress)
                runOnUiThread {
                    if (isDestroyed || isFinishing || account != AccountScope.current) return@runOnUiThread
                    toast(if (all) "已清除全部播放记录和续播点" else HistoryCleanupLogic.resultMessage(removed))
                    if (isHomeRoot()) renderHomeSections()
                    onFinished?.invoke()
                }
            }
        }
        .show()
}

/** 设置页「清除播放记录」：沿用同一套范围选项，清完刷新当前页。 */
internal fun MainActivity.confirmClearHistory() {
    showHistoryCleanupOptions { refresh() }
}
