package com.hnwd.bdplayer

import android.app.Dialog
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

internal fun MainActivity.showSharedFileUpload(
    sources: List<Uri>,
    restoredTarget: CollectorTarget?,
    canRead: (Uri) -> Boolean,
    onTargetChanged: (CollectorTarget) -> Unit,
    onDismiss: (Dialog) -> Unit,
    onUpload: (List<Uri>, MainActivity.UploadTarget) -> Unit,
): Dialog? {
    val settings = SettingsHostAdapter()
    val available = collectorUploadTargets(settings)
    if (available.isEmpty()) {
        toast("请先登录百度或夸克网盘，再分享文件")
        return null
    }
    val defaultProvider = CollectorTargetStore.defaultProvider(settings)
    var target = restoredTarget?.takeIf { available[it.provider]?.accountId == it.accountId }
        ?: available[defaultProvider] ?: available.values.first()
    fun providerTitle(provider: SourceProvider) = if (provider == SourceProvider.BAIDU) "百度网盘" else "夸克网盘"

    val dialog = Dialog(this).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val panel = column().apply { setPadding(dp(24), dp(20), dp(24), dp(20)) }
    fun icon(resId: Int) = ImageView(this).apply {
        setImageResource(resId)
        setColorFilter(color(R.color.accentInk))
        setBackgroundResource(R.drawable.bg_accent_icon)
        setPadding(dp(9), dp(9), dp(9), dp(9))
        importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun caption(text: String) = label(text, 13f).apply {
        setTextColor(color(R.color.ink2))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(14), 0, dp(5))
    }
    val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
    header.addView(icon(R.drawable.ic_upload), LinearLayout.LayoutParams(dp(42), dp(42)))
    val title = column()
    title.addView(label("上传文件", 20f).apply { setTypeface(typeface, Typeface.BOLD) })
    val providerLabel = label("", 12f)
    title.addView(providerLabel)
    header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    header.addView(audioIconButton(R.drawable.ic_close, "关闭", R.color.ink2) { dialog.dismiss() })
    panel.addView(header)

    val body = column()
    panel.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
    body.addView(caption("待上传文件"))
    val summary = label("已选择 ${sources.size} 个文件", 14f).apply {
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    body.addView(row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        setBackgroundResource(R.drawable.bg_soft_row)
        addView(icon(R.drawable.ic_file), LinearLayout.LayoutParams(dp(36), dp(36)))
        addView(summary, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
    })
    AppIo.execute {
        val firstName = runCatching {
            contentResolver.query(sources.first(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (firstName != null) runOnUiThread {
            if (dialog.isShowing) summary.text =
                if (sources.size == 1) firstName else "$firstName 等 ${sources.size} 个文件"
        }
    }
    body.addView(caption("保存位置"))
    val folder = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        setBackgroundResource(R.drawable.bg_soft_row)
        isFocusable = true
        addView(icon(R.drawable.ic_folder), LinearLayout.LayoutParams(dp(36), dp(36)))
    }
    val folderPath = label("", 14f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
    val location = column().apply { addView(folderPath); addView(label("点按更改目录", 12f)) }
    folder.addView(location, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
    folder.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_right)
        setColorFilter(color(R.color.ink3))
        importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(18), dp(18)))
    fun renderFolder() {
        onTargetChanged(target)
        providerLabel.text = "保存到 ${providerTitle(target.provider)}"
        folderPath.text = target.uploadDir
        folder.contentDescription = "保存位置 ${target.uploadDir}，点按更改"
    }
    var trail: List<Pair<String, String>>? = null
    var folderPicker: Dialog? = null
    dialog.setOnDismissListener {
        folderPicker?.dismiss()
        onDismiss(dialog)
    }
    folder.setOnClickListener {
        folderPicker = openCollectorFolderPicker(target, currentAccount = { collectorAccount(it) },
            availableTargets = available, folderTrail = trail,
            onTrail = { if (dialog.isShowing) trail = it },
        ) { picked, path, fid ->
            if (!dialog.isShowing) return@openCollectorFolderPicker
            target = picked.copy(
                rootDir = path,
                rootFolderId = if (picked.provider == SourceProvider.QUARK) fid else "",
                subDir = "",
                subFolderId = "",
            )
            renderFolder()
        }
    }
    renderFolder()
    body.addView(folder)
    val actions = row()
    actions.addView(headAction("取消") { dialog.dismiss() }, LinearLayout.LayoutParams(0, dp(48), 1f))
    actions.addView(headAction("开始上传") {
        if (!sources.all(canRead)) {
            toast("文件读取权限已失效，请重新分享")
            return@headAction
        }
        if (runCatching { collectorAccount(target.provider) }.getOrNull() != target.accountId) {
            toast("网盘账号已变更，请重新分享")
            return@headAction
        }
        onUpload(sources, MainActivity.UploadTarget(target.provider, target.accountId, target.uploadDir, target.uploadFolderId))
    }.apply {
        setBackgroundResource(R.drawable.bg_search_action)
        setTextColor(color(R.color.onAccent))
    }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(10) })
    panel.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
    showCollectorSheetDialog(dialog, panel, widthDp = 504, phoneHeightFraction = .82f, phoneMaxHeightDp = 435)
    return dialog
}

internal fun CollectorTarget.saveSharedUploadTarget() = Bundle().apply {
    putString("provider", provider.name)
    putString("account", accountId)
    putString("root", rootDir)
    putString("root_fid", rootFolderId)
    putString("sub", subDir)
    putString("sub_fid", subFolderId)
}

internal fun restoreSharedUploadTarget(state: Bundle?): CollectorTarget? {
    state ?: return null
    val provider = SourceProvider.entries.firstOrNull { it.name == state.getString("provider") } ?: return null
    val account = state.getString("account").orEmpty().ifBlank { return null }
    return CollectorTarget(
        provider, account, state.getString("root", "/"), state.getString("root_fid", ""),
        state.getString("sub", ""), state.getString("sub_fid", ""),
    )
}
