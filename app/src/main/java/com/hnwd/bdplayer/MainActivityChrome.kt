package com.hnwd.bdplayer

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.isNotEmpty

/**
 * 页面外壳：导航、筛选、面包屑、通用弹窗与窗口布局。
 *
 * 从 MainActivity.kt 按域原样搬出的扩展函数：函数体与语义未改，
 * 仅把 private 提升为 internal，并用 this@? 保真原 this@MainActivity 引用。
 */

internal fun MainActivity.restoreNavigationState(state: Bundle?) {
    if (state == null) return
    val restored = runCatching { Screen.valueOf(state.getString(MainActivity.STATE_SCREEN).orEmpty()) }.getOrNull()
        ?: return
    screen = restored
    if (restored == Screen.RECENT) {
        recentSource = state.getString("recent_source").orEmpty()
        recentAccount = state.getString("recent_account").orEmpty()
        if (recentSource.isEmpty() || recentAccount != AccountScope.current) {
            screen = Screen.HOME
        } else {
            recentOrigin = if (state.getString("recent_origin") == Screen.GROUPS.name) Screen.GROUPS else Screen.HOME
            recentOriginHomeLibrary = state.getBoolean("recent_origin_home_library")
            recentOriginFromFavorites = state.getBoolean("recent_origin_from_favorites")
            recentFilter = MediaFilter.entries.firstOrNull { it.name == state.getString("recent_filter") }
                ?: MediaFilter.ALL
        }
    }
    addressBookOpen = restored == Screen.GROUPS && state.getBoolean("address_book_open")
    favoritesOriginAddressBook = state.getBoolean("favorites_origin_address_book")
    if (restored == Screen.DISK || restored == Screen.GROUPS) {
        val legacyRootDepth = if (state.getBoolean("favorite_folder_open")) 1 else -1
        favoriteFolderRootDepth = state.getInt("favorite_folder_root_depth", legacyRootDepth).takeIf { it >= 0 }
    }
    homeSourceLibraryOpen = restored == Screen.GROUPS && state.getBoolean("home_source_library_open")
    favoritesScrollY = state.getInt("favorites_scroll")
    favoriteTab = runCatching { FavoriteTab.valueOf(state.getString("favorite_tab").orEmpty()) }
        .getOrDefault(FavoriteTab.DIRECTORY)
    recent = screen == Screen.HOME
    mediaFilter = runCatching { MediaFilter.valueOf(state.getString(MainActivity.STATE_FILTER).orEmpty()) }
        .getOrDefault(MediaFilter.ALL)
    transferredOnly = state.getBoolean(MainActivity.STATE_TRANSFERRED_ONLY, false)
    favoritesOrigin = runCatching {
        Screen.valueOf(state.getString(MainActivity.STATE_FAVORITES_ORIGIN).orEmpty())
    }.getOrDefault(Screen.HOME)
    folders.clear()
    if (restored == Screen.DISK || restored == Screen.GROUPS || restored == Screen.HOME) {
        val trail = decodeEntries(state.getString(MainActivity.STATE_FOLDERS))
        if (restored == Screen.DISK || sourceFolderTrailMatches(browseSourceId, trail)) folders.addAll(trail)
    }
}


internal fun MainActivity.showScreen(target: Screen) {
    clearSelectionIfActive()
    val browsingFavorite = favoriteFolderRootDepth != null
    if (screen == target && !browsingFavorite) {
        contentScroll.scrollTo(0, 0)
        refresh()
        return
    }
    if (browsingFavorite && target == Screen.FAVORITES) {
        tabScroll[Screen.FAVORITES] = favoritesScrollY
    }
    if (screen != Screen.FAVORITES && screen != Screen.RECENT && !browsingFavorite) {
        tabFolders[screen] = folders.toList()
        tabScroll[screen] = contentScroll.scrollY
    }
    screen = target
    favoriteFolderRootDepth = null
    homeSourceLibraryOpen = false
    if (target != Screen.GROUPS) addressBookOpen = false
    recent = target == Screen.HOME
    transferredOnly = false
    folders.clear()
    if (target == Screen.DISK || target == Screen.GROUPS || target == Screen.HOME) {
        tabFolders[target]?.let { folders.addAll(it) }
    }
    courseEntries.clear()
    courseParentKey = ""
    contentScroll.scrollTo(0, 0)
    updateNav()
    refresh()
    scrollAfterLayout(tabScroll[target] ?: 0)
}


internal fun MainActivity.openFavorites() {
    if (screen == Screen.FAVORITES) return
    if (favoriteFolderRootDepth != null) {
        showScreen(Screen.FAVORITES)
        return
    }
    // 从哪进来就回哪：设置页点夸克网盘也会跳收藏（目录管理统一在那里），
    // 返回时应该回到设置而不是被丢到首页。
    favoritesOrigin = screen
    favoritesOriginAddressBook = addressBookOpen
    showScreen(Screen.FAVORITES)
}


internal fun MainActivity.closeFavorites() {
    if (screen != Screen.FAVORITES) return
    if (favoritesOrigin == Screen.GROUPS && favoritesOriginAddressBook) openAddressBook()
    else showScreen(favoritesOrigin)
}


internal fun MainActivity.updateFilterChips() {
    MediaFilter.entries.forEach { filter ->
        val chip = mediaChips[filter.ordinal]
        chip.isSelected = filter == mediaFilter
        setTabActive(chip, chip.isSelected)
    }
    transferredChip.isSelected = transferredOnly
    setTabActive(transferredChip, transferredOnly)
}


internal fun MainActivity.showAvailableMediaFilters(kinds: Set<MediaKind>, includeSelected: Boolean = false) {
    MediaFilter.entries.forEach { filter ->
        val available = filter == MediaFilter.ALL || (includeSelected && filter == mediaFilter) ||
            kinds.any(filter::includes)
        mediaChips[filter.ordinal].visibility = if (available) View.VISIBLE else View.GONE
    }
}


internal val navScreens = listOf(Screen.HOME, Screen.DISK, Screen.FAVORITES, Screen.SETTINGS)

internal fun MainActivity.updateNav() {
    val screens = navScreens
    val active = screens.indexOf(when {
        favoriteFolderRootDepth != null -> Screen.FAVORITES
        screen == Screen.GROUPS -> Screen.DISK
        screen == Screen.RECENT && recentOriginFromFavorites -> Screen.FAVORITES
        screen == Screen.RECENT -> if (recentOrigin == Screen.GROUPS) Screen.DISK else Screen.HOME
        else -> screen
    })
    val titles = listOf("首页", "网盘", "收藏", "设置")
    val icons = listOf(R.drawable.ic_home, R.drawable.ic_cloud, R.drawable.ic_star, R.drawable.ic_settings)
    navRoots.forEachIndexed { index, root ->
        val on = index == active
        root.isSelected = on
        root.findViewById<View>(R.id.navIndicator).setBackgroundResource(
            if (on && navigationLayout != MainNavigationLayout.SIDEBAR) R.drawable.bg_nav_pill_on
            else R.color.transparent,
        )
        root.findViewById<ImageView>(R.id.navIcon).apply {
            setImageResource(icons[index])
            setColorFilter(color(if (on) R.color.accentInk else R.color.ink3))
        }
        val label = root.findViewById<TextView>(R.id.navLabel)
        label.text = titles[index]
        label.setTextColor(color(if (on) R.color.ink else R.color.ink3))
        label.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    shell.findViewById<TextView>(R.id.btnQuarkDrive).apply {
        val browsing = screen == Screen.GROUPS
        visibility = if (screen == Screen.DISK || browsing) View.VISIBLE else View.GONE
        val currentProvider = when {
            screen == Screen.DISK -> diskProvider
            addressBookOpen -> SourceProvider.BAIDU
            else -> providerOfSourceId(gid)
        }
        text = when (currentProvider) {
            SourceProvider.QUARK -> "夸克网盘"
            SourceProvider.BAIDU -> "百度网盘"
        }
        contentDescription = "切换网盘，当前为 $text"
        setOnClickListener { chooseProvider() }
    }
    renderSourcePicker()
    // LogoBar 四页常驻：收藏页不再单独隐藏，切 tab 时顶部高度不再跳动。
    shell.findViewById<View>(R.id.brandRow).visibility = View.VISIBLE
    val browsing = screen == Screen.HOME || screen == Screen.DISK || screen == Screen.GROUPS
    val inFolder = folders.isNotEmpty()
    // 网盘页与群组页多选时都收起标题/筛选行，让顶部只留 selection bar、底部只留 ActionGrid。
    val gridSelection = selectionMode && (screen == Screen.DISK || screen == Screen.GROUPS)
    shell.findViewById<View>(R.id.titleRow).visibility =
        if (gridSelection) View.GONE else View.VISIBLE
    shell.findViewById<View>(R.id.sourceRow).visibility =
        if (gridSelection) View.GONE else View.VISIBLE
    sourceButton.visibility = if (screen == Screen.GROUPS && !addressBookOpen && !isBaiduAddressSource(gid)) View.VISIBLE else View.GONE
    btnBack.visibility = if (screen == Screen.RECENT || screen == Screen.GROUPS ||
        (browsing && folders.isNotEmpty())
    ) View.VISIBLE else View.GONE
    val sections = shell.findViewById<View>(R.id.driveSections)
    sections.visibility = if (!selectionMode && sectionsVisible()) View.VISIBLE else View.GONE
    setSegmentActive(sections.findViewById(R.id.drivePersonal), screen == Screen.DISK)
    setSegmentActive(sections.findViewById(R.id.driveContacts), screen == Screen.GROUPS)
    updateHomeColumns()
    appSub.visibility = when {
        isHomeRoot() -> View.GONE
        // 路径里已经有层级，不再写「第 N 级目录」。
        inFolder -> View.GONE
        screen == Screen.DISK -> View.GONE
        // 群组的来源类型（群组 / 联系人 / 关注目录）只在根层有意义，进目录后交给路径。
        screen == Screen.GROUPS -> View.VISIBLE
        else -> View.GONE
    }
    refreshButton.visibility = if (browsing && !addressBookOpen && !isHomeRoot()) View.VISIBLE else View.GONE
    searchButton.visibility = if (browsing && hasActiveSession(SourceProvider.BAIDU)) View.VISIBLE else View.GONE
    if (fabReady()) {
        val diskManage = screen == Screen.DISK && hasActiveSession() && !selectionMode
        fabAdd.visibility = if (diskManage) View.VISIBLE else View.GONE
        updateFabPosition()
    }
    // 一级页才用大标题；进目录后标题位置交给路径（crumbsScroll），不再重复一次目录名。
    title.setTextSize(28f)
    title.visibility = if (inFolder) View.GONE else View.VISIBLE
    crumbsScroll.visibility =
        if (browsing && inFolder && !addressBookOpen) View.VISIBLE else View.GONE
    sectionRow.visibility = if (browsing && !gridSelection && !addressBookOpen) View.VISIBLE else View.GONE
    sectionTitle.text = when (screen) {
        Screen.HOME -> if (isHomeRoot()) "当前目录" else "文件"
        Screen.DISK, Screen.GROUPS -> "文件"
        else -> ""
    }
}


private fun MainActivity.updateHomeColumns() {
    val root = shell.findViewById<LinearLayout>(R.id.browseColumns)
    val directory = shell.findViewById<LinearLayout>(R.id.directoryColumn)
    val home = isHomeRoot()
    val wide = home && navigationLayout == MainNavigationLayout.SIDEBAR
    root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    historyPanel.visibility = if (home) View.VISIBLE else View.GONE
    historyPanel.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else -1, -2, if (wide) 2f else 0f)
    directory.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else -1, -2, if (wide) 3f else 0f)
}

internal fun MainActivity.renderCrumbs() {
    crumbsRow.removeAllViews()
    fun addCrumb(label: String, current: Boolean, action: (() -> Unit)?) {
        crumbsRow.addView(TextView(this).apply {
            text = label
            // 路径即标题：当前级实色加粗，祖先级淡色可点，不再套胶囊底色。
            textSize = 17f
            typeface = if (current) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(color(if (current) R.color.ink else R.color.ink3))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            isClickable = action != null
            setOnClickListener { action?.invoke() }
        })
    }
    fun addSeparator() {
        crumbsRow.addView(TextView(this).apply {
            text = "›"
            textSize = 15f
            setTextColor(color(R.color.ink3))
            setPadding(dp(5), 0, dp(5), 0)
        })
    }
    val rootLabel = when (screen) {
        // 夸克来源的根就是「夸克网盘」，别写成「我的网盘」与右上角胶囊自相矛盾。
        Screen.DISK -> if (diskProvider == SourceProvider.QUARK) "夸克网盘" else "我的网盘"
        Screen.HOME -> "首页"
        Screen.GROUPS -> shareSources().firstOrNull { it.id == gid }?.name ?: "共享文件库"
        else -> "根目录"
    }
    // 两层以内全展开；更深的把中间层折成「…」，否则一行放不下会把根级挤出屏幕。
    val labels = listOf(rootLabel) + folders.map { it.name }
    if (labels.size <= 2) {
        labels.forEachIndexed { index, name ->
            if (index > 0) addSeparator()
            val current = index == labels.lastIndex
            addCrumb(name, current, if (current) null else ({ returnToFolder(index) }))
        }
    } else {
        addCrumb(rootLabel, false) { returnToFolder(0) }
        addSeparator()
        addCrumb("…", false) { returnToFolder(0) }
        addSeparator()
        addCrumb(labels.last(), true, null)
    }
    crumbsScroll.visibility =
        if (folders.isNotEmpty() && !addressBookOpen) View.VISIBLE else View.GONE
    if (crumbsScroll.isVisible) {
        // 只有真的放不下才滚到当前级；能放全时保持从根开始，别把起点裁掉。
        crumbsScroll.post {
            val scroll = crumbsScroll as? android.widget.HorizontalScrollView ?: return@post
            if (crumbsRow.width > scroll.width) scroll.fullScroll(View.FOCUS_RIGHT)
        }
    }
}


internal fun MainActivity.showChoiceSheet(
    title: String,
    subtitle: String? = null,
    choices: List<SheetChoice>,
    multi: Boolean = false,
    confirmLabel: String? = null,
    onSelect: ((SheetChoice) -> Unit)? = null,
    onConfirm: ((List<SheetChoice>) -> Unit)? = null,
    footerActions: List<Pair<String, () -> Unit>> = emptyList(),
    maxSelections: Int? = null,
    groupLimits: Map<String, Int> = emptyMap(),
    showVisibility: Boolean = false,
) {
    if (choices.isEmpty()) return
    val checked = BooleanArray(choices.size) { choices[it].checked }
    val view = layoutInflater.inflate(R.layout.dialog_choice_sheet, null, false)
    view.findViewById<TextView>(R.id.choiceTitle).text = title
    val subtitleView = view.findViewById<TextView>(R.id.choiceSubtitle)
    if (subtitle.isNullOrEmpty()) {
        subtitleView.visibility = View.GONE
    } else {
        subtitleView.text = subtitle
        subtitleView.visibility = View.VISIBLE
    }
    val list = view.findViewById<ListView>(R.id.choiceList)
    val adapter = object : BaseAdapter() {
        override fun getCount() = choices.size
        override fun getItem(position: Int) = choices[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: layoutInflater.inflate(R.layout.item_choice, parent, false)
            val choice = choices[position]
            row.findViewById<TextView>(R.id.choiceGroup).apply {
                text = choice.group
                visibility = if (choice.group.isNotEmpty() && choices.getOrNull(position - 1)?.group != choice.group)
                    View.VISIBLE else View.GONE
            }
            val label = row.findViewById<TextView>(R.id.choiceLabel)
            label.text = choice.title
            label.setTextColor(color(if (checked[position]) R.color.accentInk else R.color.ink))
            val meta = row.findViewById<TextView>(R.id.choiceMeta)
            val metadata = if (showVisibility) {
                if (checked[position]) "在拾课显示" else "从拾课隐藏"
            } else choice.meta
            if (metadata.isEmpty()) {
                meta.visibility = View.GONE
            } else {
                meta.text = metadata
                meta.visibility = View.VISIBLE
            }
            row.findViewById<View>(R.id.choiceCheck).visibility =
                if (checked[position]) View.VISIBLE else View.GONE
            row.findViewById<View>(R.id.choiceDivider).visibility =
                if (position == choices.lastIndex) View.GONE else View.VISIBLE
            return row
        }
    }
    list.adapter = adapter
    val dialog = Dialog(this)
    dialog.setContentView(view)
    val footer = view.findViewById<LinearLayout>(R.id.choiceFooter)
    val actions = view.findViewById<LinearLayout>(R.id.choiceActions)
    var footerHeight = 0
    fun addAction(label: String, primary: Boolean, enabledToConfirm: () -> Boolean = { true }, action: () -> Unit) {
        val button = TextView(this@showChoiceSheet).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(18), 0, dp(18), 0)
            if (primary) {
                setBackgroundResource(R.drawable.bg_search_action)
                setTextColor(color(R.color.onAccent))
            } else {
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(color(R.color.ink2))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!enabledToConfirm()) return@setOnClickListener
                dialog.dismiss()
                action()
            }
        }
        val params = LinearLayout.LayoutParams(-2, dp(44))
        if (actions.isNotEmpty()) params.marginStart = dp(8)
        actions.addView(button, params)
    }
    if (multi && confirmLabel != null) {
        addAction("取消", false) { }
        addAction(confirmLabel, true, enabledToConfirm = {
            val withinLimit = maxSelections == null || checked.count { it } <= maxSelections
            if (!withinLimit) toast("最多选择 $maxSelections 项")
            val overGroup = groupLimits.entries.firstOrNull { (group, limit) ->
                choices.indices.count { checked[it] && choices[it].group == group } > limit
            }
            if (overGroup != null) toast("${overGroup.key}最多选择 ${overGroup.value} 项")
            withinLimit && overGroup == null
        }) {
            onConfirm?.invoke(choices.filterIndexed { index, _ -> checked[index] })
        }
        footer.visibility = View.VISIBLE
        footerHeight = dp(66)
    } else if (footerActions.isNotEmpty()) {
        footerActions.forEachIndexed { index, pair ->
            addAction(pair.first, index == footerActions.lastIndex) { pair.second() }
        }
        footer.visibility = View.VISIBLE
        footerHeight = dp(66)
    }
    list.setOnItemClickListener { _, _, position, _ ->
        val choice = choices[position]
        if (multi) {
            if (!checked[position] && maxSelections != null && checked.count { it } >= maxSelections) {
                toast("最多选择 $maxSelections 项")
                return@setOnItemClickListener
            }
            val groupLimit = groupLimits[choice.group]
            if (!checked[position] && groupLimit != null &&
                choices.indices.count { checked[it] && choices[it].group == choice.group } >= groupLimit
            ) {
                toast("${choice.group}最多选择 $groupLimit 项")
                return@setOnItemClickListener
            }
            checked[position] = !checked[position]
            adapter.notifyDataSetChanged()
        } else {
            dialog.dismiss()
            onSelect?.invoke(choice)
        }
    }
    sizeSheet(dialog) { available ->
        val maxHeight = sheetMaxHeight(available)
        (dp(132) + minOf(choices.size, 8) * dp(56) + footerHeight)
            .coerceIn(minOf(dp(260), maxHeight), maxHeight)
    }
    dialog.window?.apply {
        setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        setDimAmount(0.45f)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setWindowAnimations(R.style.SearchSheetAnimation)
    }
    dialog.setCanceledOnTouchOutside(true)
    view.findViewById<ImageView>(R.id.choiceClose).setOnClickListener { dialog.dismiss() }
    dialog.show()
}


internal fun MainActivity.showThemeDialog() {
    val modes = listOf(ThemeStore.SYSTEM, ThemeStore.LIGHT, ThemeStore.DARK)
    val current = modes.indexOf(ThemeStore.mode(this)).coerceAtLeast(0)
    showChoiceSheet(
        title = "外观",
        subtitle = "选择界面配色",
        choices = modes.mapIndexed { index, mode ->
            SheetChoice(ThemeStore.label(mode), checked = index == current, tag = mode)
        },
        onSelect = { choice ->
            val mode = choice.tag as String
            ThemeStore.set(this, mode, screen.name)
            findViewById<TextView>(R.id.setThemeValue)?.text = ThemeStore.label(mode)
        },
    )
}


internal fun MainActivity.showQualityDialog() {
    val current = VideoQualityStore.get(this)
    showChoiceSheet(
        title = "在线播放清晰度",
        subtitle = "取不到所选档位时自动降档",
        choices = VideoQuality.entries.map { quality ->
            SheetChoice(quality.label, checked = quality == current, tag = quality)
        },
        onSelect = { choice ->
            val quality = choice.tag as VideoQuality
            VideoQualityStore.set(this, quality)
            findViewById<TextView>(R.id.setQualityValue)?.text = quality.label
        },
    )
}


internal fun MainActivity.hasFilterOptions(entries: List<PanEntry>): Boolean =
    entries.map(PanApi::kindOf).distinct().size >= 2


internal fun MainActivity.transferredIndex(): Set<String> =
    diskIndexCache ?: (courseCache.diskIndex() + diskSearchFingerprints).also { diskIndexCache = it }


internal fun MainActivity.matchesTransferred(entry: PanEntry, index: Set<String>): Boolean =
    !entry.directory && entry.md5.isNotEmpty() &&
        index.contains("${PanApi.md5Key(entry.md5)}:${entry.size}")


internal fun MainActivity.updateWindowLayout() {
    val pagePad = resources.getDimensionPixelSize(R.dimen.page_pad)
    shell.findViewById<View>(R.id.brandRow).apply {
        setPaddingRelative(pagePad, paddingTop, paddingEnd, paddingBottom)
    }
    // 横向滚动条的内边距只留在滚动层一级：外层再垫一层会让筛选/面包屑比标题多缩进一个 page_pad
    listOf(
        shell.findViewById<View>(R.id.titleRow), shell.findViewById<View>(R.id.sourceRow), historyPanel, sectionRow,
        shell.findViewById<View>(R.id.filterScroll), crumbsScroll,
        shell.findViewById<View>(R.id.batchBar), status, content,
    ).forEach { it.setPaddingRelative(pagePad, it.paddingTop, pagePad, it.paddingBottom) }
    listOf(courseSwitch, shell.findViewById<View>(R.id.homeRefreshNotice)).forEach { view ->
        view.layoutParams = (view.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = pagePad
            marginEnd = pagePad
        }
    }
    nowPlaying.layoutParams = nowPlaying.layoutParams.apply {
        width = resources.getDimensionPixelSize(R.dimen.mini_player_width)
    }
    shell.requestLayout()
    val layout = MainNavigationLayout.forWidth(resources.configuration.screenWidthDp)
    if (navigationLayout == layout) return

    val tabBar = (if (navigationLayout == MainNavigationLayout.BOTTOM) shell else navigationRail)
        .findViewById<LinearLayout>(R.id.tabBar)
    navigationLayout = layout
    val railVisible = layout != MainNavigationLayout.BOTTOM
    val expanded = layout == MainNavigationLayout.SIDEBAR
    (tabBar.parent as ViewGroup).removeView(tabBar)
    val tabItems = tabBar.findViewById<LinearLayout>(R.id.tabItems)
    tabItems.orientation = if (railVisible) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    tabBar.findViewById<View>(R.id.tabDivider).visibility = if (railVisible) View.GONE else View.VISIBLE
    val railSpacer = tabItems.findViewWithTag<View>("rail_spacer")
    if (railVisible) {
        // 主 tab 置顶、设置沉底：中间用弹性占位撑开整列高度
        tabItems.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        tabItems.setPaddingRelative(dp(10), dp(8), dp(10), dp(10))
        if (railSpacer == null) {
            tabItems.addView(
                View(this).apply { tag = "rail_spacer" },
                tabItems.childCount - 1,
                LinearLayout.LayoutParams(-1, 0, 1f),
            )
        }
    } else {
        railSpacer?.let { tabItems.removeView(it) }
        tabItems.layoutParams = LinearLayout.LayoutParams(-1, -2)
        tabItems.setPaddingRelative(dp(8), dp(6), dp(8), dp(8))
    }
    val borderless = android.util.TypedValue().let { tv ->
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        tv.resourceId
    }
    navRoots.forEach { tab ->
        val row = tab as LinearLayout
        val iconBox = row.getChildAt(0) as FrameLayout
        val icon = row.findViewById<ImageView>(R.id.navIcon)
        val label = row.findViewById<TextView>(R.id.navLabel)
        if (expanded) {
            tab.layoutParams = LinearLayout.LayoutParams(-1, dp(48))
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPaddingRelative(dp(14), 0, dp(10), 0)
            row.setBackgroundResource(R.drawable.bg_nav_row)
            iconBox.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            icon.layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            label.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) }
            label.textSize = 14f
        } else {
            tab.layoutParams = if (railVisible) LinearLayout.LayoutParams(-1, dp(64))
            else LinearLayout.LayoutParams(0, -2, 1f)
            row.orientation = LinearLayout.VERTICAL
            row.gravity = Gravity.CENTER
            row.setPaddingRelative(0, 0, 0, 0)
            row.setBackgroundResource(borderless)
            iconBox.layoutParams = LinearLayout.LayoutParams(dp(64), dp(32))
            icon.layoutParams = FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER)
            label.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) }
            label.textSize = 10.5f
        }
    }
    if (railVisible) {
        val width = if (expanded) R.dimen.navigation_sidebar_width else R.dimen.navigation_rail_width
        navigationRail.layoutParams = navigationRail.layoutParams.apply {
            this.width = resources.getDimensionPixelSize(width)
        }
        navigationRail.addView(tabBar, FrameLayout.LayoutParams(-1, -1))
        navigationRail.visibility = View.VISIBLE
    } else {
        navigationRail.visibility = View.GONE
        shell.addView(tabBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
    redrawFilteredRows?.invoke()
}


internal fun MainActivity.sizeSheet(dialog: Dialog, height: (Int) -> Int) {
    sheetHeights[dialog] = height
    dialog.window?.sizeBottomSheet(this, height)
}


internal fun MainActivity.sheetMaxHeight(available: Int): Int =
    minOf((available * 0.70f).toInt(), dp(640), available - dp(24)).coerceAtLeast(1)


/** 分段控件（我的网盘 / 通讯录）该不该出现；updateNav 与多选态共用同一判据。 */
internal fun MainActivity.sectionsVisible(): Boolean =
    folders.isEmpty() && (
        (screen == Screen.DISK && diskProvider == SourceProvider.BAIDU) ||
            (screen == Screen.GROUPS && (addressBookOpen || isBaiduAddressSource(gid)))
        )


internal fun MainActivity.renderBatchBar() {
    if (!batchBarReady()) return
    val diskSel = selectionMode && selectionScreen == Screen.DISK
    val groupSel = selectionMode && selectionScreen == Screen.GROUPS
    // 网盘页与群组页共用 ActionGrid 面板；其余页面（首页/收藏）仍用老横排 batchBar。
    val gridSel = diskSel || groupSel
    val entries = if (selectionMode) visibleSelectionEntries() else emptyList()
    val allSelected = lastRenderedEntries.isNotEmpty() && entries.size == lastRenderedEntries.size
    if (screen == Screen.DISK || screen == Screen.GROUPS) {
        val browseVisibility = if (gridSel) View.GONE else View.VISIBLE
        shell.findViewById<View>(R.id.brandRow).visibility = browseVisibility
        shell.findViewById<View>(R.id.titleRow).visibility = browseVisibility
        shell.findViewById<View>(R.id.sourceRow).visibility = browseVisibility
        sectionRow.visibility = if (!gridSel && hasActiveSession()) View.VISIBLE else View.GONE
        // 多选时顶部只留 selection bar，分段控件一起收起。
        shell.findViewById<View>(R.id.driveSections).visibility =
            if (!gridSel && sectionsVisible()) View.VISIBLE else View.GONE
        status.visibility = browseVisibility
    }
    diskSelectionBar.render(gridSel, entries.size, lastRenderedEntries.size)
    val gridActions = when {
        diskSel -> diskSelectionActions(entries)
        groupSel -> groupSelectionActions(entries)
        else -> emptyList()
    }
    diskActionBar.visibility = if (gridActions.isEmpty()) View.GONE else View.VISIBLE
    renderActionGrid(diskActionBar, gridActions)
    batchCount.visibility = if (gridSel) View.GONE else View.VISIBLE
    batchFav.visibility = if (gridSel) View.GONE else View.VISIBLE
    batchDownload.visibility = if (!gridSel && entries.any(DownloadLogic::canDownload)) View.VISIBLE else View.GONE
    if (fabReady() && screen == Screen.DISK) {
        fabAdd.visibility = if (!selectionMode && hasActiveSession()) View.VISIBLE else View.GONE
    }
    batchBar.visibility = if (selectionMode && !gridSel) View.VISIBLE else View.GONE
    if (selectionMode) {
        val count = if (gridSel) entries.size else selectedKeys.size
        batchCount.text = "已选 $count 项"
        sectionTitle.text = "已选 $count 项"
        filterCount.visibility = View.GONE
        btnSortIcon.visibility = View.GONE
        btnFilterIcon.visibility = View.GONE
        val allStarred = entries.isNotEmpty() && entries.all(::isEntryFavorite)
        batchFav.text = if (allStarred) "取消收藏" else "收藏"
        batchAll.text = if (allSelected) "取消全选" else "全选"
    } else {
        filterCount.visibility = View.VISIBLE
        sectionTitle.text = when (screen) {
            Screen.HOME -> if (isHomeRoot()) "当前目录" else "文件"
            Screen.DISK, Screen.GROUPS -> "文件"
            else -> ""
        }
    }
}


/** 分段控件（我的网盘/通讯录、目录/文件）：同高、同圆角、选中填色，全应用只有这一套。 */
internal fun MainActivity.setSegmentActive(tab: TextView, active: Boolean) {
    tab.isSelected = active
    tab.setBackgroundResource(if (active) R.drawable.bg_chip_on else R.color.transparent)
    tab.setTextColor(color(if (active) R.color.accentInk else R.color.ink2))
    tab.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
}


internal fun MainActivity.setTabActive(tab: TextView, active: Boolean) {
    tab.isSelected = active
    tab.setBackgroundResource(if (active) R.drawable.bg_chip_on else R.drawable.bg_chip)
    tab.setTextColor(color(if (active) R.color.accentInk else R.color.ink2))
}
