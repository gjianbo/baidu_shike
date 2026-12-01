package com.hnwd.bdplayer

import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import androidx.core.net.toUri
import androidx.core.content.edit

/**
 * 来源管理：共享来源仓储、群组/联系人发现与切换。
 *
 * 从 MainActivity.kt 按域原样搬出的扩展函数：函数体与语义未改，
 * 仅把 private 提升为 internal，并用 this@? 保真原 this@MainActivity 引用。
 */

/** 夸克会话是否有效：登录成功后才会种下 __pus / __puus。 */
internal fun MainActivity.quarkLoggedIn(): Boolean = QuarkPersonalDrive.hasLoginCookie(
    CookieManager.getInstance().getCookie(QuarkPersonalDrive.HOME),
)


internal fun MainActivity.markQuarkEverLogged() {
    getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE).edit {
        putBoolean("quark_ever_logged", true)
    }
}


internal fun MainActivity.hasVerifiedAccount() = verifiedAccount.isNotEmpty() && verifiedAccount == AccountScope.current


internal fun MainActivity.playbackAccount(entry: PanEntry): String =
    if (entry.provider == SourceProvider.QUARK) AccountScope.current else verifiedAccount


/** 网盘页使用所选网盘，首页和来源页使用各自目录的网盘。 */
internal fun MainActivity.currentPageProvider(): SourceProvider =
    if (screen == Screen.DISK) DriveSourceRouter.diskProvider()
    else DriveSourceRouter.providerOf(DriveSourceRouter.activeSourceId())


/** 统一会话门禁。百度侧仍是 ready + 已校验账号；夸克侧只看登录 Cookie。 */
internal fun MainActivity.hasActiveSession(p: SourceProvider = currentPageProvider()): Boolean =
    when (p) {
        SourceProvider.BAIDU -> ready && hasVerifiedAccount()
        SourceProvider.QUARK -> QuarkPersonalDrive.openSession() != null
    }


internal fun MainActivity.groupTabLabel() = when (inferSourceKind(gid, providerOfSourceId(gid))) {
    SourceKind.DIRECTORY -> if (providerOfSourceId(gid) == SourceProvider.QUARK) "监控目录" else "关注目录"
    SourceKind.CONTACT -> "联系人"
    SourceKind.GROUP -> "群组"
}


// 百度沿用原群号，保持接口参数、缓存和历史记录一致；夸克使用独立的前缀。
internal fun MainActivity.sourceId(provider: SourceProvider, id: String): String =
    if (provider == SourceProvider.QUARK) qualifySourceId(provider, rawSourceId(id)) else rawSourceId(id)


internal fun MainActivity.storedShareSources(): List<ShareSource> {
    val prefs = getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE)
    val stored = JSONArray(prefs.getString(AccountScope.key("share_sources"), "[]") ?: "[]")
    return List(stored.length()) { index ->
        val item = stored.getJSONObject(index)
        val rawId = item.getString("id")
        val provider = if (rawId.startsWith(PREFIX_BAIDU) || rawId.startsWith(PREFIX_QUARK)) {
            providerOfSourceId(rawId)
        } else {
            SourceProvider.entries.firstOrNull { it.name == item.optString("provider") } ?: SourceProvider.BAIDU
        }
        val normalizedId = sourceId(provider, rawId)
        val kind = item.optString("kind").takeIf { it.isNotBlank() }
            ?.let { runCatching { SourceKind.valueOf(it) }.getOrNull() }
            ?: inferSourceKind(normalizedId, provider)
        val path = item.optString("path").ifEmpty {
            // 备份导出只带 id，恢复后靠 id 自包含的路径还原。
            if (kind == SourceKind.DIRECTORY && provider == SourceProvider.BAIDU) {
                directorySourcePath(normalizedId)
            } else ""
        }
        ShareSource(normalizedId, item.getString("name"), item.optString("session"), provider, kind, path)
    }
}


internal fun MainActivity.readActiveSource(): String {
    val prefs = getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE)
    val saved = prefs.getString(AccountScope.key("group_id"), "").orEmpty()
    val stored = storedShareSources()
    val sources = stored.filterNot {
        it.provider == SourceProvider.BAIDU && it.name == "原群文件库" && it.sessionUrl.isEmpty()
    }.distinctBy { it.id }
    val normalized = sourceId(providerOfSourceId(saved), saved)
    val active = sources.firstOrNull { it.id == normalized }?.id
        ?: sources.firstOrNull { it.provider == SourceProvider.QUARK && rawSourceId(it.id) == saved }?.id
        ?: sources.firstOrNull()?.id.orEmpty()
    if (sources.size != stored.size || active != saved) {
        saveShareSources(sources, active)
    }
    return active
}


internal fun MainActivity.shareSources(): List<ShareSource> = storedShareSources().distinctBy { it.id }


internal fun isBaiduAddressSource(id: String): Boolean =
    id.isNotEmpty() && providerOfSourceId(id) == SourceProvider.BAIDU && sourceKindOf(id) != SourceKind.DIRECTORY

internal fun MainActivity.openAddressBook() {
    addressBookOpen = true
    homeSourceLibraryOpen = false
    tabFolders.remove(Screen.GROUPS)
    tabScroll.remove(Screen.GROUPS)
    if (screen == Screen.GROUPS) {
        clearSelectionIfActive()
        folders.clear()
        contentScroll.scrollTo(0, 0)
    }
    showScreen(Screen.GROUPS)
}

internal fun MainActivity.openPersonalDrive() {
    val provider = if (addressBookOpen) SourceProvider.BAIDU else providerOfSourceId(gid)
    if (screen == Screen.GROUPS && diskProvider != provider) applyDiskProvider(provider)
    else showScreen(Screen.DISK)
}

internal fun MainActivity.backFromDriveSource() {
    when {
        homeSourceLibraryOpen -> showScreen(Screen.HOME)
        !addressBookOpen && isBaiduAddressSource(gid) -> openAddressBook()
        else -> openPersonalDrive()
    }
}

internal fun MainActivity.renderAddressBook() {
    updateNav()
    title.text = "通讯录"
    appSub.visibility = View.GONE
    filterBar.visibility = View.GONE
    status.text = ""
    if (!hasActiveSession(SourceProvider.BAIDU)) {
        content.addView(addressHint("登录百度网盘后，这里会列出可直接浏览的群组与联系人。"))
        content.addView(addressOutlineAction("登录百度网盘") { showLoginDialog() })
        return
    }
    val sources = shareSources().filter { isBaiduAddressSource(it.id) }
    val groups = sources.filter { sourceKindOf(it.id) == SourceKind.GROUP }
    val contacts = sources.filter { sourceKindOf(it.id) == SourceKind.CONTACT }
    if (sources.isEmpty()) {
        content.addView(addressHint("还没有添加群组或联系人。从百度通讯录里挑几个，以后就能直接在拾课浏览。"))
    } else {
        renderAddressSection("群组", "个", groups, R.drawable.bg_fmt_folder, R.drawable.ic_users, R.color.folderInk)
        renderAddressSection("联系人", "位", contacts, R.drawable.bg_accent_icon, R.drawable.ic_person, R.color.accentInk)
    }
    // 添加动作放到底部，和「打开目录」同一套描边按钮，不再跟列表条目抢样式。
    content.addView(addressOutlineAction("选择群组与联系人") { discoverAddressBook() }.apply {
        (layoutParams as? android.widget.LinearLayout.LayoutParams)?.topMargin = dp(22)
    })
}


private fun MainActivity.addressHint(text: String) = label(text, 12.5f).apply {
    setTextColor(color(R.color.ink3))
    setPadding(0, dp(16), 0, dp(2))
}


private fun MainActivity.addressOutlineAction(text: String, action: () -> Unit) = TextView(this).apply {
    this.text = text
    textSize = 13.5f
    gravity = android.view.Gravity.CENTER
    setTypeface(typeface, android.graphics.Typeface.BOLD)
    setTextColor(color(R.color.ink))
    setBackgroundResource(R.drawable.bg_outline_button)
    isClickable = true
    setOnClickListener { action() }
    layoutParams = android.widget.LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(12) }
}


/** 一个分组：小标题 + 条数 + 卡片内行式条目（图标 / 名称 / 状态 / 箭头）。 */
private fun MainActivity.renderAddressSection(
    heading: String,
    unit: String,
    members: List<ShareSource>,
    iconBackground: Int,
    iconRes: Int,
    iconTint: Int,
) {
    val head = row().apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, dp(20), 0, dp(8))
    }
    head.addView(TextView(this).apply {
        text = heading
        textSize = 13f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(color(R.color.ink))
        layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f)
    })
    head.addView(TextView(this).apply {
        text = "${members.size} $unit"
        textSize = 11.5f
        setTextColor(color(R.color.ink3))
    })
    content.addView(head)
    if (members.isEmpty()) {
        content.addView(addressHint("暂无$heading"))
        return
    }
    val card = column().apply { setBackgroundResource(R.drawable.bg_rec_card) }
    members.forEachIndexed { index, source ->
        val cell = layoutInflater.inflate(R.layout.item_address_source, card, false)
        cell.findViewById<ImageView>(R.id.addressIcon).apply {
            setImageResource(iconRes)
            setBackgroundResource(iconBackground)
            setColorFilter(color(iconTint))
        }
        cell.findViewById<TextView>(R.id.addressName).text = source.name
        // 只显示有信息量的状态，避免在「群组」小标题下再重复一遍「群组」。
        val marks = buildList {
            if (source.id == homeMonitorId) add("首页来源")
            if (source.id == gid) add("当前浏览")
        }
        cell.findViewById<TextView>(R.id.addressMeta).apply {
            text = marks.joinToString(" · ")
            visibility = if (marks.isEmpty()) View.GONE else View.VISIBLE
        }
        cell.findViewById<View>(R.id.addressDivider).visibility =
            if (index == members.lastIndex) View.GONE else View.VISIBLE
        cell.setOnClickListener {
            addressBookOpen = false
            selectSource(source)
        }
        card.addView(cell)
    }
    content.addView(card)
}

internal fun MainActivity.chooseSource() {
    val sources = shareSources()
    if (sources.isEmpty()) {
        manageSources()
        return
    }
    // 扁平列表 + 按网盘分组：百度在前（群组/联系人），夸克在后（监控目录）。
    val ordered = sources.sortedBy { it.provider.ordinal }
    showChoiceSheet(
        title = "切换文件库",
        subtitle = "选择要浏览的来源（按网盘分组）",
        choices = ordered.map {
            SheetChoice(it.name, meta = sourceMetaOf(it), checked = it.id == gid, tag = it)
        },
        onSelect = { choice ->
            (choice.tag as? ShareSource)?.let { selectSource(it) }
        },
        footerActions = listOf("添加 / 管理来源" to { manageSources() }),
    )
}


internal fun MainActivity.selectSource(source: ShareSource) {
    getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("source_last_${source.provider.name.lowercase()}"), source.id)
    }
    activateGroup(source.id)
}


internal fun MainActivity.manageSources() {
    showChoiceSheet(
        title = "添加 / 管理来源",
        subtitle = "选择来源所属网盘",
        choices = listOf(
            SheetChoice("百度网盘", meta = "群组 / 联系人 / 网盘目录", tag = SourceProvider.BAIDU),
            SheetChoice("夸克网盘", meta = "从根目录勾选监控目录", tag = SourceProvider.QUARK),
        ),
        onSelect = { choice ->
            when (choice.tag as? SourceProvider) {
                SourceProvider.QUARK -> manageQuarkSources()
                else -> manageBaiduSources()
            }
        },
    )
}


internal fun MainActivity.manageBaiduSources() {
    if (!ready || !hasVerifiedAccount()) {
        toast("请先确认百度网盘登录")
        return
    }
    showChoiceSheet(
        title = "管理百度来源",
        subtitle = "选择要添加或管理的来源类型",
        choices = listOf(
            SheetChoice("群组", meta = "从群组列表勾选", tag = BAIDU_SOURCE_GROUP),
            SheetChoice("联系人", meta = "从联系人列表勾选", tag = BAIDU_SOURCE_CONTACT),
            SheetChoice("网盘目录", meta = "从根目录勾选一级目录", tag = BAIDU_SOURCE_DIRECTORY),
        ),
        onSelect = { choice ->
            when (choice.tag) {
                BAIDU_SOURCE_DIRECTORY -> manageBaiduDirectorySources()
                BAIDU_SOURCE_CONTACT -> discoverSources(contacts = true)
                BAIDU_SOURCE_GROUP -> discoverSources(contacts = false)
            }
        },
    )
}

private const val BAIDU_SOURCE_GROUP = "baidu-group"
private const val BAIDU_SOURCE_CONTACT = "baidu-contact"
private const val BAIDU_SOURCE_DIRECTORY = "baidu-directory"

/**
 * 网盘目录来源：只列我的百度网盘根目录下的**一级子目录**，多选勾选，最多
 * [MAX_BAIDU_DIR_SOURCES] 个。与夸克监控目录同形态 —— 不递归、不下钻、不选根目录本身。
 */
private const val QUARK_DIRECTORY_LIMIT = 5

internal fun MainActivity.manageBaiduDirectorySources() = chooseDirectorySources(setOf(SourceProvider.BAIDU))

internal fun MainActivity.manageQuarkSources() = chooseDirectorySources(setOf(SourceProvider.QUARK))

internal fun MainActivity.chooseHomeDirectories() = chooseDirectorySources(SourceProvider.entries.toSet())

private fun MainActivity.chooseDirectorySources(providers: Set<SourceProvider>) {
    val quarkAccount = if (SourceProvider.QUARK in providers) {
        runCatching { collectorAccount(SourceProvider.QUARK) }.getOrNull()
    } else null
    val active = providers.filter { provider ->
        hasActiveSession(provider) && (provider != SourceProvider.QUARK || quarkAccount != null)
    }
    if (active.isEmpty()) {
        if (isHomeRoot()) showScreen(Screen.SETTINGS)
        else toast("请先登录网盘")
        return
    }
    val account = AccountScope.current
    val origin = screen
    val originFolders = folders.toList()
    val request = requestId
    fun sameAccount() = AccountScope.current == account &&
        (SourceProvider.BAIDU !in active || hasActiveSession(SourceProvider.BAIDU)) &&
        (SourceProvider.QUARK !in active || (quarkAccount != null && runCatching {
            collectorAccount(SourceProvider.QUARK)
        }.getOrNull() == quarkAccount))
    fun current() = !isDestroyed && !isFinishing && request == requestId && sameAccount()
    val choices = mutableListOf<SheetChoice>()
    val loaded = mutableSetOf<SourceProvider>()
    val messages = mutableListOf<String>()
    val originIsHome = isHomeRoot()
    toast("正在读取网盘目录…")

    fun show() {
        if (!current()) return
        val unavailable = providers - active.toSet()
        if (unavailable.isNotEmpty()) {
            messages += unavailable.joinToString("、") { TransferSession.providerName(it) + "网盘" } + "未登录"
        }
        if (choices.isEmpty()) {
            toast(messages.firstOrNull() ?: "网盘根目录没有子文件夹")
            return
        }
        showChoiceSheet(
            title = if (originIsHome) "选网盘目录" else "管理网盘目录",
            subtitle = (listOf("选择要添加到拾课的一级目录") + messages).joinToString("\n"),
            choices = choices,
            multi = true,
            confirmLabel = "保存",
            groupLimits = mapOf("百度网盘" to MAX_BAIDU_DIR_SOURCES, "夸克网盘" to QUARK_DIRECTORY_LIMIT),
            onConfirm = confirm@{ selected ->
                if (!sameAccount() || isFinishing || isDestroyed ||
                    screen != origin || folders != originFolders) return@confirm
                val picked = selected.mapNotNull { it.tag as? ShareSource }
                val retained = shareSources().filterNot {
                    it.provider in loaded && sourceKindOf(it.id) == SourceKind.DIRECTORY
                }
                savePickedSources(retained + picked, picked, originIsHome)
                toast("已保存 ${picked.size} 个网盘目录")
            },
        )
    }

    fun loadQuark() {
        if (!current()) return
        if (SourceProvider.QUARK !in active) {
            show()
            return
        }
        val session = QuarkPersonalDrive.openSession()
        AppIo.execute {
            val result = runCatching {
                checkNotNull(session)
                val files = linkedMapOf<String, QuarkFile>()
                var number = 1
                do {
                    val page = session.execute(session.list(QuarkPersonalDrive.ROOT, number++, 100))
                    val previousSize = files.size
                    page.items.forEach { files[it.id] = it }
                    check(!page.hasMore || files.size > previousSize)
                } while (page.hasMore)
                files.values.filter { it.directory }
            }
            runOnUiThread {
                if (!current()) return@runOnUiThread
                result.onSuccess { files ->
                    val configured = shareSources().filter { it.provider == SourceProvider.QUARK }.associateBy { it.id }
                    val discovered = files.map {
                        ShareSource(qualifySourceId(SourceProvider.QUARK, it.id), it.name,
                            provider = SourceProvider.QUARK, kind = SourceKind.DIRECTORY)
                    }
                    choices += (discovered + configured.values).distinctBy { it.id }.map {
                        SheetChoice(it.name, checked = it.id in configured, tag = it, group = "夸克网盘")
                    }
                    loaded += SourceProvider.QUARK
                }.onFailure { messages += "夸克网盘目录读取失败" }
                show()
            }
        }
    }

    if (SourceProvider.BAIDU !in active) {
        loadQuark()
        return
    }
    val listing = BaiduDirectoryListing()
    fun failed() {
        if (!current()) return
        messages += "百度网盘目录读取失败"
        loadQuark()
    }
    fun complete(incomplete: Boolean) {
        val configured = shareSources().filter { it.provider == SourceProvider.BAIDU && isDirectorySource(it.id) }
        choices += baiduDirectoryChoices(listing.directories, configured, incomplete).map { choice ->
            val path = choice.tag as String
            choice.copy(tag = ShareSource(directorySourceId(path), choice.title, kind = SourceKind.DIRECTORY, path = path),
                group = "百度网盘")
        }
        loaded += SourceProvider.BAIDU
        if (incomplete) messages += "百度网盘只返回了部分目录"
        loadQuark()
    }
    fun loadPage(drive: BaiduPersonalDrive, number: Int) {
        val request = drive.list("/", number, 100)
        load(request.url, lane = RequestLane.DIRECTORY_PICKER, onFailure = ::failed, requestCurrent = ::current) { json ->
            when (runCatching { listing.addPage(request.decode(json)) }.getOrNull()) {
                null -> failed()
                BaiduDirectoryListing.NextPage.CONTINUE -> loadPage(drive, number + 1)
                BaiduDirectoryListing.NextPage.COMPLETE -> complete(false)
                BaiduDirectoryListing.NextPage.INCOMPLETE -> complete(true)
            }
        }
    }
    ensureBdstoken(
        onReady = { token -> loadPage(BaiduPersonalDrive(token), 1) },
        onFailure = ::failed, lane = RequestLane.DIRECTORY_PICKER, requestCurrent = ::current,
    )
}

private fun MainActivity.savePickedSources(sources: List<ShareSource>, picked: List<ShareSource>, setHome: Boolean) {
    val next = gid.takeIf { current -> sources.any { it.id == current } }
        ?: picked.firstOrNull()?.id ?: sources.firstOrNull()?.id.orEmpty()
    saveShareSources(sources, next)
    if (setHome && homeMonitorId.isEmpty()) selectFirstHomeSource(picked)
    activateGroup(next)
}

internal fun MainActivity.discoverSources(contacts: Boolean) {
    discoverBaiduSources(listOf(contacts)) { account, result ->
        showSourcePicker(account, contacts, result.single())
    }
}

private fun MainActivity.discoverAddressBook() {
    discoverBaiduSources(listOf(false, true)) { account, result ->
        val existing = shareSources()
        val candidates = result.flatMapIndexed { index, sources -> sourcePickerCandidates(sources, existing, index == 1) }
        if (candidates.isEmpty()) {
            toast("百度通讯录暂无群组或联系人")
        } else showAddressSourcePicker(account, candidates, "选择群组与联系人", addressBook = true)
    }
}

private fun MainActivity.discoverBaiduSources(
    kinds: List<Boolean>,
    onComplete: (String, List<List<ShareSource>>) -> Unit,
) {
    if (!hasActiveSession(SourceProvider.BAIDU)) return
    val account = verifiedAccount
    val probe = accountProbeId
    val origin = screen
    val home = isHomeRoot()
    val addressBook = addressBookOpen
    val activeRequest = requestId
    val result = mutableListOf<List<ShareSource>>()
    fun current() = hasVerifiedAccount() && verifiedAccount == account && probe == accountProbeId &&
        screen == origin && isHomeRoot() == home && addressBookOpen == addressBook && requestId == activeRequest
    fun failed() {
        if (!current()) return
        AlertDialog.Builder(this)
            .setTitle("无法读取百度通讯录")
            .setMessage("检查网络或网盘登录状态后再试。")
            .setPositiveButton("重试") { _, _ -> discoverBaiduSources(kinds, onComplete) }
            .setNeutralButton("打开网页通讯录") { _, _ -> openContacts() }
            .setNegativeButton("取消", null)
            .show()
    }
    fun fetch(url: String, hint: String, accept: (JSONObject) -> Unit) {
        status.text = hint
        load(url, lane = RequestLane.DIRECTORY_PICKER, onFailure = ::failed,
            requestCurrent = ::current, onResult = accept)
    }
    fun readKind(token: String, index: Int) {
        val contacts = kinds[index]
        val label = if (contacts) "联系人" else "群组"
        val candidates = linkedMapOf<String, ShareSource>()
        val seenPages = mutableSetOf<List<String>>()
        val idField = if (contacts) "uk" else "gid"
        val pageSize = 20
        fun readPage(start: Int) {
            val url = if (contacts) PanApi.contacts(token, start, pageSize) else PanApi.groups(token, start, pageSize)
            fetch(url, "正在读取网盘${label}…") { json ->
                val records = json.getJSONArray("records")
                val items = List(records.length(), records::getJSONObject)
                val freshPage = seenPages.add(items.map { it.optString(idField) })
                for (item in items) {
                    val id = item.optString(idField)
                    if (!id.matches(Regex("[0-9]{1,24}")) || (contacts && item.optInt("black_flag") != 0)) continue
                    val sourceId = if (contacts) CONTACT_SOURCE_PREFIX + id else id
                    val name = if (contacts) sequenceOf("remark", "display_name", "nick_name", "uname")
                        .filterNot(item::isNull).map { item.optString(it, "") }.firstOrNull { it.isNotBlank() }
                    else item.optString("name")
                    candidates[sourceId] = ShareSource(sourceId, name?.takeIf { it.isNotBlank() } ?: "$label $id",
                        kind = if (contacts) SourceKind.CONTACT else SourceKind.GROUP)
                }
                val next = start + records.length()
                val more = if (json.isNull("has_more")) json.optInt("count", next) > next || records.length() == pageSize
                else PanApi.hasMore(json)
                if (more && items.isNotEmpty() && freshPage) readPage(next)
                else if (more) failed()
                else {
                    result += candidates.values.toList()
                    if (index == kinds.lastIndex) onComplete(account, result) else readKind(token, index + 1)
                }
            }
        }
        readPage(0)
    }
    fetch(PanApi.groupListSession(), "正在读取百度通讯录…") { json ->
        val session = json.getJSONObject("result")
        if (session.optString("uk") != account) verifyAndRefresh()
        else {
            val token = session.optString("bdstoken")
            check(!session.isNull("bdstoken") && token.isNotBlank()) { "无法获取通讯录会话，请重新登录" }
            readKind(token, 0)
        }
    }
}

internal fun MainActivity.showSourcePicker(account: String, contacts: Boolean, discovered: List<ShareSource>) {
    status.text = ""
    val label = if (contacts) "联系人" else "群组"
    val existing = shareSources().associateBy { it.id }
    val candidates = sourcePickerCandidates(discovered, existing.values.toList(), contacts)
    if (candidates.isEmpty()) {
        AlertDialog.Builder(this)
            .setTitle("网盘${label}")
            .setMessage("这个账号的${label}列表为空。也可以直接关注我的网盘目录。")
            .setNegativeButton("选择网盘目录") { _, _ -> manageBaiduDirectorySources() }
            .setNeutralButton("打开网页通讯录") { _, _ -> openContacts() }
            .setPositiveButton("关闭", null)
            .show()
        return
    }
    val title = if (isHomeRoot() && !contacts) "选百度群组" else "选择${label}"
    showAddressSourcePicker(account, candidates, title, addressBook = !isHomeRoot())
}

private fun MainActivity.showAddressSourcePicker(
    account: String,
    candidates: List<ShareSource>,
    title: String,
    addressBook: Boolean,
) {
    val existing = shareSources().associateBy { it.id }
    val candidateIds = candidates.map { it.id }.toSet()
    val origin = screen
    val home = isHomeRoot()
    val address = addressBookOpen
    status.text = ""
    showChoiceSheet(
        title = title,
        subtitle = if (addressBook) "勾选后在拾课显示，取消勾选并保存后从拾课隐藏"
            else "保存后，选中的群组也会在拾课通讯录显示",
        choices = candidates.map { source ->
            SheetChoice(source.name, checked = source.id in existing, tag = source,
                group = if (sourceKindOf(source.id) == SourceKind.CONTACT) "联系人" else "群组")
        },
        multi = true,
        confirmLabel = "保存",
        showVisibility = addressBook,
        onConfirm = confirm@{ selected ->
            if (!hasVerifiedAccount() || verifiedAccount != account || screen != origin ||
                isHomeRoot() != home || addressBookOpen != address) return@confirm
            val current = shareSources()
            val old = current.associateBy { it.id }
            val picked = selected.mapNotNull { it.tag as? ShareSource }
                .map { it.copy(sessionUrl = old[it.id]?.sessionUrl.orEmpty()) }
            savePickedSources(current.filterNot { it.id in candidateIds } + picked, picked, home)
            toast("已保存来源")
        },
    )
}


internal fun MainActivity.saveShareSources(sources: List<ShareSource>, activeGroup: String) {
    val entries = JSONArray()
    sources.forEach {
        entries.put(
            JSONObject()
                .put("id", it.id)
                .put("name", it.name)
                .put("session", it.sessionUrl)
                .put("provider", it.provider.name)
                .put("kind", it.kind.name)
                .put("path", it.path),
        )
    }
    getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("share_sources"), entries.toString())
        putString(AccountScope.key("group_id"), activeGroup)
    }
}


internal fun MainActivity.openContacts() {
    pickingSource = true
    observedGroup = null
    showWeb(PanApi.CONTACTS)
    toast("群文件库可在这里关联，联系人文件库可在 App 设置中勾选")
}


internal fun MainActivity.associateCurrentSession() {
    val account = verifiedAccount
    if (!ready || account.isEmpty() || account != AccountScope.current) {
        toast("请先登录百度网盘")
        return
    }
    val address = web.url.orEmpty().toUri()
    val route = address.fragment.orEmpty()
    val isSession = address.scheme == "https" && address.host == PanApi.HOST &&
        address.path == "/disk/main" && route.startsWith("/im/session?")
    val group = observedGroup?.takeIf { isSession && it.first == route }?.second.orEmpty()
    if (group.isEmpty()) {
        toast("还未识别到群文件库。请进入会话的文件列表，或返回 App 从网盘勾选群组。")
        return
    }
    val sources = shareSources()
    val existing = sources.firstOrNull { it.id == group }
    val defaultName = existing?.name ?: "群文件库 ${sources.size + 1}"
    val name = EditText(this).apply {
        setSingleLine()
        setText(defaultName)
        hint = "显示名称"
    }
    AlertDialog.Builder(this)
        .setTitle("关联群文件库")
        .setView(name)
        .setNegativeButton("取消", null)
        .setPositiveButton("保存") { _, _ ->
            if (account != verifiedAccount || account != AccountScope.current) return@setPositiveButton
            val source = ShareSource(group, name.text.toString().trim().ifEmpty { defaultName },
                kind = SourceKind.GROUP)
            saveShareSources(shareSources().filterNot { it.id == group } + source, group)
            activateGroup(group, returnFromWeb = true)
        }.show()
}


internal fun MainActivity.activateGroup(group: String, returnFromWeb: Boolean = false) {
    clearSelectionIfActive()
    val changed = group != gid
    setActiveGroup(group)
    if (returnFromWeb) {
        tabFolders.remove(Screen.GROUPS)
        tabScroll.remove(Screen.GROUPS)
        folderPositionsByScreen.remove(Screen.GROUPS)
        screen = Screen.GROUPS
        addressBookOpen = false
        recent = false
        folders.clear()
        courseEntries.clear()
        courseParentKey = ""
        showApp()
    } else {
        if (changed && screen == Screen.GROUPS) {
            folders.clear()
            courseEntries.clear()
            courseParentKey = ""
            mediaFilter = MediaFilter.ALL
            transferredOnly = false
        }
        refresh(force = changed)
        contentScroll.scrollTo(0, 0)
    }
}


internal fun MainActivity.setActiveGroup(group: String) {
    if (group != gid) {
        tabFolders.remove(Screen.GROUPS)
        tabScroll.remove(Screen.GROUPS)
        folderPositionsByScreen.remove(Screen.GROUPS)
    }
    gid = group
    homeCheckToken++
    homeCheckInFlight = false
    lastHomeCheckAt = 0L
    getSharedPreferences("account_scope", android.content.Context.MODE_PRIVATE).edit {
        putString(AccountScope.key("group_id"), gid)
    }
}
