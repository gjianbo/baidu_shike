package com.hnwd.bdplayer

import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 「最近更新」独立页。
 *
 * 以前它是覆盖在首页上的一层全屏 Dialog：点开任何文件都得先关掉弹层，
 * 音频/视频（全屏覆盖层）起来后返回直接落到首页，筛选和滚动位置全丢。
 * 改成真正的页面后：
 * 1. 返回键回来源页，不再「关掉弹层」；
 * 2. 看完阅读器/播放器回来还停在这儿；
 * 3. 解析浮条只剩主界面那一份宿主（弹层那份随布局一起删掉）。
 *
 * 数据仍来自 `homeUpdates` + `courseCache`（键 `recent:<来源 id>`），只换承载方式。
 */

internal fun recentUpdateKey(source: String): String = "recent:$source"

internal fun MainActivity.openRecentPage(source: String) {
    if (screen == Screen.RECENT && recentSource == source) return
    if (screen != Screen.RECENT) {
        recentOrigin = screen
        recentOriginHomeLibrary = homeSourceLibraryOpen
        recentOriginFromFavorites = favoriteFolderRootDepth != null
    }
    recentSource = source
    recentAccount = AccountScope.current
    recentFilter = MediaFilter.ALL
    recentNews = takeRecentNews(source)
    showScreen(Screen.RECENT)
}

private fun MainActivity.takeRecentNews(source: String): List<Pair<PanEntry, Long>> =
    homeUpdates.remove(AccountScope.key(source)).orEmpty()

internal fun MainActivity.closeRecentPage() {
    val backToGroup = recentOrigin == Screen.GROUPS && gid == recentSource && recentAccount == AccountScope.current
    recentNews = emptyList()
    if (backToGroup && recentOriginFromFavorites) {
        val source = shareSources().firstOrNull { it.id == recentSource }
        if (source == null) {
            showScreen(Screen.FAVORITES)
        } else {
            favoriteFolderRootDepth = 0
            openFavoriteDirectory(source)
        }
        return
    }
    showScreen(if (backToGroup) Screen.GROUPS else Screen.HOME)
    homeSourceLibraryOpen = backToGroup && recentOriginHomeLibrary
}

internal fun MainActivity.refreshRecentPage(consumeNews: Boolean = false) {
    if (consumeNews) {
        recentNews = (takeRecentNews(recentSource) + recentNews).distinctBy { entryKey(it.first) }
    }
    val scrollY = contentScroll.scrollY
    updateNowPlaying()
    updateNav()
    title.text = "最近更新"
    appSub.visibility = View.GONE
    historyPanel.removeAllViews()
    sectionRow.visibility = View.GONE
    filterBar.visibility = View.GONE
    btnSortIcon.visibility = View.GONE
    btnFilterIcon.visibility = View.GONE
    crumbsScroll.visibility = View.GONE
    redrawFilteredRows = null
    content.removeAllViews()
    // 首页那张「最近更新」入口卡片在本页是重复信息，进页时收起（离页由 refresh 重新渲染恢复）。
    shell.findViewById<View>(R.id.homeUpdates).visibility = View.GONE
    status.text = ""
    renderRecentPage()
    scrollAfterLayout(scrollY)
}

private fun MainActivity.renderRecentPage() {
    val source = recentSource
    if (source.isEmpty()) {
        content.addView(label("没有可展示的来源，返回上一页重新进入。", 13f))
        return
    }
    val shift = shareSources().firstOrNull { it.id == source }
    val kindLabel = shift?.let { sourceKindShortLabel(it) }
        ?: if (sourceKindOf(source) == SourceKind.GROUP) "群组" else ""
    val cached = courseCache.readPage(recentUpdateKey(source), 1)?.entries.orEmpty()
    val entries = mergeRecentUpdates(cached, recentNews)
    // 长按菜单「跳到所在目录」要在这份全量里找祖先目录。
    val pool = entries.map { it.first }
    // 已经站在同一个来源的根目录上时，页底不再给「打开目录」。
    val alreadyThere = recentOrigin == Screen.GROUPS && gid == source
    val shown = entries.filter { recentFilter.includes(PanApi.kindOf(it.first)) }
    val playback = shown.map { it.first }
    val todayStart = dayStartOf(System.currentTimeMillis())
    val yesterdayStart = dayStartOf(todayStart - 1)
    // 「新」的判定窗口是**今天 + 昨天**：大量视频是深夜更新，凌晨看时按「今天」算会把它漏掉。
    val freshWindowStart = yesterdayStart
    val dayLabel: (Long) -> String = { recentDayLabel(it, todayStart, yesterdayStart) }
    // 窗口内已经听过/看过的条目不再算「新」。一次取全量再筛，避免逐行解析播放历史；
    // 没有待标记条目时直接跳过，切筛选也不会重复解析历史。
    // 🔴 用 fileId 而不是 entryKey 做键：播放历史里存的 entry 有字段缺失（gid/messageId），
    // entryKey 与列表条目对不上，会导致「刚看完还带新」。
    val newKeys = recentNews.mapTo(HashSet()) { entryKey(it.first) }
    val consumedRecently = if (newKeys.isEmpty()) emptySet() else run {
        val items = audioHistory.recentAcrossGroups() + videoHistory.recentAcrossGroups()
        items.filter { it.updatedAt >= freshWindowStart }
            .mapTo(HashSet()) { it.entry.provider to it.entry.fileId.ifEmpty { entryKey(it.entry) } }
    }

    // 列表本身由网盘返回，没有已读/未读之分，页头只留一句来源与条数。
    content.addView(
        label(recentUpdateSubtitle(shift?.name.orEmpty(), kindLabel, shown.size), 12f).apply {
            setTextColor(color(R.color.ink3))
        },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2); bottomMargin = dp(8) },
    )

    val chipsRow = row()
    MediaFilter.entries.forEach { filter ->
        val chip = headAction(filter.label) {
            recentFilter = filter
            contentScroll.scrollTo(0, 0)
            refreshRecentPage()
        }
        val active = filter == recentFilter
        chip.isSelected = active
        chip.setBackgroundResource(if (active) R.drawable.bg_recent_filter_on else R.drawable.bg_chip)
        chip.setTextColor(color(if (active) R.color.onAccent else R.color.ink2))
        chipsRow.addView(chip, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(5) })
    }
    content.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(chipsRow)
    })

    if (shown.isEmpty()) {
        content.addView(label("当前类型暂无更新", 13f).apply {
            setTextColor(color(R.color.ink3))
            setPadding(0, dp(28), 0, dp(28))
            gravity = Gravity.CENTER
        })
    } else {
        val card = column().apply { setBackgroundResource(R.drawable.bg_rec_card) }
        val rows = recentUpdateRows(shown, ::dayStartOf, dayLabel)
        rows.forEachIndexed { index, item ->
            when (item) {
                is RecentUpdateRow.DayHeader -> {
                    val header = layoutInflater.inflate(R.layout.item_recent_day, card, false) as TextView
                    header.text = recentDayTitle(item.label, item.count)
                    card.addView(header)
                }

                is RecentUpdateRow.EntryRow -> {
                    val cell = layoutInflater.inflate(R.layout.item_recent_update, card, false)
                    val entry = item.entry
                    val key = entryKey(entry)
                    cell.tag = recentLoadRowTag(key)
                    cell.isActivated = openingLoad?.key == key
                    paintMediaIcon(cell.findViewById(R.id.recentIcon), PanApi.kindOf(entry), entry.directory)
                    cell.findViewById<TextView>(R.id.recentName).text = entry.name
                    // 「新」标识：只标**今天和昨天**这一批，更早的不加；这两天已经听过/看过的不再加。
                    // 位置在标题最左，与右侧收藏星分属两端。
                    val entryId = entry.provider to entry.fileId.ifEmpty { entryKey(entry) }
                    val freshRecently = item.detectedAt >= freshWindowStart &&
                        entryKey(entry) in newKeys && entryId !in consumedRecently
                    cell.findViewById<View>(R.id.recentNewBadge).visibility =
                        if (freshRecently) View.VISIBLE else View.GONE
                    cell.findViewById<TextView>(R.id.recentMeta).text = recentEntryMeta(
                        mediaKindLabel(PanApi.kindOf(entry), entry.directory, formatOf(entry)),
                        recentClock(item.detectedAt),
                    )
                    cell.findViewById<TextView>(R.id.recentSource).text =
                        "来源 " + recentEntryFolder(entry.path, entry.name)
                    val star = cell.findViewById<ImageView>(R.id.recentStar)
                    star.tag = favoriteTag(entry)
                    paintFavorite(star, isEntryFavorite(entry))
                    star.setOnClickListener { toggleFavorite(entry) }
                    cell.setOnClickListener { openEntry(entry, playback, currentPlaybackListKey()) }
                    cell.setOnLongClickListener {
                        showRecentEntryActions(entry, source, playback, pool)
                        true
                    }
                    cell.findViewById<View>(R.id.recentDivider).visibility =
                        if (index == rows.lastIndex) View.GONE else View.VISIBLE
                    card.addView(cell)
                }
            }
        }
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    // 已经站在同一个群组文件库的根目录上时，不再给「打开目录」（判定见上方 alreadyThere）。
    if (!alreadyThere) {
        val openDirectory = headAction("打开目录") { openRecentSourceRoot() }.apply {
            setBackgroundResource(R.drawable.bg_recent_open_dir)
            setTextSize(14f)
        }
        content.addView(openDirectory, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(12) })
    }
}

private fun recentLoadRowTag(key: String) = "recent-load:$key"

internal fun MainActivity.paintRecentLoadRow(key: String?, active: Boolean) {
    if (screen == Screen.RECENT && key != null) {
        content.findViewWithTag<View>(recentLoadRowTag(key))?.isActivated = active
    }
}

internal fun MainActivity.openRecentSourceRoot() {
    val fromHome = recentOrigin == Screen.HOME || recentOriginHomeLibrary
    if (gid != recentSource) setActiveGroup(recentSource)
    tabFolders.remove(Screen.GROUPS)
    tabScroll.remove(Screen.GROUPS)
    addressBookOpen = false
    showScreen(Screen.GROUPS)
    homeSourceLibraryOpen = fromHome
}

internal fun MainActivity.refreshRecentUpdates(onDone: ((String?) -> Unit)? = null) {
    val source = recentSource
    if (source.isEmpty()) {
        onDone?.invoke(null)
        return
    }
    if (!hasActiveSession(providerOfSourceId(source))) {
        onDone?.invoke("请先登录网盘")
        return
    }
    val account = AccountScope.current
    val done: (String?) -> Unit = { message ->
        if (message != null && !isDestroyed && !isFinishing &&
            screen == Screen.RECENT && recentSource == source && AccountScope.current == account
        ) {
            refreshRecentPage(consumeNews = true)
        }
        onDone?.invoke(message)
    }
    when (inferSourceKind(source, providerOfSourceId(source))) {
        SourceKind.GROUP -> checkGroupUpdates(source, force = true, statusHint = "", onDone = done)
        SourceKind.DIRECTORY -> startHomeCheck(onRefresh = done, sourceId = source)
        SourceKind.CONTACT -> onDone?.invoke("当前来源暂不支持刷新")
    }
}
