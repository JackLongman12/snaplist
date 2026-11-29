package com.listingprep.ui

import android.app.Application
import kotlinx.coroutines.delay
import android.content.ContentUris
import android.content.Intent
import android.content.IntentSender
import android.provider.MediaStore
import com.listingprep.data.isActive
import com.listingprep.data.withDefaults
import com.listingprep.data.Regions
import android.net.Uri
import com.listingprep.media.Exporter
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.listingprep.data.Item
import com.listingprep.data.Settings
import com.listingprep.data.Status
import com.listingprep.data.Store
import com.listingprep.data.TokenVault
import com.listingprep.media.MediaInfo
import com.listingprep.ml.Claude
import com.listingprep.ml.Describer
import com.listingprep.ml.Ocr
import com.listingprep.ml.Codes
import com.listingprep.ml.TextSafety
import com.listingprep.ml.Price
import com.listingprep.ml.Nano
import com.listingprep.data.Photo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import com.listingprep.CrashLog
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import android.graphics.Bitmap
import kotlinx.coroutines.Job
import com.listingprep.ml.WritingService
import com.listingprep.update.UpdateState
import com.listingprep.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class UiState(
    val items: List<Item> = emptyList(),
    val settings: Settings = Settings(),
    val busy: String? = null,
    val progress: Float? = null,
    val generatingId: String? = null,
    val error: String? = null,
    /** "Item deleted · Undo" bar; [UndoUi.stamp] changes for every new action. */
    val undo: UndoUi? = null,
    /** App update status (checking, downloading, ready to install). */
    val update: UpdateUi? = null,
    /** Pop-up for a manual "Check for updates": open, and its result text when there's no update to show. */
    val updatePopup: Boolean = false,
    val updateNote: String? = null,
    /** The phone's built-in Gemini Nano: READY, DOWNLOADABLE, DOWNLOADING or UNAVAILABLE (null = not checked yet). */
    val nano: Nano.State? = null,
    /** Shown once after the app updated itself: the new build and what changed. */
    val justUpdated: UpdateUi? = null,
    /** Report from a crash last time the app ran, offered for copying once. */
    val crashReport: String? = null,
    /** An Anthropic API key is saved for cloud writing with Claude. */
    val hasClaudeKey: Boolean = false,
) {
    /** Descriptions can be written: the phone's Gemini Nano is ready, or cloud writing is on with a key. */
    val canWrite: Boolean get() = nanoReady || cloudReady
    val nanoReady: Boolean get() = nano == Nano.State.READY
    val cloudReady: Boolean get() = settings.cloudWriting && hasClaudeKey
}

data class UpdateUi(
    val build: Int,
    val label: String,
    val progress: Float? = null,
    val ready: Boolean = false,
    val notes: String = "",
    /** Found but not downloaded (auto-update is off). */
    val offerOnly: Boolean = false,
)

data class UndoUi(val message: String, val stamp: Long = System.nanoTime())

/**
 * Heavy work (photo reading) runs on two low-priority threads, so the screen keeps the
 * processor it needs to scroll and animate smoothly.
 */
private val Background = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
    Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        r.run()
    }, "listingprep-ai").apply { isDaemon = true }
}.asCoroutineDispatcher()

class AppViewModel(app: Application) : AndroidViewModel(app) {
    /**
     * Background tasks that fail show a message instead of closing the app. (Unexpected crashes
     * elsewhere are saved by CrashLog and offered for copying on the next start.)
     */
    private val safe = CoroutineExceptionHandler { _, e ->
        _state.update { it.copy(error = "Something went wrong: ${e.message ?: e.javaClass.simpleName}") }
    }

    private val ctx: Application get() = getApplication()
    private val store = Store(app)
    private val workMutex = Mutex()
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(
        UiState(
            items = store.loadItems(),
            settings = store.loadSettings(),
            hasClaudeKey = store.claudeKey != null,
        )
    )
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch(safe) { WritingService.stopRequests.collect { if (it > 0) stopWriting() } }
        viewModelScope.launch(safe) { UpdateState.error.collect { e -> if (e != null) { showError(e); UpdateState.error.value = null } } }
        // Settings from older builds: keep what still exists (in its new form), drop the rest.
        store.saveSettings(_state.value.settings)
        store.clearOldSettings()
        store.clearOldGeminiKey()
        announceUpdate()
        CrashLog.read(ctx)?.let { report ->
            if (CrashLog.canSend && _state.value.settings.crashReports) {
                // Sent automatically (anonymous, see CrashLog); kept for next time if offline.
                viewModelScope.launch(Dispatchers.IO + safe) {
                    when (CrashLog.send(report)) {
                        CrashLog.Sent.YES, CrashLog.Sent.REJECTED -> {
                            CrashLog.clear(ctx)
                            showError("Snaplist closed unexpectedly last time. An anonymous crash report was sent so it can be fixed.")
                        }
                        CrashLog.Sent.NO_RETRY_LATER -> Unit
                    }
                }
            } else {
                _state.update { it.copy(crashReport = report) }
            }
        }
        refreshNano(download = true)
        // Nothing is mid-install at launch, so any downloaded update file is leftover: remove it.
        viewModelScope.launch(Dispatchers.IO + safe) { Updater.apkFile(ctx).parentFile?.deleteRecursively() }
        // Older builds checked for updates in the background; that job is no longer used, so remove it.
        runCatching { ctx.getSystemService(android.app.job.JobScheduler::class.java).cancel(7) }
        // Leftover from builds that had a "Share photos" button.
        viewModelScope.launch(Dispatchers.IO + safe) {
            File(app.cacheDir, "share").deleteRecursively()
            // The 4.4 GB Gemma model and its engine settings from older builds: no longer used.
            File(app.filesDir, "model").deleteRecursively()
            File(app.filesDir, "model.verified").delete()
            app.filesDir.listFiles()?.filter { it.name.endsWith(".task") || it.name.endsWith(".part") }?.forEach { it.delete() }
            app.getExternalFilesDir(null)?.listFiles()?.forEach { it.deleteRecursively() }
            app.deleteSharedPreferences("ai_engine")
            File(app.cacheDir, "cutouts").deleteRecursively()
            // In-app photos no item refers to (left over if the app closed during an Undo window,
            // and the white-background copies older builds made).
            val used = store.loadItems().flatMap { it.photos }.map { it.uri }.toSet()
            val cutoff = System.currentTimeMillis() - 10 * 60 * 1000L
            cameraPhotoDir(app).listFiles()
                ?.filter { Uri.fromFile(it).toString() !in used && it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
    }

    // ---- item edits -------------------------------------------------------

    private fun setItems(transform: (List<Item>) -> List<Item>) {
        val items = _state.updateAndGet { it.copy(items = transform(it.items)) }.items
        viewModelScope.launch(saveDispatcher) { store.saveItems(items) }
    }

    fun updateItem(id: String, transform: (Item) -> Item) =
        setItems { items -> items.map { if (it.id == id) transform(it) else it } }

    // ---- undo -------------------------------------------------------------
    //
    // Destructive edits apply at once and show an Undo bar. File clean-up (deleting in-app
    // photos, Facebook copies, photo grants) waits until the bar is gone, so Undo is complete.

    private var undoBefore: List<Pair<Int, Item>> = emptyList()
    private var pendingCleanup: (suspend () -> Unit)? = null
    private var undoTimer: Job? = null

    private fun undoable(message: String, ids: Collection<String>, cleanup: (suspend () -> Unit)? = null, change: () -> Unit) {
        commitUndo()
        undoBefore = _state.value.items.withIndex().filter { it.value.id in ids }.map { it.index to it.value }
        change()
        pendingCleanup = cleanup
        _state.update { it.copy(undo = UndoUi(message)) }
        undoTimer = viewModelScope.launch(safe) {
            delay(6_000)
            undoTimer = null
            commitUndo()
            _state.update { it.copy(undo = null) }
        }
    }

    /** Makes the last action final: runs its clean-up now. */
    private fun commitUndo() {
        undoTimer?.cancel()
        undoTimer = null
        undoBefore = emptyList()
        val cleanup = pendingCleanup ?: return
        pendingCleanup = null
        CoroutineScope(Dispatchers.IO + safe).launch { cleanup() }
    }

    fun undo() {
        undoTimer?.cancel()
        undoTimer = null
        pendingCleanup = null
        val before = undoBefore
        undoBefore = emptyList()
        _state.update { it.copy(undo = null) }
        if (before.isEmpty()) return
        val ids = before.map { it.second.id }.toSet()
        setItems { current ->
            current.filterNot { it.id in ids }.toMutableList().apply {
                before.sortedBy { it.first }.forEach { (i, item) -> add(i.coerceAtMost(size), item) }
            }
        }
    }

    fun hideUndo() = _state.update { it.copy(undo = null) }

    // ---- status ---------------------------------------------------------------

    private fun setStatus(ids: List<String>, message: String, cleanup: (suspend () -> Unit)? = null, transform: (Item) -> Item) {
        if (ids.isEmpty()) return
        undoable(message, ids, cleanup) { setItems { items -> items.map { if (it.id in ids) transform(it) else it } } }
    }

    private fun count(n: Int, one: String) = if (n == 1) one else "$n items"

    /** Changes the condition and the "Condition:" line in the description to match. */
    fun setCondition(id: String, condition: String) = updateItem(id) { item ->
        val hasLine = item.description.lines().any { it.trim().startsWith("Condition:", ignoreCase = true) }
        item.copy(
            condition = condition,
            description = if (!hasLine) item.description else item.description.lines().joinToString("\n") { line ->
                if (line.trim().startsWith("Condition:", ignoreCase = true)) "Condition: $condition" else line
            },
        )
    }

    fun markSold(id: String) = markSoldAll(listOf(id))
    fun markSoldAll(ids: List<String>) =
        setStatus(ids, "${count(ids.size, "Item")} marked sold") { it.copy(status = Status.SOLD) }

    fun markActive(id: String) = markActiveAll(listOf(id))
    fun markActiveAll(ids: List<String>) = setStatus(ids, "${count(ids.size, "Item")} moved back to To post") {
        it.copy(status = if (it.description.isBlank()) Status.DRAFT else Status.READY)
    }

    /** Marks posted and (after the Undo window) removes the copies saved to Pictures/ListingPrep. */
    fun markPosted(id: String) = markPostedAll(listOf(id))
    fun markPostedAll(ids: List<String>) {
        val copies = _state.value.items.filter { it.id in ids }.flatMap { it.exportedUris }
        setStatus(ids, "${count(ids.size, "Item")} marked posted", cleanup = { Exporter.deleteExported(ctx, copies) }) {
            it.copy(status = Status.POSTED, exportedUris = emptyList())
        }
    }

    /** Gallery originals of these items, as MediaStore links Android can delete (camera shots excluded). */
    fun galleryOriginals(ids: List<String>): List<Uri> =
        _state.value.items.filter { it.id in ids }.flatMap { it.photos }.mapNotNull { p ->
            val uri = Uri.parse(p.uri)
            if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return@mapNotNull null
            // Photo picker links end in the MediaStore id of the local photo.
            val id = uri.lastPathSegment?.toLongOrNull() ?: return@mapNotNull null
            ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), id)
        }.distinct()

    fun photoCount(ids: List<String>) =
        _state.value.items.filter { it.id in ids }.sumOf { item -> item.photos.count { it.uri.startsWith("file:") } }

    /** Android's own "Allow Snaplist to delete these photos?" dialog, or null if it can't be built. */
    fun galleryDeleteRequest(uris: List<Uri>): IntentSender? =
        if (uris.isEmpty()) null
        else runCatching { MediaStore.createDeleteRequest(ctx.contentResolver, uris).intentSender }.getOrNull()

    /** Deletes items; their photos and copies are cleaned up once Undo is no longer offered. */
    fun deleteItems(ids: List<String>, allowUndo: Boolean = true) {
        val gone = _state.value.items.filter { it.id in ids }
        if (gone.isEmpty()) return
        val cleanup: suspend () -> Unit = {
            gone.forEach { Exporter.deleteExported(ctx, it.exportedUris) }
            val used = _state.value.items.flatMap { it.photos }.map { it.uri }.toSet()
            releasePhotoAccess(gone.flatMap { it.photos }.map { it.uri }.filterNot { it in used })
        }
        if (_state.value.generatingId in ids) writingJob?.cancel()
        val change = { setItems { items -> items.filterNot { it.id in ids } } }
        if (allowUndo) {
            undoable(if (gone.size == 1) "Item deleted" else "${gone.size} items deleted", ids, cleanup, change)
        } else {
            commitUndo()
            change()
            CoroutineScope(Dispatchers.IO + safe).launch { cleanup() }
        }
    }

    fun deleteItem(id: String) = deleteItems(listOf(id))

    /**
     * Lets go of photos no item uses any more: in-app camera shots are deleted, and gallery
     * photos get their long-term read access (granted by the picker) handed back.
     */
    private fun releasePhotoAccess(uris: List<String>) {
        val ownDir = cameraPhotoDir(ctx).canonicalPath
        uris.forEach {
            val uri = Uri.parse(it)
            if (uri.scheme == "file") runCatching {
                val f = File(uri.path ?: return@runCatching)
                if (f.canonicalPath.startsWith(ownDir)) f.delete()
            } else runCatching {
                ctx.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /** Photos from the in-app camera, already grouped by item (one group per "Next item"). */
    fun addCameraItems(groups: List<List<File>>): List<String> {
        if (groups.isEmpty()) return emptyList()
        val newItems = groups.map { files ->
            Item(photos = files.map { Photo(Uri.fromFile(it).toString(), it.lastModified()) })
        }
        setItems { it + newItems }
        return newItems.map { it.id }
    }

    /** After shooting: write the new items' descriptions in the background. */
    fun autoWrite() {
        if (_state.value.canWrite) generateAll()
    }

    fun setCover(id: String, index: Int) = updateItem(id) { item ->
        val p = item.photos.getOrNull(index) ?: return@updateItem item
        item.copy(photos = listOf(p) + item.photos.filterIndexed { i, _ -> i != index })
    }

    fun removePhoto(id: String, index: Int) {
        val photo = _state.value.items.find { it.id == id }?.photos?.getOrNull(index) ?: return
        val cleanup: suspend () -> Unit = {
            val used = _state.value.items.flatMap { it.photos }.map { it.uri }.toSet()
            releasePhotoAccess(listOf(photo.uri).filterNot { it in used })
        }
        undoable("Photo removed", listOf(id), cleanup) {
            setItems { items ->
                items.mapNotNull { item ->
                    if (item.id != id) item
                    else item.copy(photos = item.photos.filterIndexed { i, _ -> i != index }).takeIf { it.photos.isNotEmpty() }
                }
            }
        }
    }

    /** Quick re-shoot: a new camera photo takes this photo's place (same position, e.g. cover). Undo-able. */
    fun replacePhoto(id: String, index: Int, file: File) {
        val old = _state.value.items.find { it.id == id }?.photos?.getOrNull(index)
        if (old == null) { file.delete(); return }
        val fresh = Photo(Uri.fromFile(file).toString(), file.lastModified())
        val cleanup: suspend () -> Unit = {
            val used = _state.value.items.flatMap { it.photos }.map { it.uri }.toSet()
            releasePhotoAccess(listOf(old.uri).filterNot { it in used })
        }
        undoable("Photo replaced", listOf(id), cleanup) {
            updateItem(id) { item ->
                item.copy(photos = item.photos.mapIndexed { i, p -> if (i == index) fresh else p })
            }
        }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        val s = _state.updateAndGet { it.copy(settings = transform(it.settings)) }.settings
        store.saveSettings(s)
    }

    /** Saves (or, when blank, removes) the Anthropic API key for cloud writing. */
    fun saveClaudeKey(key: String?) {
        val k = key?.trim()?.takeIf { it.isNotEmpty() }
        store.claudeKey = k
        _state.update { it.copy(hasClaudeKey = k != null) }
        if (k == null) updateSettings { it.copy(cloudWriting = false) }
    }

    fun showError(message: String) = _state.update { it.copy(error = message) }
    fun clearError() = _state.update { it.copy(error = null) }

    // ---- background work (one job at a time) -----------------------------

    /** Every queued or running background task, so Stop can cancel all of them (e.g. if one hangs). */
    private val workJobs = java.util.Collections.synchronizedSet(mutableSetOf<Job>())

    private fun work(label: String, block: suspend () -> Unit): Job = viewModelScope.launch(safe) {
        val me = coroutineContext[Job]!!
        workJobs += me
        try { workMutex.withLock {
            _state.update { it.copy(busy = label, progress = null, error = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(busy = null, progress = null, generatingId = null) }
            }
        } } finally { workJobs -= me }
    }

    /**
     * Stops everything running or queued: writing, refreshing, photo reading, price search.
     * A stuck AI call is abandoned (it finishes on its own and its answer is thrown away).
     */
    fun stopAll() {
        writingJob?.cancel()
        workJobs.toList().forEach { it.cancel() }
        _state.update { it.copy(busy = null, progress = null, generatingId = null) }
    }

    private fun progress(label: String, value: Float?) =
        _state.update { it.copy(busy = label, progress = value) }

    /** Photos picked from the gallery become one item, in the order picked. */
    fun importPhotos(uris: List<Uri>) = work("Adding photos…") {
        val known = _state.value.items.flatMap { it.photos }.map { it.uri }.toSet()
        val fresh = uris.filter { it.toString() !in known }
        if (fresh.isEmpty()) {
            showError("Those photos are already in your items.")
            return@work
        }
        val cr = ctx.contentResolver
        val photos = withContext(Dispatchers.IO) {
            fresh.map { uri ->
                runCatching { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                Photo(uri.toString(), MediaInfo.takenAt(cr, uri))
            }
        }
        setItems { it + Item(photos = photos) }
        autoWrite()
    }

    fun generate(id: String) { writingJob = work("Writing description…") { generateOne(id) } }

    fun generateAll() { writingJob = generateAllJob() }

    private fun generateAllJob() = work("Writing descriptions…") {
        val ids = _state.value.items
            .filter { it.description.isBlank() && it.isActive }
            .map { it.id }
        if (ids.isEmpty()) return@work
        // Keeps going if you leave the app; a notification says when it's done.
        WritingService.start(ctx, "Writing description 1 of ${ids.size}…")
        var done = 0
        try {
            var failed: String? = null
            var next: Deferred<Analysis>? = null
            ids.forEachIndexed { i, id ->
                val ready = next
                // Start reading the next item's photos now, while the model writes this one.
                next = ids.getOrNull(i + 1)?.let { nid ->
                    _state.value.items.find { it.id == nid }?.let { nextItem -> viewModelScope.async { analyze(nextItem) } }
                }
                if (_state.value.items.none { it.id == id }) { ready?.cancel(); return@forEachIndexed } // deleted meanwhile
                progress("Writing description ${i + 1} of ${ids.size}", i.toFloat() / ids.size)
                WritingService.update(ctx, "Writing description ${i + 1} of ${ids.size}…")
                try {
                    generateOne(id, ready)
                    done++
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e // Stop pressed
                    // Only this item was cancelled (deleted while writing): carry on with the rest.
                } catch (e: Exception) {
                    failed = e.message
                }
                _state.update { it.copy(generatingId = null) }
            }
            failed?.let { showError(it) }
        } finally {
            WritingService.finish(
                ctx,
                if (done > 0) "$done description${if (done == 1) "" else "s"} ready. Check them before posting." else null,
            )
        }
    }

    /** Checks the phone's built-in AI; asks Android to fetch it when the phone supports it. */
    fun refreshNano(download: Boolean = false) {
        viewModelScope.launch(safe) {
            var st = Nano.state()
            _state.update { it.copy(nano = st) }
            if (download && st == Nano.State.DOWNLOADABLE) {
                _state.update { it.copy(nano = Nano.State.DOWNLOADING) }
                Nano.download()
                st = Nano.state()
                _state.update { it.copy(nano = st) }
            }
        }
    }

    /** One listing from the built-in Gemini Nano, or null if it isn't usable / gave a bad answer. */
    private suspend fun nanoListing(prompt: String, photo: android.graphics.Bitmap?, temperature: Float): Describer.Listing? {
        if (!_state.value.nanoReady) return null
        val text = runCatching { Nano.generate(prompt, photo, temperature) }.getOrNull() ?: return null
        return Describer.parse(text).takeUnless { Describer.looksBroken(it) }
    }

    /**
     * One listing from Claude in the cloud, or null if cloud writing is off or gave a bad answer.
     * If Claude can't be reached, the phone's AI writes it instead (with a note saying why).
     */
    private suspend fun cloudListing(prompt: String, photos: List<ByteArray>): Describer.Listing? {
        if (!_state.value.cloudReady) return null
        val key = store.claudeKey ?: return null
        return try {
            val text = runInterruptible(Dispatchers.IO) { Claude.write(key, photos, prompt) }
            Describer.parse(text).takeUnless { Describer.looksBroken(it) }
        } catch (e: Claude.Failed) {
            if (!_state.value.nanoReady) throw IllegalStateException(e.message)
            showError("${e.message} This one was written on the phone instead.")
            null
        }
    }

    private var writingJob: Job? = null

    /**
     * You tell the AI what the item is (e.g. "Sony WH-1000XM4 headphones"); the listing is
     * rewritten on the phone from your answer and the photos.
     */
    fun identifyAndWrite(id: String, identity: String) {
        val what = identity.trim().take(200)
        if (what.isBlank()) return
        updateItem(id) { it.copy(identity = what, unsure = false) }
        writingJob = work("Writing the description…") {
            generateOne(id, replacePrice = true)
        }
    }

    /** Stops writing descriptions (the one in progress is discarded). */
    fun stopWriting() {
        writingJob?.cancel()
    }

    /** Clears an AI description (and title) so you can write your own or try the AI again. */
    fun clearDescription(id: String) =
        undoable("Description deleted", listOf(id)) {
            updateItem(id) { it.copy(title = "", description = "", status = if (it.isActive) Status.DRAFT else it.status) }
        }

    /** What the photos say, worked out before the model runs (text, codes, the cover for the AI). */
    private class Analysis(val ocr: String, val codes: List<String>, val cover: Bitmap?, val uploads: List<ByteArray> = emptyList())

    /**
     * Each photo is decoded once and read for text and codes, two at a time. For a batch it
     * overlaps with the AI writing the previous item.
     */
    private suspend fun analyze(item: Item): Analysis = withContext(Background) {
        val cr = ctx.contentResolver
        val cloud = _state.value.cloudReady
        val ocr = Ocr.client()
        val scanner = Codes.scanner()
        try {
            val gate = Semaphore(2)
            val parts = item.photos.take(12).mapIndexed { i, p ->
                async {
                    gate.withPermit {
                        val bmp = runCatching { MediaInfo.decode(cr, Uri.parse(p.uri), 1600) }.getOrNull() ?: return@withPermit null
                        val codes = Codes.foundIn(scanner, bmp)
                        val text = if (i < 6) Ocr.linesIn(ocr, bmp) else emptyList()
                        // Cloud writing: the first few photos, shrunk to JPEGs for upload.
                        val upload = if (cloud && i < Claude.MAX_PHOTOS) runCatching { Claude.jpeg(bmp) }.getOrNull() else null
                        val cover = if (i == 0) {
                            val s = 768f / maxOf(bmp.width, bmp.height)
                            if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, false)
                        } else null
                        bmp.recycle()
                        Parts(text, codes, cover, upload)
                    }
                }
            }.awaitAll()
            Analysis(
                ocr = Ocr.clean(parts.flatMap { it?.text.orEmpty() }),
                codes = parts.flatMap { it?.codes.orEmpty() }.distinct().take(8),
                cover = parts.firstOrNull()?.cover,
                uploads = parts.mapNotNull { it?.upload },
            )
        } finally {
            ocr.close()
            scanner.close()
        }
    }

    private class Parts(val text: List<String>, val codes: List<String>, val cover: Bitmap?, val upload: ByteArray?)

    private suspend fun generateOne(id: String, ready: Deferred<Analysis>? = null, replacePrice: Boolean = false) {
        val item = _state.value.items.find { it.id == id } ?: return
        val settings = _state.value.settings
        if (!_state.value.canWrite) throw IllegalStateException(NO_AI)
        _state.update { it.copy(generatingId = id) }
        val label = _state.value.busy
        val listing = withContext(Background) {
            val pending = ready ?: async { analyze(item) }
            val analysis = pending.await()
            val codes = analysis.codes
            if (codes != item.codes) updateItem(id) { it.copy(codes = codes) }
            val style = settings.writingStyle
            val place = Regions.describe(settings)
            val prompt = Describer.prompt(item.copy(codes = codes), analysis.ocr, style, place, Regions.current(settings).currency)

            // Claude if cloud writing is on, otherwise (or if Claude can't be reached) the phone's Gemini Nano.
            var result: Describer.Listing? = null
            if (_state.value.cloudReady) {
                progress("Writing with Claude…", _state.value.progress)
                result = cloudListing(prompt, analysis.uploads)
                progress(label ?: "Writing description…", _state.value.progress)
            }
            if (result == null) result = nanoListing(prompt, analysis.cover, 0.2f)
            analysis.cover?.recycle()
            result ?: throw IllegalStateException(
                "The AI's answer didn't make sense, so it wasn't saved. Add a few words in Notes " +
                    "(what the item is) and tap Write description again."
            )
        }
        updateItem(id) {
            it.copy(
                title = TextSafety.clean(listing.title).ifBlank { it.title },
                description = withDefaults(TextSafety.clean(listing.description), it.condition, _state.value.settings),
                status = if (it.isActive) Status.READY else it.status,
                unsure = !listing.identified && it.identity.isBlank(),
                // Start the price at the product's original retail price (MSRP) when the AI gives one.
                // "What is it?" replaces the old price; a normal write only fills an empty one.
                price = listing.msrp?.takeIf { _ -> it.price.isBlank() || replacePrice }?.let(Price::round) ?: it.price,
            )
        }
        _state.update { it.copy(generatingId = null) }
    }

    /** Reads barcodes / QR codes from every photo (the code is often on just one angle). */
    private suspend fun scanCodesIn(uris: List<Uri>): List<String> {
        val cr = ctx.contentResolver
        val found = mutableListOf<String>()
        uris.take(16).forEach { uri ->
            val bmp = runCatching { MediaInfo.decode(cr, uri, 1600) }.getOrNull() ?: return@forEach
            found += Codes.read(listOf(bmp))
            bmp.recycle()
        }
        return found.distinct().take(8)
    }

    fun scanCodes(id: String) = work("Looking for barcodes and QR codes…") {
        val item = _state.value.items.find { it.id == id } ?: return@work
        val codes = withContext(Background) { scanCodesIn(item.photos.map { Uri.parse(it.uri) }) }
        updateItem(id) { it.copy(codes = codes) }
        if (codes.isEmpty()) showError("No barcode or QR code found. Take a close, sharp photo of it and try again.")
    }

    // ---- leftovers: shared photo copies -------------------------------------

    /**
     * Wipes everything the app has stored: items, shared photo copies, the API key, caches.
     * Your original photos are never touched.
     */
    fun eraseEverything() = viewModelScope.launch(safe) {
        // Never waits for other work: stops it first, so Erase works even if something is stuck.
        stopAll()
        _state.update { it.copy(busy = "Erasing app data…") }
        withContext(Dispatchers.IO) {
            Exporter.deleteAllOwned(ctx)
            ctx.contentResolver.persistedUriPermissions.forEach {
                runCatching { ctx.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            listOf(ctx.getExternalFilesDir(null), ctx.filesDir, ctx.cacheDir, ctx.noBackupFilesDir, ctx.externalCacheDir)
                .filterNotNull()
                .forEach { dir -> dir.listFiles()?.forEach { it.deleteRecursively() } }
            // Bundled libraries (ML Kit) keep their own databases and prefs.
            ctx.databaseList().forEach { ctx.deleteDatabase(it) }
            File(ctx.dataDir, "shared_prefs").listFiles()
                ?.filter { it.name != "settings.xml" }
                ?.forEach { it.delete() }
        }
        store.clearOldGeminiKey()
        store.claudeKey = null
        _state.update { it.copy(hasClaudeKey = false) }
        TokenVault.deleteKey()
        setItems { emptyList() } // goes through the same save queue, so no stale write lands after
        store.saveSettings(Settings())
        _state.update { UiState(settings = Settings()) }
    }

    /** Deletes every photo copy this app ever saved to the shared gallery. */
    fun deleteAllSharedCopies() = viewModelScope.launch(safe) {
        val n = withContext(Dispatchers.IO) { Exporter.deleteAllOwned(ctx) }
        setItems { items -> items.map { it.copy(exportedUris = emptyList()) } }
        showError("Deleted $n photo copies from Pictures/ListingPrep.")
    }

    // ---- app updates (from GitHub releases) ----------------------------------

    private var updateApk: File? = null
    private var updateJob: Job? = null

    /** Checks GitHub for a newer build and downloads + verifies it. */
    fun checkForUpdate(manual: Boolean = true) {
        if (updateJob?.isActive == true) return
        if (manual && _state.value.update?.offerOnly == true) _state.update { it.copy(update = null) }
        updateJob = viewModelScope.launch(safe) {
            if (manual) _state.update { it.copy(updatePopup = true, updateNote = "Checking for updates…") }
            val release = withContext(Dispatchers.IO) { runCatching { Updater.check(ctx) } }
            store.lastUpdateCheck = System.currentTimeMillis()
            val r = release.getOrElse {
                _state.update { s -> s.copy(update = null) }
                if (manual) _state.update { s -> s.copy(updateNote = "Couldn't check for updates: ${it.message}") }
                return@launch
            }
            if (r != null) {
                store.availableBuild = r.build
            }
            if (r == null) {
                _state.update { it.copy(update = null) }
                if (manual) _state.update { it.copy(updateNote = "You're on the latest build (${Updater.installedBuild(ctx)}).") }
                return@launch
            }
            if (!manual && !_state.value.settings.autoUpdate) {
                // Auto-update is off: just suggest it on the home screen; downloading waits for a tap.
                _state.update { it.copy(update = UpdateUi(r.build, "Build ${r.build} is available.", notes = r.notes, offerOnly = true)) }
                return@launch
            }
            _state.update { it.copy(update = UpdateUi(r.build, "Downloading build ${r.build}…", 0f, notes = r.notes)) }
            var last = 0L
            val apk = withContext(Dispatchers.IO) {
                runCatching {
                    Updater.download(ctx, r) { p ->
                        val now = System.currentTimeMillis()
                        if (now - last > 400) { last = now; _state.update { it.copy(update = UpdateUi(r.build, "Downloading build ${r.build}…", p, notes = r.notes)) } }
                    }
                }
            }.getOrElse {
                _state.update { s -> s.copy(update = null) }
                if (_state.value.updatePopup) _state.update { s -> s.copy(updateNote = "Update not installed: ${it.message}") }
                else showError("Update not installed: ${it.message}")
                return@launch
            }
            updateApk = apk
            store.pendingNotes = r.build to r.notes
            if (manual) {
                installOnLeave = false
                _state.update {
                    it.copy(
                        update = UpdateUi(r.build, "Build ${r.build} is ready to install.", ready = true, notes = r.notes),
                        updatePopup = true, // you asked: show what's changing and let you pick when
                        updateNote = null,
                    )
                }
            } else {
                // Automatic: no pop-up. It installs the next time you leave the app, and the
                // "App updated" note shows what changed when you come back.
                installOnLeave = true
                _state.update {
                    it.copy(update = UpdateUi(r.build, "Build ${r.build} installs when you leave the app.", ready = true, notes = r.notes))
                }
            }
        }
    }

    fun canInstallUpdates() = Updater.canInstall(ctx)

    /** Every time the app is opened (or you come back to it): look for a new build. No background checks. */
    fun onAppVisible() {
        if (_state.value.update?.ready == true) return
        checkForUpdate(manual = false)
    }

    /** After an update, the first launch says so (with what changed) instead of you checking Settings. */
    private fun announceUpdate() {
        val installed = Updater.installedBuild(ctx)
        val seen = store.lastSeenBuild
        store.lastSeenBuild = installed
        if (seen <= 0L || installed <= seen) return // first install, or nothing new
        val notes = store.pendingNotes?.takeIf { it.first.toLong() == installed }?.second.orEmpty()
        store.pendingNotes = null
        _state.update { it.copy(justUpdated = UpdateUi(installed.toInt(), "Snaplist is now on build $installed.", notes = notes)) }
    }

    fun dismissCrashReport() {
        CrashLog.clear(ctx)
        _state.update { it.copy(crashReport = null) }
    }

    fun dismissJustUpdated() = _state.update { it.copy(justUpdated = null) }

    fun openUpdatePopup() = _state.update { it.copy(updatePopup = true) }

    fun closeUpdatePopup() = _state.update { it.copy(updatePopup = false, updateNote = null) }

    /** Installs now (the app closes and reopens updated). */
    fun installUpdate() {
        val apk = updateApk ?: return
        if (!Updater.canInstall(ctx)) return
        viewModelScope.launch(Dispatchers.IO + safe) {
            runCatching { Updater.install(ctx, apk) }.onFailure { showError("Update failed: ${it.message}") }
        }
    }

    /** Called when you leave the app: installs a ready update unless something is still running. */
    /** Set when you tap "When I leave the app" after reading the update summary. */
    private var installOnLeave = false

    fun installWhenLeaving() {
        installOnLeave = true
        _state.update { s ->
            s.copy(
                updatePopup = false,
                update = s.update?.copy(label = "Build ${s.update.build} installs when you leave the app."),
            )
        }
    }

    fun installUpdateIfIdle() {
        val s = _state.value
        if (installOnLeave && s.update?.ready == true && s.busy == null && s.generatingId == null) {
            installUpdate()
        }
    }

    override fun onCleared() {
        commitUndo()
    }

    companion object {
        const val NO_AI = "This phone's built-in AI (Gemini Nano) isn't ready. Turn on cloud writing with Claude in Settings to write descriptions."
    }
}
