package com.hnwd.bdplayer

/**
 * 收藏页「目录」页签的纯函数。
 *
 * 口径（2026-12-01 定版）：**来源即收藏**。`share_sources` 里除联系人以外的条目
 * 就是「收藏的目录」，首页下拉读的是同一份列表，两处不各存一套。
 */

internal enum class FavoriteTab { DIRECTORY, FILE }

internal fun PanEntry.favoriteDirectorySourceId(): String? {
    if (!directory) return null
    if (provider == SourceProvider.QUARK) {
        return fileId.takeIf { it.isNotBlank() && it != QuarkPersonalDrive.ROOT }
            ?.let { qualifySourceId(provider, it) }
    }
    if (!isDisk && !isDirectorySource(gid)) return null
    val directoryPath = path.trimEnd('/')
    return directoryPath.takeIf { it.startsWith('/') }?.let(::directorySourceId)
}

/** 收藏的目录：排除联系人，按 id 去重，保持来源原有顺序。 */
internal fun favoriteDirectories(sources: List<ShareSource>): List<ShareSource> =
    sources.distinctBy { it.id }
        .filter { inferSourceKind(it.id, it.provider) != SourceKind.CONTACT }

internal data class FavoriteDirectorySection(
    val heading: String,
    val unit: String,
    val members: List<ShareSource>,
)

/** 固定顺序：群组在前、网盘目录在后；空分组整段不出现。 */
internal fun favoriteDirectorySections(sources: List<ShareSource>): List<FavoriteDirectorySection> {
    val dirs = favoriteDirectories(sources)
    return listOf(
        FavoriteDirectorySection(
            "群组", "个",
            dirs.filter { inferSourceKind(it.id, it.provider) == SourceKind.GROUP },
        ),
        FavoriteDirectorySection(
            "网盘目录", "个",
            dirs.filter { inferSourceKind(it.id, it.provider) == SourceKind.DIRECTORY },
        ),
    ).filter { it.members.isNotEmpty() }
}

/** 移除一条目录后首页该挂哪个：没动当前首页就不动，动了才回退到剩下第一个。 */
internal fun nextHomeAfterRemove(
    remaining: List<ShareSource>,
    currentHome: String,
    removedId: String,
): String {
    if (currentHome.isEmpty() || currentHome != removedId) return currentHome
    return favoriteDirectories(remaining).firstOrNull()?.id.orEmpty()
}

/** 移除一条目录后要保持的浏览来源：删的不是当前来源就不动，删了才换第一个。 */
internal fun nextActiveAfterRemove(
    remaining: List<ShareSource>,
    active: String,
    removedId: String,
): String = if (active != removedId) active else remaining.firstOrNull()?.id.orEmpty()
