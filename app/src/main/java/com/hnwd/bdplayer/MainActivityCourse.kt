package com.hnwd.bdplayer

import android.app.Dialog
import android.graphics.Typeface
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.media3.common.Player

/**
 * 课程列表：排序、分页、行渲染与选集切换。
 *
 * 从 MainActivity.kt 按域原样搬出的扩展函数：函数体与语义未改，
 * 仅把 private 提升为 internal，并用 this@? 保真原 this@MainActivity 引用。
 */

internal fun MainActivity.renderCourse() {
    status.text = when {
        courseEntries.isEmpty() -> "没有条目"
        // 计数行已带同步时间，状态行只留错误 / 空态。
        toolbarFilterMode() -> ""
        else -> cacheNote
    }
    sectionTitle.text = "文件"
    content.removeAllViews()
    addFilteredCourseRows(courseEntries.toList(), sortable = listSortable())
}


/** 目录列表是否支持排序：网盘/群组的目录可以，首页最近列表、收藏、设置不参与。 */
internal fun MainActivity.listSortable(): Boolean = screen == Screen.DISK || screen == Screen.GROUPS


/** 网盘 / 群组列表把「排序、筛选」收进标题行两颗图标：文字胶囊与常驻 chips 都退场。 */
internal fun MainActivity.toolbarFilterMode(): Boolean =
    screen == Screen.DISK || screen == Screen.GROUPS


internal fun MainActivity.addFilteredCourseRows(
    entries: List<PanEntry>,
    sortable: Boolean,
    preserveMediaFilter: Boolean = false,
) {
    val home = screen == Screen.HOME
    val transferred = if (entries.any { !it.isDisk }) transferredIndex() else emptySet()
    val transferredCount = entries.count { matchesTransferred(it, transferred) }
    if (home || transferredCount == 0) transferredOnly = false
    transferredChip.visibility = if (!home && transferredCount > 0) View.VISIBLE else View.GONE
    transferredChip.text = "已转存 $transferredCount"
    transferredChip.contentDescription = "只看已转存，共 $transferredCount 项"
    val kinds = entries.map(PanApi::kindOf).toSet()
    val showFilters = if (home) {
        (preserveMediaFilter && mediaFilter != MediaFilter.ALL) ||
            MediaFilter.entries.any { it != MediaFilter.ALL && kinds.any(it::includes) }
    } else {
        kinds.size >= 2 || transferredCount > 0
    }
    showAvailableMediaFilters(kinds, includeSelected = preserveMediaFilter)
    val rows = column()
    fun renderRows() {
        val diskSelection = screen == Screen.DISK && selectionMode
        if (!diskSelection && !preserveMediaFilter && mediaFilter != MediaFilter.ALL && kinds.none(mediaFilter::includes)) {
            mediaFilter = MediaFilter.ALL
        }
        filterBar.visibility = if (showFilters && !diskSelection && !toolbarFilterMode()) {
            View.VISIBLE
        } else {
            View.GONE
        }
        val matching = entries.filter {
            mediaFilter.includes(PanApi.kindOf(it)) &&
                (!transferredOnly || matchesTransferred(it, transferred))
        }
        updateFilterChips()
        val order = if (sortable) listOrder() else courseOrder
        val ordered = if (sortable) orderCourses(matching, order) else matching
        val filterMark = buildList {
            if (mediaFilter != MediaFilter.ALL) add(mediaFilter.label)
            if (transferredOnly) add("已转存")
        }.joinToString(" · ")
        filterCount.text = buildString {
            append("共 ${ordered.size} 项")
            if (filterMark.isNotEmpty()) append(" · ").append(filterMark)
            if (toolbarFilterMode() && ordered.isNotEmpty() && cacheNote.isNotEmpty()) {
                append(" · ").append(cacheNote)
            }
        }
        // 筛选生效时图标点亮，避免"筛过了但看不出来"。
        btnFilterIcon.setColorFilter(
            color(if (filterMark.isEmpty()) R.color.ink2 else R.color.accentInk),
        )
        btnFilterIcon.contentDescription =
            if (filterMark.isEmpty()) "筛选" else "筛选，当前 $filterMark"
        lastRenderedEntries = ordered
        if (selectionMode) renderBatchBar()
        val toolbar = sortable && entries.isNotEmpty() && !selectionMode
        btnSortIcon.contentDescription = "排序，当前 ${order.label}"
        btnSortIcon.visibility = if (toolbar) View.VISIBLE else View.GONE
        btnFilterIcon.visibility = if (toolbar && showFilters && toolbarFilterMode()) {
            View.VISIBLE
        } else {
            View.GONE
        }
        rows.removeAllViews()
        extendPlaybackQueue(matching)
        if (ordered.isEmpty() && entries.isNotEmpty()) rows.addView(label("当前已加载的内容中没有匹配项", 12f))
        addCourseRows(rows, ordered, transferred, playbackEntries = matching)
        renderCourseSwitch()
    }
    content.addView(rows)
    redrawFilteredRows = ::renderRows
    renderRows()
}


/** 当前目录的身份键，与课程缓存的目录键同构；收藏/设置/首页根目录不参与排序，返回 null。 */
internal fun MainActivity.currentDirectoryKey(): String? {
    val parent = folders.lastOrNull()
    return when {
        parent != null && parent.isDisk -> "disk:dir:${parent.fileId}"
        parent != null -> "dir:${parent.gid}:${parent.messageId}:${parent.fileId}"
        screen == Screen.DISK -> "disk:roots"
        screen == Screen.GROUPS -> sourceRootCacheKey(gid)
        else -> null
    }
}


internal fun MainActivity.directorySortKey(): String? =
    currentDirectoryKey()?.let { AccountScope.key(it) }


/** 目录列表的排序：按目录记忆，没记过就跟随全局默认。 */
internal fun MainActivity.listOrder(): CourseOrder =
    directorySortKey()?.let { SortStore.list(this, it) } ?: courseOrder


internal fun MainActivity.showCourseSort() {
    val key = directorySortKey()
    val current = listOrder()
    showChoiceSheet(
        title = "排序",
        subtitle = if (key == null) null else "只对当前目录生效",
        choices = CourseOrder.entries.map { SheetChoice(it.label, checked = it == current, tag = it) },
        onSelect = { choice ->
            val order = choice.tag as CourseOrder
            SortStore.setList(this, key, order)
            if (key != null) {
                // 顺手更新全局默认：没单独设过的目录跟随最近一次选择，而不是退回旧值。
                courseOrder = order
                ThemeStore.setCourseOrder(this, order.name)
            }
            redrawFilteredRows?.invoke()
        },
    )
}



/**
 * 标题行「筛选」图标弹层：媒体类型单选 + 只看已转存开关，点「应用」才生效。
 * 只在网盘 / 群组列表使用；首页的目录区块仍保留常驻 chips。
 */
internal fun MainActivity.showFilterSheet() {
    var picked = mediaFilter
    var onlyTransferred = transferredOnly
    val dialog = Dialog(this)
    // 弹层贴着「文件 / 筛选」这一行下方展开：既在页面上方，又不盖住标题栏。
    // 锚点用 sectionRow（筛选图标所在行），不能用 filterBar —— 工具栏模式下
    // filterBar 是 GONE，位置和高度都不可靠。Dialog 内容区默认从状态栏下方开始，
    // 所以要把状态栏高度从屏幕坐标里减掉。
    val anchorLocation = IntArray(2)
    sectionRow.getLocationOnScreen(anchorLocation)
    val statusBarInset = ViewCompat.getRootWindowInsets(sectionRow)
        ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
    val sheetTop = (anchorLocation[1] + sectionRow.height - statusBarInset + dp(4))
        .coerceAtLeast(dp(8))
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), sheetTop, dp(14), 0)
    }
    val panel = column().apply {
        setBackgroundResource(R.drawable.bg_rec_card)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }
    panel.addView(TextView(this@showFilterSheet).apply {
        text = "筛选"
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(R.color.ink))
    })

    val chips = mutableListOf<TextView>()
    val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    MediaFilter.entries.forEach { filter ->
        val chip = headAction(filter.label) {
            picked = filter
            chips.forEachIndexed { index, view ->
                setTabActive(view, MediaFilter.entries[index] == picked)
            }
        }
        setTabActive(chip, filter == picked)
        chips.add(chip)
        chipRow.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            if (filter != MediaFilter.entries.last()) marginEnd = dp(6)
        })
    }
    panel.addView(chipRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

    // 列表里确实有已转存内容才给这个开关，否则选它就是空列表。
    if (transferredChip.isVisible) {
        lateinit var transferredRow: TextView
        transferredRow = headAction("只看已转存") {
            onlyTransferred = !onlyTransferred
            setTabActive(transferredRow, onlyTransferred)
        }
        setTabActive(transferredRow, onlyTransferred)
        panel.addView(transferredRow, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(10) })
    }

    val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    val cancel = TextView(this).apply {
        text = "取消"
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(color(R.color.ink2))
        setBackgroundResource(R.drawable.bg_outline_button)
        isClickable = true
        setOnClickListener { dialog.dismiss() }
        layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
    }
    val apply = TextView(this).apply {
        text = "应用"
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(color(R.color.accentInk))
        setBackgroundResource(R.drawable.bg_chip_on)
        isClickable = true
        setOnClickListener {
            if (mediaFilter != picked || transferredOnly != onlyTransferred) {
                mediaFilter = picked
                transferredOnly = onlyTransferred
                updateFilterChips()
                redrawFilteredRows?.invoke()
            }
            dialog.dismiss()
        }
        layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(10) }
    }
    actions.addView(cancel)
    actions.addView(apply)
    panel.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

    container.addView(panel, LinearLayout.LayoutParams(-1, -2))
    dialog.setContentView(container)
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawableResource(android.R.color.transparent)
        // 筛选弹层从标题行弹出，贴顶部更符合「从哪点出来、就在哪出现」。
        setGravity(Gravity.TOP)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}


internal fun MainActivity.playbackOrderKey(entry: PanEntry, listKey: String?): String? {
    // 优先用稳定的目录 ID，拿不到目录时再使用路径。
    val directory = directoryCacheKey(entry, listKey) ?: courseCache.directoryContaining(entry)
    return directory?.let { AccountScope.key(it) } ?: playbackPathOrderKey(entry)
}


internal fun MainActivity.playbackPathOrderKey(entry: PanEntry): String? {
    val path = PanApi.readablePath(entry.path)
    if (!path.startsWith('/')) return null
    return AccountScope.key("path:${entry.origin}:${entry.sourceId}:${path.substringBeforeLast('/')}")
}


internal fun MainActivity.playbackOrder(entry: PanEntry, listKey: String?): CourseOrder {
    val key = playbackOrderKey(entry, listKey)
    val pathKey = playbackPathOrderKey(entry)?.takeIf { it != key }
    return SortStore.playback(this, PanApi.kindOf(entry), key, pathKey)
}


internal fun MainActivity.playbackSortLabel(entry: PanEntry, listKey: String?): String =
    when (playbackOrder(entry, listKey)) {
        CourseOrder.ASCENDING -> "升序 ▾"
        CourseOrder.DESCENDING -> "降序 ▾"
        CourseOrder.NETWORK -> "原序 ▾"
        CourseOrder.NEWEST -> "最近更新 ▾"
    }


internal fun MainActivity.showPlaybackSort(anchor: View, entry: PanEntry, listKey: String?, onSorted: (List<PanEntry>) -> Unit) {
    val key = playbackOrderKey(entry, listKey) ?: return
    val account = playbackAccount(entry)
    val options = SortStore.playbackOrders
    PopupMenu(anchor.context, anchor).apply {
        val selected = playbackOrder(entry, listKey)
        options.forEachIndexed { index, order ->
            menu.add(0, index, index, order.label)
        }
        menu.setGroupCheckable(0, true, true)
        menu.findItem(options.indexOf(selected)).isChecked = true
        setOnMenuItemClickListener { item ->
            val order = options[item.itemId]
            // 先落盘：即使此刻播放队列已经变了，用户的选择也不该被吞掉。
            SortStore.setPlayback(this@showPlaybackSort, PanApi.kindOf(entry), key, order)
            val stillCurrent = account == playbackAccount(entry) && hasActiveSession(entry.provider) &&
                PlaybackQueueState.listKey == listKey &&
                PlaybackQueueState.anchor?.let { sameEntry(it, entry) } == true
            if (!stillCurrent) {
                toast("已保存播放列表排序")
            } else {
                PlaybackQueueState.updateEntries(PlaybackQueueState.sourceEntries, order)
                renderCourseSwitch()
                onSorted(PlaybackQueueState.entries)
            }
            true
        }
        show()
    }
}


internal fun MainActivity.playbackDirectory(entry: PanEntry, listKey: String?): Pair<String, List<PanEntry>>? {
    val preferredKey = directoryCacheKey(entry, listKey)
    val key = preferredKey?.takeIf { courseCache.readAll(it).any { file -> sameEntry(file, entry) } }
        ?: courseCache.directoryContaining(entry)
        ?: return null
    val media = sameMediaKind(entry, courseCache.readAll(key))
    val queueKey = when {
        key == "disk:roots" || key.startsWith("disk:dir:") -> diskPlaybackListKey(key)
        key.startsWith("roots:") -> "G:${entry.gid}"
        key.startsWith("dir:") -> "G:${key.removePrefix("dir:")}"
        else -> if (entry.isDisk) "D:root" else "G:${entry.gid}"
    }
    return queueKey to media
}


internal fun MainActivity.nextDirectoryPage(entry: PanEntry, listKey: String?): String? {
    val key = directoryCacheKey(entry, listKey) ?: return null
    if (entry.isDisk || key.startsWith("disk:")) return null
    val (page, cached) = courseCache.lastPage(key) ?: return null
    if (key.startsWith("roots:")) {
        val cursor = cached.nextCursor?.takeIf { it.isNotEmpty() } ?: return null
        return PanApi.roots(entry.gid, cursor)
    }
    if (cached.nextCursor != "more" && (cached.nextCursor != null || cached.entries.size < 100)) return null
    val directoryId = key.substringAfterLast(':')
    return PanApi.children(entry, page + 1, directoryId)
}


internal fun MainActivity.loadMoreCourses(
    entry: PanEntry,
    listKey: String?,
    isCurrentCourse: () -> Boolean = { PlaybackQueueState.anchor?.let { sameEntry(it, entry) } == true },
    done: (List<PanEntry>?) -> Unit,
) {
    if (entry.provider == SourceProvider.QUARK) return done(null)
    if (entry.isDisk) {
        loadMoreDiskCourses(entry, listKey, isCurrentCourse, done)
        return
    }
    val key = directoryCacheKey(entry, listKey) ?: return done(null)
    val (page, cached) = courseCache.lastPage(key) ?: return done(null)
    val url = nextDirectoryPage(entry, listKey) ?: return done(null)
    val nested = key.startsWith("dir:")
    var finished = false
    fun complete(entries: List<PanEntry>?) {
        if (finished) return
        finished = true
        done(entries)
    }
    load(
        url, post = nested || entry.isContact, lane = RequestLane.COURSE,
        onCancelled = { complete(null) }, onFailure = { complete(null) },
    ) { json ->
        val files = if (nested) PanApi.parseChildren(json, entry) else PanApi.parseRoots(json, entry.gid)
        val next = if (nested) {
            if (PanApi.hasMore(json) && files.isNotEmpty() && files != cached.entries) "more" else ""
        } else {
            nextRootCursor(json, entry.gid, cached.nextCursor.orEmpty())
        }
        val last = courseCache.lastPage(key)
        if (last?.first == page && last.second == cached) {
            courseCache.writeIfChanged(key, page + 1, files, next)
        } else if (last == null || last.first <= page) {
            complete(null)
            return@load
        }
        if (PlaybackQueueState.listKey != listKey || !isCurrentCourse()) {
            complete(null)
            return@load
        }
        PlaybackQueueState.updateEntries(sameMediaKind(entry, courseCache.readAll(key)), playbackOrder(entry, listKey))
        renderCourseSwitch()
        complete(PlaybackQueueState.entries)
    }
}


internal fun MainActivity.loadMoreDiskCourses(
    entry: PanEntry,
    listKey: String?,
    isCurrentCourse: () -> Boolean,
    done: (List<PanEntry>?) -> Unit,
) {
    val key = directoryCacheKey(entry, listKey) ?: return done(null)
    if (!key.startsWith("disk:")) return done(null)
    val (page, cached) = courseCache.lastPage(key) ?: return done(null)
    if (cached.nextCursor != "more") return done(null)
    val dir = if (key == "disk:roots") {
        "/"
    } else {
        PanApi.readablePath(entry.path).substringBeforeLast('/').ifEmpty { "/" }
    }
    ensureBdstoken(
        onReady = { token ->
            val request = BaiduPersonalDrive(token).list(dir, page + 1, 100)
            load(
                request.url, lane = RequestLane.COURSE,
                onCancelled = { done(null) }, onFailure = { done(null) },
            ) { json ->
                if (PlaybackQueueState.listKey != listKey || !isCurrentCourse()) {
                    done(null)
                    return@load
                }
                val (files, hasMore) = request.decode(json)
                val last = courseCache.lastPage(key)
                if (last?.first != page || last.second != cached) {
                    done(null)
                    return@load
                }
                val hasNewFiles = files.isNotEmpty() && files.map { it.fileId } != cached.entries.map { it.fileId }
                courseCache.writeIfChanged(key, page + 1, files, if (hasMore && hasNewFiles) "more" else "")
                diskIndexCache = null
                PlaybackQueueState.updateEntries(
                    sameMediaKind(entry, courseCache.readAll(key)),
                    playbackOrder(entry, listKey),
                )
                renderCourseSwitch()
                done(PlaybackQueueState.entries)
            }
        },
        onFailure = { done(null) },
    )
}


internal fun MainActivity.hasMoreCourses(entry: PanEntry, listKey: String?): Boolean {
    if (entry.provider == SourceProvider.QUARK) return false
    val key = directoryCacheKey(entry, listKey) ?: return false
    val (_, cached) = courseCache.lastPage(key) ?: return false
    return if (entry.isDisk) cached.nextCursor == "more" else nextDirectoryPage(entry, listKey) != null
}


internal fun diskPlaybackListKey(cacheKey: String): String =
    if (cacheKey == "disk:roots") "D:root" else "D:${cacheKey.removePrefix("disk:dir:")}"


internal fun directoryCacheKey(entry: PanEntry, listKey: String?): String? = when {
    listKey == "D:root" && entry.isDisk -> "disk:roots"
    listKey?.startsWith("D:") == true && entry.isDisk -> "disk:dir:${listKey.removePrefix("D:")}"
    listKey == "G:${entry.gid}" -> "roots:${entry.gid}"
    listKey?.startsWith("G:${entry.gid}:") == true -> "dir:${listKey.removePrefix("G:")}"
    else -> null
}


internal fun MainActivity.styleContent() {
    content.setBackgroundColor(color(R.color.transparent))
}


internal fun MainActivity.addCourseRows(
    container: LinearLayout,
    entries: List<PanEntry>,
    transferred: Set<String> = emptySet(),
    playbackEntries: List<PanEntry> = entries,
) {
    val favoriteKeys = favorites.all().map(::entryKey).toSet()
    val favoriteDirectories = favoriteDirectorySourceIds()
    val sourceNames = if (screen == Screen.FAVORITES) {
        shareSources().associate { it.id to it.name }
    } else {
        emptyMap()
    }
    fun fileRow(entry: PanEntry): View {
        val starred = entryKey(entry) in favoriteKeys || entry.favoriteDirectorySourceId() in favoriteDirectories
        return courseRow(entry, entries, playbackEntries, transferred, starred, sourceNames)
    }
    // 首页监控列表只有几条，平板上单列撑满；网盘与来源页才用双列网格。
    if (!hasWideWindow || screen == Screen.HOME) {
        entries.forEach { container.addView(fileRow(it)) }
    } else {
        entries.chunked(2).forEach { pair ->
            val line = row()
            pair.forEachIndexed { index, entry ->
                val params = LinearLayout.LayoutParams(0, -2, 1f)
                if (index == 0 && pair.size == 2) params.rightMargin = dp(8)
                line.addView(fileRow(entry), params)
            }
            if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, -2, 1f))
            container.addView(line)
        }
    }
    hideLastDivider(container)
}


/** 列表末尾不画分隔线：去掉卡片描边后，最后一行的线会孤零零悬在页面背景上。 */
private fun MainActivity.hideLastDivider(container: LinearLayout) {
    var last: View? = null
    fun walk(view: View) {
        if (view.id == R.id.itemDivider) last = view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
    }
    for (index in 0 until container.childCount) walk(container.getChildAt(index))
    last?.visibility = View.GONE
}


private fun MainActivity.courseRow(
    entry: PanEntry,
    entries: List<PanEntry>,
    playbackEntries: List<PanEntry>,
    transferred: Set<String>,
    starred: Boolean,
    sourceNames: Map<String, String>,
): View {
    val format = formatOf(entry)
    val kind = PanApi.kindOf(entry)
    val row = layoutInflater.inflate(R.layout.item_course, content, false)
    row.tag = entryKey(entry)
    val fmt = row.findViewById<ImageView>(R.id.fmt)
    paintMediaIcon(fmt, kind, entry.directory)
    if (pendingAudioRequest?.entry?.let(::entryKey) == row.tag) row.paintAudioLoading(true)
    row.findViewById<TextView>(R.id.itemTitle).text = entry.name
    // 兼容旧收藏/历史里已持久化的编码路径；无斜杠时不再把整串路径回显到 meta
    val folder = PanApi.readablePath(entry.path)
        .substringBeforeLast('/', "")
        .substringAfterLast('/')
    val size = entry.size.toLongOrNull()?.let { if (it >= 1024 * 1024) "${it / 1024 / 1024} MB" else "" }.orEmpty()
    val kindName = mediaKindLabel(kind, entry.directory, format)
    val source = when {
        screen != Screen.FAVORITES -> ""
        entry.isDisk -> if (entry.provider == SourceProvider.QUARK) "夸克网盘" else "百度网盘"
        else -> sourceNames[entry.gid] ?: "共享文件库"
    }
    val transferredLabel = if (matchesTransferred(entry, transferred)) "已转存" else ""
    row.findViewById<TextView>(R.id.itemMeta).text = when {
        isHomeRoot() && entry.modifiedAt > 0 -> {
            val millis = if (entry.modifiedAt < 10_000_000_000L) entry.modifiedAt * 1_000 else entry.modifiedAt
            val time = if (DateUtils.isToday(millis)) "今天 ${DateUtils.formatDateTime(this, millis, DateUtils.FORMAT_SHOW_TIME)}"
            else DateUtils.formatDateTime(this, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
            listOf(kindName, time).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        isHomeRoot() -> kindName
        screen == Screen.DISK && !selectionMode -> when {
            entry.directory -> size
            else -> listOf(kindName, size).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        else -> listOf(source, transferredLabel, kindName, folder, size)
            .filter { it.isNotEmpty() }.joinToString(" · ")
    }
    val side = row.findViewById<ImageView>(R.id.itemSide)
    side.visibility = if (selectionMode && (screen == Screen.DISK || screen == Screen.GROUPS)) View.GONE else View.VISIBLE
    side.tag = favoriteTag(entry)
    paintFavorite(side, starred)
    side.setOnClickListener { toggleFavorite(entry) }
    val mark = progressMark(entry)
    if (mark != null) {
        row.findViewById<View>(R.id.itemFoot).visibility = View.VISIBLE
        val time = row.findViewById<TextView>(R.id.footTime)
        time.text = mark.first
        time.setTextColor(color(if (mark.second) R.color.ok else R.color.ink3))
        row.findViewById<View>(R.id.footDot).setBackgroundResource(
            if (mark.second) R.drawable.bg_dot_ok else R.drawable.bg_dot_accent,
        )
    }
    val check = row.findViewById<ImageView>(R.id.itemCheck)
    if (selectionMode) {
        val checked = entryKey(entry) in selectedKeys
        check.visibility = View.VISIBLE
        check.paintSelectionCircle(checked)
        row.isSelected = (screen == Screen.DISK || screen == Screen.GROUPS) && checked
        ViewCompat.setStateDescription(row, if (checked) "已选" else "未选")
        row.setOnClickListener { toggleSelection(entry) }
        row.setOnLongClickListener(null)
    } else {
        check.visibility = View.GONE
        val actionEntries = if (kind == MediaKind.AUDIO || kind == MediaKind.VIDEO) playbackEntries else entries
        row.setOnClickListener { openEntry(entry, actionEntries, currentPlaybackListKey()) }
        row.setOnLongClickListener {
            // 网盘页与群组页长按都直接进入多选并选中该项，交互口径统一；
            // 首页 / 收藏页长按仍弹单条操作菜单。
            if ((screen == Screen.DISK && entry.isDisk) || screen == Screen.GROUPS) {
                enterSelection(entry)
            } else {
                showEntryActions(entry, actionEntries)
            }
            true
        }
    }
    return row
}


internal fun View.paintAudioLoading(loading: Boolean) {
    findViewById<View>(R.id.fmt).visibility = if (loading) View.INVISIBLE else View.VISIBLE
    findViewById<View>(R.id.itemAudioLoading).visibility = if (loading) View.VISIBLE else View.GONE
}


internal fun MainActivity.currentPlaybackListKey(): String {
    val parent = folders.lastOrNull()
    return when {
        screen == Screen.RECENT -> recentUpdateKey(recentSource)
        parent != null && parent.isDisk -> "D:${parent.fileId}"
        parent != null -> "G:${parent.gid}:${parent.messageId}:${parent.fileId}"
        screen == Screen.DISK -> "D:root"
        isDirectorySource(browseSourceId) && (screen == Screen.HOME || screen == Screen.GROUPS) ->
            diskPlaybackListKey(sourceRootCacheKey(browseSourceId))
        screen == Screen.GROUPS || isHomeRoot() -> "G:$browseSourceId"
        else -> "${screen}:$browseSourceId"
    }
}


internal fun MainActivity.selectPlayback(entry: PanEntry, entries: List<PanEntry>, listKey: String? = null) {
    val directory = playbackDirectory(entry, listKey)
    val queue = directory?.second ?: courseSiblings(entry, entries)
    pendingQueue = QueueSelection(entry, queue, directory?.first)
}


internal fun MainActivity.extendPlaybackQueue(entries: List<PanEntry>) {
    val anchor = PlaybackQueueState.anchor ?: return
    if (PlaybackQueueState.listKey != currentPlaybackListKey() || entries.none { sameEntry(it, anchor) }) return
    if (PanApi.kindOf(anchor) == MediaKind.VIDEO && videoPage != null) return
    val listKey = PlaybackQueueState.listKey
    val source = playbackDirectory(anchor, listKey)?.second ?: return
    PlaybackQueueState.updateEntries(source, playbackOrder(anchor, listKey))
}


internal fun MainActivity.currentAudioEntry(player: Player): PanEntry? {
    if (!ownsAudio(player)) return null
    val item = player.currentMediaItem ?: return null
    val extras = item.mediaMetadata.extras ?: return null
    val origin = runCatching { EntryOrigin.valueOf(extras.getString("origin") ?: "GROUP") }
        .getOrDefault(EntryOrigin.GROUP)
    return PanEntry(
        extras.getString("gid").orEmpty(), extras.getString("message").orEmpty(),
        extras.getString("owner").orEmpty(), item.mediaId, item.mediaMetadata.title?.toString().orEmpty(),
        extras.getString("path").orEmpty(), extras.getString("size").orEmpty(), false, origin,
    )
}


internal fun MainActivity.siblingOf(entry: PanEntry, delta: Int): PanEntry? {
    val index = PlaybackQueueState.entries.indexOfFirst { sameEntry(it, entry) }
    return if (index >= 0) PlaybackQueueState.entries.getOrNull(index + delta) else null
}


internal fun MainActivity.renderCourseSwitch() {
    // 课程切换已收敛到播放页内（VideoPlaybackPage 的上一节/下一节、音频页动作栏）。
    // 主界面底部 include 的 courseSwitch 是早期遗留控件：关闭视频播放页时
    // PlaybackQueueState.anchor 不清空，目录页会残留一条「第 X / N 节」却没有任何
    // 播放内容的切换条。按产品决策：目录页彻底不显示它。
    // 保留本函数是因为播放确认、排序、加载更多、设置页等多处仍会调用它，统一在此收敛。
    courseSwitch.visibility = View.GONE
}


internal fun MainActivity.advanceAfterEnd(
    entry: PanEntry,
    isCurrent: () -> Boolean,
    onUnavailable: () -> Unit = {},
    playNext: () -> Unit,
) {
    val listKey = PlaybackQueueState.listKey
    fun canAdvance() = hasActiveSession(entry.provider) && !isFinishing && !isDestroyed &&
        PlaybackQueueState.listKey == listKey && isCurrent() &&
        PlaybackQueueState.entries.any { sameEntry(it, entry) }

    fun tryNext() {
        if (!canAdvance()) return onUnavailable()
        if (siblingOf(entry, 1) != null) {
            playNext()
            return
        }
        if (automaticCourseLoad?.let { sameEntry(it, entry) } == true) return
        if (!hasMoreCourses(entry, listKey)) return onUnavailable()
        automaticCourseLoad = entry
        loadMoreCourses(entry, listKey, ::canAdvance) { courses ->
            if (automaticCourseLoad === entry) {
                automaticCourseLoad = null
                if (courses != null) tryNext() else onUnavailable()
            } else {
                onUnavailable()
            }
        }
    }
    tryNext()
}


internal fun MainActivity.playSibling(
    entry: PanEntry,
    delta: Int,
    automatic: Boolean = false,
    route: PlaybackRoute = PlaybackRoute.AUDIO,
    videoState: VideoPlaybackPage.Snapshot? = null,
) {
    if (!hasActiveSession(entry.provider) || isFinishing || isDestroyed) return
    val target = siblingOf(entry, delta) ?: return
    when (PanApi.kindOf(target)) {
        MediaKind.AUDIO -> resolveAudio(target, route, openPlayer = !automatic)
        MediaKind.VIDEO -> {
            startVideo(
                target, audioOnly = videoState?.audioOnly == true,
                fullscreen = videoState?.fullscreen == true,
            )
        }
        else -> Unit
    }
}
