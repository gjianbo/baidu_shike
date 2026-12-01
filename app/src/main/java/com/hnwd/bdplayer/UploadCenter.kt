package com.hnwd.bdplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** 串行准备和上传文件。队列变更在主线程，文件复制和网络请求在后台。 */
internal object UploadCenter {
    data class State(
        val name: String = "",
        val percent: Int = 0,
        val label: String = "准备中…",
        val running: Boolean = false,
        val finished: Boolean = false,
        val success: Boolean = false,
        val message: String = "",
        val queued: Int = 0,
        val completed: Int = 0,
        val failed: Int = 0,
        val total: Int = 0,
    )

    private class Task(
        val id: Long, val source: Uri, val dir: String, val folderId: String,
        val provider: SourceProvider, val accountId: String, val attempt: Long = System.nanoTime(),
        val ownedSource: CollectorUploadSource? = null,
    ) {
        @Volatile var cancelled = false
        var worker: UploadWorker? = null
        var commit: UploadCommit? = null
        var percent = -1
        var label = ""
    }

    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Task>()
    // 停止服务后旧的准备线程仍可能在退场；源文件必须保留占用到清理完成。
    private val ownedSources = ConcurrentHashMap.newKeySet<File>()
    private val seq = AtomicLong()
    private var currentTask: Task? = null
    private var serviceReady = false

    var state = State()
        private set

    @Volatile private var liveIds = emptySet<Long>()

    fun activeIds(): Set<Long> = liveIds

    fun addListener(listener: (State) -> Unit) {
        listeners.add(listener)
        if (state.running) listener(state)
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it(next) } }
    }

    /** 调用方只能移交一次自己拥有的分享下载暂存文件；抛出异常时不发生移交。 */
    fun enqueue(
        context: Context, sources: List<Uri>, dir: String,
        folderId: String, provider: SourceProvider, accountId: String,
        ownedSourceFile: File? = null,
    ): List<Long> {
        if (sources.isEmpty() && ownedSourceFile == null) return emptyList()
        require(accountId.isNotBlank())
        val app = context.applicationContext
        val owned = ownedSourceFile?.let {
            require(sources.size == 1) { "暂存源文件只能对应一个上传任务" }
            val source = CollectorUploadSource.validate(app.cacheDir, AccountScope.key("v", accountId), it)
            val expectedUri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", source.file)
            require(sources.single() == expectedUri) { "上传 URI 与暂存源文件不一致" }
            source
        }
        return enqueueSources(app, sources.map { it to owned }, dir, folderId, provider, accountId)
    }

    /** 已确认的分享由队列接手，页面重建不会丢掉正在暂存的批次。 */
    fun prepareSharedUpload(
        context: Context, sources: List<Uri>, dir: String,
        folderId: String, provider: SourceProvider, accountId: String,
        onResult: (Result<Boolean>) -> Unit,
    ) {
        val app = context.applicationContext
        AppIo.execute {
            val staged = runCatching { stageSharedSources(app, sources, accountId) }
            main.post {
                onResult(staged.mapCatching { localFiles ->
                    val ids = try {
                        enqueueShared(app, localFiles, dir, folderId, provider, accountId)
                    } catch (error: Exception) {
                        AppIo.execute { localFiles.forEach(CollectorUploadSource::delete) }
                        throw error
                    }
                    startQueued(app, ids)
                })
            }
        }
    }

    fun startQueued(context: Context, ids: List<Long>): Boolean {
        if (ids.isEmpty()) return false
        if (serviceReady) return true
        return runCatching { UploadForegroundService.start(context) }.onFailure {
            ids.forEach { id -> failQueued(context, id, "无法启动后台上传，请返回应用后重试") }
        }.isSuccess
    }

    /** 系统分享通常只给临时授权，先复制完整批次再接受上传任务。 */
    private fun stageSharedSources(context: Context, sources: List<Uri>, accountId: String): List<CollectorUploadSource> {
        val cache = context.cacheDir
        val accountDirectory = AccountScope.key("v", accountId)
        val parent = File(cache, "collector/$accountDirectory")
        check(parent.mkdirs() || parent.isDirectory) { "无法创建上传暂存目录" }
        val staged = mutableListOf<CollectorUploadSource>()
        try {
            sources.forEach { uri ->
                val name = displayName(context, uri).replace('/', '_').replace(0.toChar(), '_')
                val fileName = name.takeIf {
                    it != "." && it != ".." && it.toByteArray(Charsets.UTF_8).size <= 255
                } ?: UploadLogic.cacheFileName(name)
                val job = Files.createTempDirectory(parent.toPath(), "job-").toFile()
                val file = File(job, fileName)
                try {
                    copySource(context, uri, file) {}
                    staged += CollectorUploadSource.validate(cache, accountDirectory, file)
                } catch (error: Exception) {
                    file.delete()
                    job.delete()
                    throw error
                }
            }
        } catch (error: Exception) {
            staged.forEach(CollectorUploadSource::delete)
            throw error
        }
        return staged
    }

    private fun enqueueShared(
        context: Context, sources: List<CollectorUploadSource>, dir: String,
        folderId: String, provider: SourceProvider, accountId: String,
    ): List<Long> {
        val app = context.applicationContext
        val owned = sources.map { source ->
            val validated = CollectorUploadSource.validate(app.cacheDir, AccountScope.key("v", accountId), source.file)
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", validated.file) to validated
        }
        return enqueueSources(app, owned, dir, folderId, provider, accountId)
    }

    private fun enqueueSources(
        app: Context, sources: List<Pair<Uri, CollectorUploadSource?>>, dir: String,
        folderId: String, provider: SourceProvider, accountId: String,
    ): List<Long> {
        require(accountId.isNotBlank())
        val tasks = sources.map { (uri, owned) ->
            val id = seq.updateAndGet { previous -> maxOf(previous + 1, System.currentTimeMillis() * 1000) }
            Task(id, uri, dir, folderId, provider, accountId, ownedSource = owned)
        }
        val now = System.currentTimeMillis()
        val ids = tasks.map { it.id }.toSet()
        val acquired = mutableListOf<File>()
        try {
            tasks.mapNotNull { it.ownedSource?.file }.forEach { file ->
                require(file.isFile) { "暂存源文件已不存在" }
                require(ownedSources.add(file)) { "暂存源文件已加入上传队列" }
                acquired += file
            }
            liveIds = liveIds + ids
            UploadStore.begin(app, tasks.map { task ->
                UploadRecord(
                    id = task.id,
                    name = task.ownedSource?.file?.name ?: sourceName(task.source),
                    dir = dir,
                    sizeBytes = -1,
                    createdAt = now,
                    source = UploadRecordLogic.sourceLabel(provider),
                    sourceUri = if (task.ownedSource == null) retainSource(app, task.source) else "",
                    collectorSource = task.ownedSource?.file?.relativeTo(app.cacheDir.canonicalFile)?.path.orEmpty(),
                    folderId = folderId,
                    provider = provider,
                    accountId = accountId,
                )
            })
        } catch (error: Exception) {
            liveIds = liveIds - ids
            acquired.forEach { ownedSources.remove(it) }
            throw error
        }
        queue.addAll(tasks)
        queued(app, tasks.size)
        return tasks.map { it.id }
    }

    fun failQueued(context: Context, id: Long, message: String) {
        val waiting = queue.firstOrNull { it.id == id } ?: return
        queue.remove(waiting)
        releaseOwnedSource(waiting)
        UploadStore.finish(context, id, false, message)
        liveIds = liveIds - id
        if (queue.isEmpty() && currentTask == null) {
            publish(state.copy(running = false, finished = true, success = false, queued = 0,
                failed = state.failed + 1, message = message, label = message))
        } else {
            publish(state.copy(queued = queue.size, failed = state.failed + 1))
        }
    }

    private fun retainSource(app: Context, uri: Uri): String = runCatching {
        app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        uri.toString()
    }.getOrDefault("")

    fun retry(context: Context, id: Long): Boolean {
        val app = context.applicationContext
        val accepted = UploadStore.retry(app, id) enqueueRetry@{ record, owned ->
            val uri = if (owned != null) {
                runCatching { FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", owned.file) }
                    .getOrNull() ?: return@enqueueRetry false
            } else record.sourceUri.toUri()
            if (owned != null && !ownedSources.add(owned.file)) return@enqueueRetry false
            val task = Task(record.id, uri, record.dir, record.folderId, record.provider, record.accountId, ownedSource = owned)
            liveIds = liveIds + task.id
            queue.addLast(task)
            true
        }
        if (!accepted) return false
        queued(app, 1)
        return true
    }

    private fun queued(app: Context, count: Int) {
        val batch = if (state.running) state else State(running = true)
        publish(batch.copy(total = batch.total + count, queued = queue.size))
        // 已在运行的服务可立即补位。新服务从 onStartCommand 启动队列。
        if (serviceReady) main.post { pump(app) }
    }

    fun onServiceReady(context: Context) {
        serviceReady = true
        pump(context.applicationContext)
    }

    private fun pump(app: Context) {
        if (!serviceReady || currentTask != null || !state.running) return
        val task = queue.removeFirstOrNull()
        if (task == null) {
            val done = state.completed
            val failed = state.failed
            val message = when {
                done == 0 && failed == 0 -> "没有需要上传的文件"
                failed == 0 -> "已完成 $done 个文件的上传"
                else -> "上传结束：$done 个成功 · $failed 个失败"
            }
            serviceReady = false
            publish(state.copy(
                running = false, finished = true, success = failed == 0 && done > 0,
                queued = 0, message = message, label = message,
            ))
            return
        }

        currentTask = task
        try {
            val name = sourceName(task.source)
            UploadStore.markRunning(app, task.id)
            publish(state.copy(name = name, percent = 0, label = "正在准备文件…", queued = queue.size))
            AppIo.execute {
                val staged = runCatching {
                    clearStaleStaging(app)
                    task.ownedSource?.let {
                        check(it.file.isFile) { "分享下载的源文件已不存在" }
                        StagedFile(it.file, it.file.name)
                    } ?: copyToCache(app, task)
                }
                val file = staged.getOrNull()
                val posted = main.post {
                    if (currentTask !== task || task.cancelled) {
                        if (task.ownedSource == null) file?.file?.delete()
                        if (currentTask === task) finish(app, task, false, "已取消上传")
                        else releaseOwnedSource(task)
                    } else if (file == null) {
                        val message = staged.exceptionOrNull()?.message ?: "无法读取所选文件"
                        finish(app, task, false, "上传失败：$message")
                    } else {
                        startTask(app, task, file)
                    }
                }
                if (!posted) {
                    if (task.ownedSource == null) file?.file?.delete()
                    releaseOwnedSource(task)
                }
            }
        } catch (error: Exception) {
            finish(app, task, false, "上传失败：${error.message ?: "无法准备文件"}")
        }
    }

    private fun startTask(app: Context, task: Task, staged: StagedFile) {
        val file = staged.file
        val name = staged.name
        UploadStore.setFileInfo(app, task.id, name, file.length())
        publish(state.copy(name = name))
        val onProgress: (Int, String) -> Unit = { percent, label ->
            if (currentTask === task && !task.cancelled && (percent != task.percent || label != task.label)) {
                task.percent = percent
                task.label = label
                UploadStore.progress(app, task.id, percent, label)
                publish(state.copy(percent = percent, label = label))
            }
        }
        val onResult: (Boolean, String) -> Unit = { ok, message ->
            if (task.ownedSource == null) file.delete()
            if (currentTask === task) finish(app, task, ok, message)
            else releaseOwnedSource(task)
        }
        runCatching {
            val session = TransferSession.capture(task.provider)
            val commit = UploadCommit { state, remoteId -> UploadStore.checkpoint(app, task.id, state, remoteId) }
            task.commit = commit
            val worker = when (task.provider) {
                SourceProvider.BAIDU -> UploadSection(app, session, task.accountId, file, name, task.dir, commit, onProgress, onResult)
                SourceProvider.QUARK -> QuarkUploadSection(app, session, task.accountId, file, name, task.folderId, commit, onProgress, onResult)
            }
            task.worker = worker
            worker.start()
        }.onFailure {
            onResult(false, "上传失败：${it.message ?: "无法启动上传"}")
        }
    }

    private fun finish(app: Context, task: Task, ok: Boolean, message: String) {
        if (currentTask !== task) return
        releaseOwnedSource(task)
        UploadStore.finish(app, task.id, ok, message)
        UploadStore.releaseUnusedGrants(app)
        liveIds = liveIds - task.id
        currentTask = null
        state = state.copy(
            completed = state.completed + if (ok) 1 else 0,
            failed = state.failed + if (ok) 0 else 1,
        )
        pump(app)
    }

    fun cancel(context: Context, id: Long): Boolean {
        val task = currentTask
        if (task?.id == id) {
            if (task.cancelled || task.commit?.cancel() == false) return false
            task.cancelled = true
            task.worker?.cancel()
            UploadStore.progress(context, id, state.percent, "正在取消…")
            publish(state.copy(label = "正在取消…"))
            return true
        }
        val waiting = queue.firstOrNull { it.id == id } ?: return false
        queue.remove(waiting)
        releaseOwnedSource(waiting)
        UploadStore.remove(context, id)
        liveIds = liveIds - id
        publish(state.copy(queued = queue.size, total = state.total - 1))
        return true
    }

    fun cancelCurrent(context: Context) {
        currentTask?.let { cancel(context, it.id) }
    }

    /** 停止接续任务。旧 worker 的回调只清理它自己的缓存。 */
    fun stop(context: Context, message: String) {
        serviceReady = false
        if (!state.running) return
        val waiting = queue.toList()
        val tasks = waiting + listOfNotNull(currentTask)
        queue.clear()
        currentTask = null
        // 当前任务仍可能在读源文件，由准备线程关闭流后释放。
        waiting.forEach(::releaseOwnedSource)
        tasks.forEach { task ->
            if (task.commit?.cancel() != false) {
                task.cancelled = true
                task.worker?.cancel()
            }
            UploadStore.finish(context, task.id, false, message)
        }
        liveIds = emptySet()
        publish(state.copy(
            running = false, finished = true, success = false, queued = 0,
            failed = state.failed + tasks.size, message = message, label = message,
        ))
    }

    private fun releaseOwnedSource(task: Task) {
        val source = task.ownedSource ?: return
        ownedSources.remove(source.file)
    }

    fun discardCollectorSource(context: Context, record: UploadRecord) {
        val source = CollectorUploadSource.restore(context, record) ?: return
        if (source.file !in ownedSources) source.delete()
    }

    private fun clearStaleStaging(app: Context) {
        val cutoff = System.currentTimeMillis() - STALE_STAGING_MS
        runCatching {
            File(app.cacheDir, "uploads").listFiles()
                ?.filter { it.lastModified() < cutoff && TransferCleanup.fileId(it.name) !in activeIds() }
                ?.forEach { it.delete() }
        }
    }

    /**
     * 「清理失败的记录」时顺带删掉失败任务留在私有缓存里的源文件副本。
     * 活跃任务（排队中 / 正在传）的缓存必须保留，否则队列后续任务会读不到文件；
     * 判定交给 [TransferCleanup.staleFailedFiles] 纯逻辑，可单测。
     */
    fun clearFailedArtifacts(context: Context, failedIds: Set<Long>): Int {
        if (failedIds.isEmpty()) return 0
        val app = context.applicationContext
        val dir = File(app.cacheDir, "uploads")
        val names = runCatching { dir.listFiles()?.map { it.name } ?: emptyList() }
            .getOrDefault(emptyList())
        val stale = TransferCleanup.staleFailedFiles(names, failedIds, activeIds())
        var deleted = 0
        stale.forEach { name -> if (File(dir, name).delete()) deleted++ }
        return deleted
    }

    private const val STALE_STAGING_MS = 60L * 60 * 1000

    private data class StagedFile(val file: File, val name: String)

    private fun sourceName(uri: Uri): String =
        uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) } ?: "上传文件"

    private fun copyToCache(app: Context, task: Task): StagedFile {
        fun checkActive() {
            if (task.cancelled) throw IOException("已取消上传")
        }

        checkActive()
        val name = displayName(app, task.source)
        val dir = File(app.cacheDir, "uploads").apply { mkdirs() }
        // 同一条记录可立即重试。旧回调只能清理旧尝试的文件。
        val file = File(dir, "${task.id}-${task.attempt}-${UploadLogic.cacheFileName(name)}")
        main.post {
            if (currentTask === task && !task.cancelled) {
                UploadStore.setFileInfo(app, task.id, name, -1)
                publish(state.copy(name = name))
            }
        }
        try {
            copySource(app, task.source, file, ::checkActive)
            checkActive()
            return StagedFile(file, name)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: sourceName(uri)

    private fun copySource(context: Context, uri: Uri, file: File, checkActive: () -> Unit) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        input.use { src ->
            file.outputStream().use { dst ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val count = src.read(buffer)
                    if (count < 0) break
                    dst.write(buffer, 0, count)
                }
            }
        }
    }
}

/** 可由上传队列接管的私有暂存文件，每个文件使用独立的 job 目录。 */
internal class CollectorUploadSource private constructor(val file: File, private val job: File) {
    fun delete() {
        // 绝不递归清理，也不跟随移交后被替换的符号链接。
        runCatching {
            if (job.canonicalFile != job || file.canonicalFile != file) return@runCatching
            if (file.isFile) file.delete()
            if (job.isDirectory) job.delete() // 有其他文件时保留目录。
        }
    }

    companion object {
        fun restore(context: Context, record: UploadRecord): CollectorUploadSource? = runCatching {
            val cache = context.cacheDir.canonicalFile
            require(record.collectorSource.isNotBlank() && !File(record.collectorSource).isAbsolute)
            validate(cache, AccountScope.key("v", record.accountId), File(cache, record.collectorSource))
        }.getOrNull()

        fun validate(cacheDir: File, accountDirectory: String, source: File): CollectorUploadSource {
            val cache = cacheDir.canonicalFile
            val absolute = source.absoluteFile
            val account = absolute.parentFile?.parentFile
            val root = account?.parentFile
            require(account?.name == accountDirectory && root?.name == "collector" &&
                (root.parentFile == cacheDir.absoluteFile || root.parentFile == cache)) {
                "源文件不在本账号的收集缓存中"
            }
            val jobName = checkNotNull(absolute.parentFile).name
            require(jobName.startsWith("job-") && jobName.length > 4) { "无效的收集任务目录" }
            val job = File(File(File(cache, "collector"), accountDirectory), jobName)
            val expected = File(job, absolute.name)
            require(absolute.canonicalFile == expected && expected.isFile) { "无效的收集暂存文件" }
            return CollectorUploadSource(expected, job)
        }
    }
}
