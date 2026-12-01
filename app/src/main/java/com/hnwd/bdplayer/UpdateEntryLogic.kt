package com.hnwd.bdplayer

/**
 * 首页 / 群组文件库顶部「最近更新」提示条的状态。
 *
 * 两种页面共用一个提示条，但判据不同：
 * - 有新条目（[pendingCount] > 0）时是「提示」：主文案写条数，副文案提示待查看；
 * - 群组只要存在最近更新内容（[knownCount] > 0）就保留入口，主文案退化为「最近更新」，
 *   副文案带总条数；网盘目录来源没有这一层，仍只在有新条目时出现。
 *
 * 纯函数，方便覆盖边界：0 / 1 / 多条、群组无内容、目录来源。
 */
internal data class UpdateBannerState(val visible: Boolean, val title: String, val meta: String)

internal fun updateBannerState(
    pendingCount: Int,
    knownCount: Int,
    group: Boolean,
    kindLabel: String,
): UpdateBannerState = when {
    pendingCount > 0 -> UpdateBannerState(true, "有 $pendingCount 项更新", metaOf(kindLabel, "待查看"))
    group && knownCount > 0 -> UpdateBannerState(true, "最近更新", metaOf(kindLabel, "$knownCount 条"))
    else -> UpdateBannerState(false, "", "")
}

private fun metaOf(kindLabel: String, tail: String): String =
    if (kindLabel.isEmpty()) tail else "$kindLabel · $tail"
