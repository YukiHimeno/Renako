package renako.ui.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import renako.core.canvas.ExcalidrawCodec
import renako.core.canvas.ExcalidrawDocument
import renako.core.canvas.PdfCanvasPage
import renako.core.crdt.AutomergeVaultRepository
import renako.core.grid.GridCodec
import renako.core.grid.GridDataSource
import renako.core.grid.GridDataSourceKind
import renako.core.grid.GridDocument
import renako.core.mcp.RenakoMcpServer
import renako.core.model.NoteSummary
import renako.core.model.NoteType
import renako.core.sync.RemoteStorageBackend
import renako.core.sync.RenakoSyncEngine
import renako.core.sync.SyncBackendType
import renako.core.sync.SyncConfig
import renako.core.sync.SyncReport
import renako.core.update.RenakoUpdateChecker
import renako.core.update.UpdateCheckResult
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiNotificationState
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class UiPrefs(
    val darkMode: Boolean = false,
    val liquidGlassEnabled: Boolean = false,
    val scrollEdgeBlurEnabled: Boolean = false,
    val showExplorer: Boolean = true,
    val showInspector: Boolean = false,
    val accentColorMode: String = "DEFAULT", // DEFAULT, SYSTEM, CUSTOM
    val customAccentHex: String = "#4F46E5",
    val paletteStyleName: String = "TonalSpot", // TonalSpot, Expressive, Vibrant, Neutral
    val pureBlackDark: Boolean = false,
    val uiFont: String = "DEFAULT", // DEFAULT, SANS, SERIF, MONO, or system font name
    val contentFont: String = "DEFAULT",
    val mcpEnabled: Boolean = false,
    val mcpPort: Int = 38471,
)

enum class CloudSyncStatus {
    DISABLED,
    SYNCED,
    PENDING,
    SYNCING,
    OFFLINE,
}

/**
 * High-performance reactive application state for Renako with Notion-style Seamless Auto-Sync.
 *
 * Key invariants:
 * 1. Typing and drawing NEVER perform synchronous Automerge disk I/O on the UI thread.
 *    Local mutations flush to Automerge CRDT via a 350ms debounced coroutine on [Dispatchers.IO].
 * 2. When a remote backend is configured and auto-sync is enabled, edits automatically trigger
 *    a fast incremental push (1.2s debounce, zero remote directory listings), while an adaptive
 *    background polling loop silently pulls & CRDT-merges remote edits without toast spam.
 * 3. Offline edits remain safely persisted in Automerge CRDT and merge automatically on reconnect.
 */
class RenakoAppState(
    vaultDir: File = PlatformBridge.defaultVaultDir(),
    private val scope: CoroutineScope,
    val notifications: MochiNotificationState,
) {
    val repository = AutomergeVaultRepository(vaultDir)
    val syncEngine = RenakoSyncEngine(repository)

    var notes by mutableStateOf<List<NoteSummary>>(emptyList())
        private set
    var backlinkVersion by mutableStateOf(0L)
        private set
    var folders by mutableStateOf<List<String>>(emptyList())
        private set
    var activeFolder by mutableStateOf("")
    var casBlobCount by mutableStateOf(repository.cas.listHashes().size)
        private set
    var casResources by mutableStateOf(repository.cas.listAllRefs().sortedBy { it.fileName.lowercase() })
        private set
    var renamingBlobHash by mutableStateOf<String?>(null)
    var showCommandPalette by mutableStateOf(false)
    var showShortcutsDialog by mutableStateOf(false)
    var showHistoryDialog by mutableStateOf(false)
    var noteHistorySnapshots by mutableStateOf<List<AutomergeVaultRepository.NoteHistorySnapshot>>(emptyList())
        private set

    // Obsidian-style multi-tab workspace
    var openTabIds by mutableStateOf<List<String>>(emptyList())
        private set
    private val closedTabStack = ArrayDeque<String>()
    var selectedNoteId by mutableStateOf<String?>(null)
        private set

    private val prefsFile = File(vaultDir, "ui_prefs.json")
    private val prefsJson = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val initialPrefs = runCatching {
        if (prefsFile.exists()) prefsJson.decodeFromString<UiPrefs>(prefsFile.readText()) else UiPrefs()
    }.getOrDefault(UiPrefs())

    var filterType by mutableStateOf<NoteType?>(null)
    var searchQuery by mutableStateOf("")
    var darkMode by mutableStateOf(initialPrefs.darkMode)
    var liquidGlassEnabled by mutableStateOf(initialPrefs.liquidGlassEnabled)
    var scrollEdgeBlurEnabled by mutableStateOf(initialPrefs.scrollEdgeBlurEnabled)
    var accentColorMode by mutableStateOf(initialPrefs.accentColorMode)
    var customAccentHex by mutableStateOf(initialPrefs.customAccentHex)
    var paletteStyleName by mutableStateOf(initialPrefs.paletteStyleName)
    var pureBlackDark by mutableStateOf(initialPrefs.pureBlackDark)
    var uiFont by mutableStateOf(initialPrefs.uiFont)
    var contentFont by mutableStateOf(initialPrefs.contentFont)
    var mcpEnabled by mutableStateOf(initialPrefs.mcpEnabled)
    var mcpPort by mutableStateOf(initialPrefs.mcpPort)
    var mcpRunning by mutableStateOf(false)
        private set
    var mcpEndpointUrl by mutableStateOf<String?>(null)
        private set
    var mcpError by mutableStateOf<String?>(null)
        private set

    private val mcpServer = RenakoMcpServer(
        repository = repository,
        pdfTextExtractor = { bytes -> PlatformBridge.extractPdfText(bytes) },
    ) {
        scope.launch(Dispatchers.Main) {
            reloadNotes()
            markDirtyAndAutoPush(index = true)
        }
    }

    // Folder tree & TOC jump state
    var expandedFolders by mutableStateOf<Set<String>>(emptySet())
        private set
    var movingNoteId by mutableStateOf<String?>(null)
    var jumpToLineRequest by mutableStateOf<Pair<Int, Long>?>(null)
        private set

    // Update checker state
    var updateInfo by mutableStateOf<UpdateCheckResult?>(null)
        private set
    var isCheckingUpdate by mutableStateOf(false)
        private set
    var updateCheckError by mutableStateOf<String?>(null)
        private set

    // Obsidian desktop panels
    var showExplorer by mutableStateOf(initialPrefs.showExplorer)
    var showInspector by mutableStateOf(initialPrefs.showInspector)

    fun saveUiPrefs() {
        val snap = UiPrefs(
            darkMode = darkMode,
            liquidGlassEnabled = liquidGlassEnabled,
            scrollEdgeBlurEnabled = scrollEdgeBlurEnabled,
            showExplorer = showExplorer,
            showInspector = showInspector,
            accentColorMode = accentColorMode,
            customAccentHex = customAccentHex,
            paletteStyleName = paletteStyleName,
            pureBlackDark = pureBlackDark,
            uiFont = uiFont,
            contentFont = contentFont,
            mcpEnabled = mcpEnabled,
            mcpPort = mcpPort,
        )
        scope.launch(Dispatchers.IO) {
            runCatching {
                prefsFile.parentFile?.mkdirs()
                prefsFile.writeText(prefsJson.encodeToString(snap))
            }
        }
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (isCheckingUpdate) return
        scope.launch {
            isCheckingUpdate = true
            updateCheckError = null
            val res = RenakoUpdateChecker.checkForUpdates(silent = silent)
            isCheckingUpdate = false
            res.fold(
                onSuccess = { info ->
                    updateInfo = info
                    if (info.hasUpdate) {
                        notify("发现新版本 v${info.latestVersion}", "可在设置中前往下载")
                    } else if (!silent) {
                        notify("已是最新版本", "当前版本 v${info.currentVersion}")
                    }
                },
                onFailure = { err ->
                    updateCheckError = err.message ?: "检查更新失败"
                    if (!silent) {
                        notify("检查更新失败", updateCheckError)
                    }
                },
            )
        }
    }

    private fun shortBackendLabel(type: SyncBackendType): String = when (type) {
        SyncBackendType.S3 -> "S3"
        SyncBackendType.WEBDAV -> "WebDAV"
        SyncBackendType.LOCAL_FOLDER -> "本地目录"
        SyncBackendType.NONE -> "本地"
    }

    // Dialog states
    var showSettingsDialog by mutableStateOf(false)
    var showSyncDialog by mutableStateOf(false)
    var showNewFolderDialog by mutableStateOf(false)
    var newFolderParentPath by mutableStateOf("")
    var renamingFolder by mutableStateOf<String?>(null)
    var movingFolderPath by mutableStateOf<String?>(null)
    var renamingNoteId by mutableStateOf<String?>(null)

    // Active note content states
    var activeFolioMarkdown by mutableStateOf("")
        private set
    var activeFolioSelection by mutableStateOf(TextRange.Zero)
        private set
    var folioSelectionSyncToken by mutableStateOf(0L)
        private set
    var activeCanvasDoc by mutableStateOf(ExcalidrawDocument())
        private set
    var activeGridDoc by mutableStateOf(GridDocument())
        private set

    // Seamless Notion-style sync state
    var syncConfig by mutableStateOf(syncEngine.loadConfig())
    var cloudSyncStatus by mutableStateOf(CloudSyncStatus.DISABLED)
        private set
    var lastSyncedEpochMs by mutableStateOf<Long?>(null)
        private set
    var lastSyncError by mutableStateOf<String?>(null)
        private set
    var statusBanner by mutableStateOf<String?>("就绪 (Automerge CRDT / SHA-256 CAS)")

    val isSyncing: Boolean
        get() = cloudSyncStatus == CloudSyncStatus.SYNCING

    // Debounced async persistence
    private var pendingSaveJob: Job? = null
    @Volatile
    private var pendingSaveAction: (() -> Unit)? = null

    // Seamless auto-sync dirty tracking & coroutines
    private val dirtyNoteIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val dirtyIndex = AtomicBoolean(false)
    private val dirtyBlobs = AtomicBoolean(false)
    private var autoPushJob: Job? = null
    private var autoSyncLoopJob: Job? = null
    private var consecutiveFailures = 0

    init {
        repository.seedDemoNotesIfEmpty()
        notes = repository.listNotes()
        folders = repository.listFolders()
        casBlobCount = repository.cas.listHashes().size
        expandedFolders = folders.toSet()
        val initial = notes.firstOrNull { it.meta.type == NoteType.FOLIO } ?: notes.firstOrNull()
        initial?.let { selectNote(it.meta.id) }
        restartAutoSyncLoop()
        if (mcpEnabled) {
            applyMcpServerState(true, mcpPort)
        }
    }

    fun applyMcpServerState(enabled: Boolean, port: Int) {
        val safePort = port.coerceIn(1024, 65535)
        mcpEnabled = enabled
        mcpPort = safePort
        saveUiPrefs()
        scope.launch(Dispatchers.IO) {
            if (!enabled) {
                mcpServer.stop()
                withContext(Dispatchers.Main) {
                    mcpRunning = false
                    mcpEndpointUrl = null
                    mcpError = null
                }
            } else {
                val res = mcpServer.start(safePort)
                withContext(Dispatchers.Main) {
                    res.fold(
                        onSuccess = { url ->
                            mcpRunning = true
                            mcpEndpointUrl = url
                            mcpError = null
                        },
                        onFailure = { err ->
                            mcpRunning = false
                            mcpEndpointUrl = null
                            mcpError = err.message ?: "当前平台不支持内置 HTTP MCP 服务"
                        },
                    )
                }
            }
        }
    }

    private fun expandPathWithAncestors(path: String) {
        val clean = repository.normalizeFolderPath(path)
        if (clean.isEmpty()) return
        val parts = clean.split('/')
        val ancestors = (1..parts.size).map { parts.take(it).joinToString("/") }
        expandedFolders = expandedFolders + ancestors
    }

    fun toggleFolder(folder: String) {
        activeFolder = folder
        expandedFolders = if (folder in expandedFolders) expandedFolders - folder else expandedFolders + folder
    }

    fun openNewFolderDialog(parentPath: String = activeFolder) {
        newFolderParentPath = repository.normalizeFolderPath(parentPath)
        showNewFolderDialog = true
    }

    fun createFolder(name: String, parentPath: String = newFolderParentPath) {
        val cleanName = repository.normalizeFolderPath(name)
        if (cleanName.isEmpty()) return
        val cleanParent = repository.normalizeFolderPath(parentPath)
        val fullPath = if (cleanParent.isEmpty()) cleanName else "$cleanParent/$cleanName"
        repository.createFolder(fullPath)
        expandPathWithAncestors(fullPath)
        activeFolder = fullPath
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun renameFolder(oldPath: String, newNameOrPath: String) {
        val cleanOld = repository.normalizeFolderPath(oldPath)
        val input = repository.normalizeFolderPath(newNameOrPath)
        if (cleanOld.isEmpty() || input.isEmpty()) return
        // If user entered a simple leaf name (no '/'), preserve the current parent directory
        val parent = cleanOld.substringBeforeLast('/', "")
        val targetPath = if ('/' in input || parent.isEmpty()) input else "$parent/$input"
        if (targetPath == cleanOld || targetPath.startsWith("$cleanOld/")) return
        flushPendingSave()
        repository.renameFolder(cleanOld, targetPath)
        val oldPrefix = "$cleanOld/"
        if (activeFolder == cleanOld) activeFolder = targetPath
        else if (activeFolder.startsWith(oldPrefix)) activeFolder = "$targetPath/${activeFolder.removePrefix(oldPrefix)}"
        expandedFolders = expandedFolders.map { f ->
            when {
                f == cleanOld -> targetPath
                f.startsWith(oldPrefix) -> "$targetPath/${f.removePrefix(oldPrefix)}"
                else -> f
            }
        }.toSet()
        expandPathWithAncestors(targetPath)
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun moveFolder(oldPath: String, newParentPath: String) {
        val cleanOld = repository.normalizeFolderPath(oldPath)
        val cleanParent = repository.normalizeFolderPath(newParentPath)
        if (cleanOld.isEmpty()) return
        val leaf = cleanOld.substringAfterLast('/')
        val targetPath = if (cleanParent.isEmpty()) leaf else "$cleanParent/$leaf"
        if (targetPath == cleanOld || targetPath.startsWith("$cleanOld/")) return
        flushPendingSave()
        repository.moveFolder(cleanOld, cleanParent)
        val oldPrefix = "$cleanOld/"
        if (activeFolder == cleanOld) activeFolder = targetPath
        else if (activeFolder.startsWith(oldPrefix)) activeFolder = "$targetPath/${activeFolder.removePrefix(oldPrefix)}"
        expandedFolders = expandedFolders.map { f ->
            when {
                f == cleanOld -> targetPath
                f.startsWith(oldPrefix) -> "$targetPath/${f.removePrefix(oldPrefix)}"
                else -> f
            }
        }.toSet()
        expandPathWithAncestors(targetPath)
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun deleteFolder(folderPath: String) {
        val clean = repository.normalizeFolderPath(folderPath)
        if (clean.isEmpty()) return
        flushPendingSave()
        repository.deleteFolder(clean)
        val prefix = "$clean/"
        if (activeFolder == clean || activeFolder.startsWith(prefix)) {
            activeFolder = clean.substringBeforeLast('/', "")
        }
        expandedFolders = expandedFolders.filterNot { it == clean || it.startsWith(prefix) }.toSet()
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun quickCreateNote(type: NoteType, folder: String = activeFolder) {
        val baseTitle = "未命名${type.zhName}"
        val existingTitles = notes.map { it.meta.title }.toSet()
        var title = baseTitle
        var idx = 2
        while (title in existingTitles) {
            title = "$baseTitle $idx"
            idx++
        }
        createNote(type, title, folder)
    }

    fun moveNoteToFolder(noteId: String, folder: String) {
        flushPendingSave()
        val clean = repository.normalizeFolderPath(folder)
        repository.moveNoteToFolder(noteId, clean)
        if (clean.isNotEmpty()) expandPathWithAncestors(clean)
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun jumpToHeadingLine(lineIndex: Int) {
        jumpToLineRequest = lineIndex to System.nanoTime()
    }

    val filteredNotes: List<NoteSummary>
        get() = notes.filter { item ->
            val matchType = filterType == null || item.meta.type == filterType
            val q = searchQuery.trim()
            val matchQuery = q.isEmpty() ||
                item.meta.title.contains(q, ignoreCase = true) ||
                item.preview.contains(q, ignoreCase = true) ||
                item.meta.tags.any { it.contains(q, ignoreCase = true) }
            matchType && matchQuery
        }

    val selectedNote: NoteSummary?
        get() = notes.firstOrNull { it.meta.id == selectedNoteId }

    val openTabs: List<NoteSummary>
        get() = openTabIds.mapNotNull { id -> notes.firstOrNull { it.meta.id == id } }

    fun notify(title: String, subtitle: String? = null) {
        statusBanner = if (subtitle != null) "$title - $subtitle" else title
        notifications.show(title = title, subtitle = subtitle)
    }

    fun flushPendingSave() {
        pendingSaveJob?.cancel()
        pendingSaveJob = null
        val action = pendingSaveAction
        pendingSaveAction = null
        action?.invoke()
    }

    fun shutdown() {
        autoPushJob?.cancel()
        autoSyncLoopJob?.cancel()
        mcpServer.stop()
        flushPendingSave()
    }

    private fun scheduleAsyncSave(noteId: String? = null, action: () -> Unit) {
        pendingSaveAction = action
        pendingSaveJob?.cancel()
        if (noteId != null) dirtyNoteIds.add(noteId)
        pendingSaveJob = scope.launch(Dispatchers.IO) {
            delay(350)
            val toRun = pendingSaveAction
            pendingSaveAction = null
            toRun?.invoke()
            scheduleAutoPush()
        }
    }

    private fun markDirtyAndAutoPush(noteId: String? = null, index: Boolean = false, blobs: Boolean = false) {
        if (noteId != null) dirtyNoteIds.add(noteId)
        if (index) dirtyIndex.set(true)
        if (blobs) dirtyBlobs.set(true)
        scheduleAutoPush()
    }

    /**
     * Notion-style fast debounced background push (~1.2s after last edit).
     * Uses [RenakoSyncEngine.pushIncremental] with ZERO remote listKeys round-trips.
     */
    private fun scheduleAutoPush() {
        val cfg = syncConfig
        val backend = cfg.buildBackend() ?: return
        if (!cfg.autoSyncEnabled) return

        if (cloudSyncStatus != CloudSyncStatus.SYNCING) {
            cloudSyncStatus = CloudSyncStatus.PENDING
        }

        autoPushJob?.cancel()
        autoPushJob = scope.launch(Dispatchers.IO) {
            delay(1200)
            flushPendingSave()
            val notesSnapshot = dirtyNoteIds.toSet()
            dirtyNoteIds.removeAll(notesSnapshot)
            val pushIdx = dirtyIndex.getAndSet(false)
            val pushBlob = dirtyBlobs.getAndSet(false)
            if (notesSnapshot.isEmpty() && !pushIdx && !pushBlob) {
                withContext(Dispatchers.Main) {
                    if (cloudSyncStatus == CloudSyncStatus.PENDING) {
                        cloudSyncStatus = CloudSyncStatus.SYNCED
                    }
                }
                return@launch
            }

            withContext(Dispatchers.Main) { cloudSyncStatus = CloudSyncStatus.SYNCING }
            val report = syncEngine.pushIncremental(backend, notesSnapshot, pushIdx, pushBlob)
            withContext(Dispatchers.Main) {
                if (report.isSuccess) {
                    consecutiveFailures = 0
                    lastSyncError = null
                    lastSyncedEpochMs = System.currentTimeMillis()
                    cloudSyncStatus = if (dirtyNoteIds.isNotEmpty() || dirtyIndex.get() || dirtyBlobs.get()) {
                        CloudSyncStatus.PENDING
                    } else {
                        CloudSyncStatus.SYNCED
                    }
                    statusBanner = "已自动同步 (${shortBackendLabel(syncConfig.type)})"
                } else {
                    // Restore dirty flags so offline edits are pushed automatically on reconnect
                    dirtyNoteIds.addAll(notesSnapshot)
                    if (pushIdx) dirtyIndex.set(true)
                    if (pushBlob) dirtyBlobs.set(true)
                    consecutiveFailures++
                    lastSyncError = report.errors.firstOrNull()
                    cloudSyncStatus = CloudSyncStatus.OFFLINE
                    statusBanner = "离线，修改已保存在本地 CRDT"
                }
            }
        }
    }

    /**
     * Starts or restarts the silent background CRDT pull/merge loop.
     * Adapts interval with exponential backoff when offline, and hot-merges remote edits silently.
     */
    private fun restartAutoSyncLoop() {
        autoSyncLoopJob?.cancel()
        val cfg = syncConfig
        val backend = cfg.buildBackend()
        if (backend == null || !cfg.autoSyncEnabled) {
            cloudSyncStatus = CloudSyncStatus.DISABLED
            return
        }

        cloudSyncStatus = CloudSyncStatus.SYNCED
        autoSyncLoopJob = scope.launch(Dispatchers.IO) {
            // Brief settle delay on startup so UI renders immediately
            delay(400)
            while (isActive) {
                performFullSyncInternal(backend, userInitiated = false)
                val baseMs = cfg.syncIntervalSeconds.coerceIn(3, 120) * 1000L
                val waitMs = if (consecutiveFailures == 0) {
                    baseMs
                } else {
                    (baseMs * (1L shl consecutiveFailures.coerceAtMost(3))).coerceAtMost(60_000L)
                }
                delay(waitMs)
            }
        }
    }

    fun refreshCasResources() {
        casResources = repository.cas.listAllRefs().sortedBy { it.fileName.lowercase() }
        casBlobCount = casResources.size
    }

    fun importCasResource() {
        scope.launch {
            val picked = PlatformBridge.pickFile("添加 CAS 资源", listOf("png", "jpg", "jpeg", "webp", "pdf", "csv", "txt")) ?: return@launch
            val ref = withContext(Dispatchers.IO) {
                repository.cas.put(picked.bytes, picked.fileName, picked.mimeType)
            }
            refreshCasResources()
            markDirtyAndAutoPush(blobs = true)
            notify("已添加资源", ref.fileName)
        }
    }

    fun renameCasResource(sha256: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) { repository.cas.rename(sha256, clean) }
            refreshCasResources()
            markDirtyAndAutoPush(blobs = true)
            notify("资源已重命名", clean)
        }
    }

    fun deleteCasResource(sha256: String) {
        scope.launch {
            withContext(Dispatchers.IO) { repository.cas.delete(sha256) }
            refreshCasResources()
            notify("已删除资源")
        }
    }

    fun insertCasResourceIntoCurrentNote(ref: renako.core.model.BlobRef) {
        val note = selectedNote ?: return
        when (note.meta.type) {
            NoteType.FOLIO -> {
                val isImg = ref.mimeType.startsWith("image/", ignoreCase = true)
                val snippet = if (isImg) "![${ref.fileName}](${ref.uri})" else "[${ref.fileName}](${ref.uri})"
                insertIntoActiveFolioAtCursor(snippet)
                notify("已插入到当前光标处", ref.fileName)
            }
            NoteType.CANVAS -> {
                if (ref.mimeType.equals("application/pdf", ignoreCase = true)) {
                    scope.launch {
                        val bytes = withContext(Dispatchers.IO) { repository.cas.getBytes(ref.sha256) } ?: return@launch
                        val pageCount = withContext(Dispatchers.IO) { PlatformBridge.getPdfPageCount(bytes) }.coerceAtLeast(1)
                        val existing = activeCanvasDoc
                        val baseY = (existing.renakoPdfPages.maxOfOrNull { it.y + it.height } ?: 20.0) + 32.0
                        val newPages = (0 until pageCount).map { idx ->
                            renako.core.canvas.PdfCanvasPage(
                                id = "pdf-${ref.sha256.take(8)}-$idx-${System.currentTimeMillis()}",
                                pdfBlobSha256 = ref.sha256,
                                fileName = ref.fileName,
                                pageIndex = idx,
                                totalPages = pageCount,
                                x = 40.0,
                                y = baseY + idx * 874.0,
                            )
                        }
                        updateCanvasDocument(existing.copy(renakoPdfPages = existing.renakoPdfPages + newPages))
                        notify("已插入 PDF 到当前绘板", "${ref.fileName} ($pageCount 页)")
                    }
                } else if (ref.mimeType.startsWith("image/", ignoreCase = true)) {
                    scope.launch {
                        val bytes = withContext(Dispatchers.IO) { repository.cas.getBytes(ref.sha256) } ?: return@launch
                        val bmp = withContext(Dispatchers.IO) { PlatformBridge.decodeImageBitmap(bytes) }
                        val maxSide = 380.0
                        val (w, h) = if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                            val scale = minOf(1.0, maxSide / maxOf(bmp.width, bmp.height).toDouble())
                            (bmp.width * scale).coerceAtLeast(64.0) to (bmp.height * scale).coerceAtLeast(64.0)
                        } else {
                            280.0 to 200.0
                        }
                        val existing = activeCanvasDoc
                        val offsetIdx = existing.elements.count { !it.isDeleted && it.type == "image" }
                        val imgEl = renako.core.canvas.ExcalidrawElement(
                            id = "img-${ref.sha256.take(8)}-${System.currentTimeMillis()}",
                            type = "image",
                            x = 80.0 + offsetIdx * 28.0,
                            y = 80.0 + offsetIdx * 28.0,
                            width = w,
                            height = h,
                            fileId = ref.sha256,
                            customData = mapOf("fileName" to ref.fileName),
                        )
                        updateCanvasDocument(existing.copy(elements = existing.elements + imgEl))
                        notify("已插入图片到当前绘板", ref.fileName)
                    }
                } else {
                    notify("绘板支持直接插入图片或 PDF 资源")
                }
            }
            NoteType.GRID -> notify("算表请通过「数据源」导入 CSV 文件")
        }
    }

    fun exportCurrentFolioPdf() {
        val note = selectedNote ?: return
        if (note.meta.type != NoteType.FOLIO) return
        val title = note.meta.title
        val md = activeFolioMarkdown
        scope.launch {
            val ok = PlatformBridge.exportFolioPdf(title, md, repository.cas)
            if (ok) notify("已导出 PDF", "$title.pdf") else notify("导出 PDF 失败")
        }
    }

    fun pasteClipboardImageIntoCas(): String? {
        val picked = PlatformBridge.readClipboardImage() ?: return null
        val ref = repository.cas.put(picked.bytes, picked.fileName, picked.mimeType)
        refreshCasResources()
        markDirtyAndAutoPush(blobs = true)
        notify("已粘贴图片到 CAS", ref.fileName)
        return ref.uri
    }

    fun summarizeCanvasAnnotationsToFolio() {
        val note = selectedNote ?: return
        if (note.meta.type != NoteType.CANVAS) return
        scope.launch {
            flushPendingSave()
            val summaryMd = withContext(Dispatchers.IO) {
                renako.core.crdt.VaultMaintenance.buildCanvasAnnotationSummaryMarkdown(note.meta.title, repository, note.meta.id)
            }
            val created = withContext(Dispatchers.IO) {
                val m = repository.createNote(NoteType.FOLIO, "${note.meta.title} 批注摘要", note.meta.folder)
                repository.updateFolioContent(m.id, summaryMd)
                m
            }
            reloadNotes()
            selectNote(created.id)
            markDirtyAndAutoPush(noteId = created.id, index = true)
            notify("已生成批注摘要笔记", created.title)
        }
    }

    fun updateGridDocumentFull(next: GridDocument) {
        updateGridDocument(next)
    }

    fun exportVaultZip() {
        scope.launch {
            flushPendingSave()
            val zipBytes = withContext(Dispatchers.IO) {
                renako.core.crdt.VaultMaintenance.exportVaultZipBytes(repository)
            }
            val ok = PlatformBridge.exportBinaryFile("Renako_Vault_${System.currentTimeMillis() / 1000}.zip", zipBytes)
            if (ok) notify("已导出整库 ZIP") else notify("导出整库 ZIP 失败")
        }
    }

    fun purgeOrphanCasResources() {
        scope.launch {
            val backend = syncConfig.buildBackend()
            val count = withContext(Dispatchers.IO) {
                renako.core.crdt.VaultMaintenance.purgeOrphanCasBlobs(repository, backend)
            }
            refreshCasResources()
            notify("CAS 清理完成", if (count > 0) "已清理 $count 个未引用资源" else "没有未引用的孤儿资源")
        }
    }

    fun resetLocalAppData() {
        scope.launch {
            autoPushJob?.cancel()
            autoSyncLoopJob?.cancel()
            pendingSaveJob?.cancel()
            pendingSaveAction = null
            dirtyNoteIds.clear()
            dirtyIndex.set(false)
            dirtyBlobs.set(false)

            withContext(Dispatchers.IO) {
                mcpServer.stop()
                repository.resetAllLocalData()
                repository.seedDemoNotesIfEmpty()
            }

            // Reset all in-memory UI & sync preferences to clean defaults
            val defaults = UiPrefs()
            darkMode = defaults.darkMode
            liquidGlassEnabled = defaults.liquidGlassEnabled
            scrollEdgeBlurEnabled = defaults.scrollEdgeBlurEnabled
            showExplorer = defaults.showExplorer
            showInspector = defaults.showInspector
            accentColorMode = defaults.accentColorMode
            customAccentHex = defaults.customAccentHex
            paletteStyleName = defaults.paletteStyleName
            pureBlackDark = defaults.pureBlackDark
            uiFont = defaults.uiFont
            contentFont = defaults.contentFont
            mcpEnabled = false
            mcpPort = defaults.mcpPort
            mcpRunning = false
            mcpEndpointUrl = null
            mcpError = null

            syncConfig = SyncConfig()
            cloudSyncStatus = CloudSyncStatus.DISABLED
            lastSyncedEpochMs = null
            lastSyncError = null
            consecutiveFailures = 0

            activeFolder = ""
            searchQuery = ""
            filterType = null
            openTabIds = emptyList()
            selectedNoteId = null
            notes = repository.listNotes()
            folders = repository.listFolders()
            expandedFolders = folders.toSet()
            refreshCasResources()
            val initial = notes.firstOrNull { it.meta.type == NoteType.FOLIO } ?: notes.firstOrNull()
            selectNote(initial?.meta?.id)
            showSettingsDialog = false
            notify("已清空本地数据并重置应用")
        }
    }

    fun openHistoryForCurrentNote() {
        val id = selectedNoteId ?: return
        scope.launch {
            flushPendingSave()
            withContext(Dispatchers.IO) { repository.recordHistorySnapshot(id, minIntervalMs = 0L) }
            noteHistorySnapshots = withContext(Dispatchers.IO) { repository.listHistorySnapshots(id) }
            showHistoryDialog = true
        }
    }

    fun restoreNoteHistory(snapshotId: String) {
        val id = selectedNoteId ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { repository.restoreHistorySnapshot(id, snapshotId) }
            if (ok) {
                reloadNotes()
                selectNote(id)
                markDirtyAndAutoPush(noteId = id, index = true)
                showHistoryDialog = false
                notify("已恢复历史版本")
            }
        }
    }

    fun findBacklinksFor(targetNoteId: String?, title: String): List<Pair<NoteSummary, String>> {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return emptyList()
        val wikiRegex = Regex("""!?\[\[([^\]|#]+)(?:#[^\]|]*)?(?:\|[^\]]*)?\]\]""")
        return notes.mapNotNull { n ->
            if (n.meta.id == targetNoteId) return@mapNotNull null
            if (n.meta.type != NoteType.FOLIO) return@mapNotNull null
            val md = if (n.meta.id == selectedNoteId) activeFolioMarkdown else repository.readFolioContent(n.meta.id)
            val match = wikiRegex.findAll(md).firstOrNull { m ->
                m.groupValues[1].trim().equals(cleanTitle, ignoreCase = true)
            } ?: return@mapNotNull null
            val idx = match.range.first
            val lineStart = md.lastIndexOf('\n', idx).let { if (it == -1) 0 else it + 1 }
            val lineEnd = md.indexOf('\n', idx).let { if (it == -1) md.length else it }
            n to md.substring(lineStart, lineEnd).trim().take(100)
        }
    }

    private suspend fun performFullSyncInternal(
        backend: RemoteStorageBackend,
        userInitiated: Boolean,
    ) {
        flushPendingSave()
        withContext(Dispatchers.Main) {
            cloudSyncStatus = CloudSyncStatus.SYNCING
            if (userInitiated) statusBanner = "正在同步 (${shortBackendLabel(syncConfig.type)})…"
        }

        val report = syncEngine.sync(backend)

        withContext(Dispatchers.Main) {
            if (report.isSuccess) {
                consecutiveFailures = 0
                lastSyncError = null
                lastSyncedEpochMs = System.currentTimeMillis()
                dirtyNoteIds.clear()
                dirtyIndex.set(false)
                dirtyBlobs.set(false)
                cloudSyncStatus = CloudSyncStatus.SYNCED
                applyRemoteChangesSilently(report)
                val backendLabel = shortBackendLabel(syncConfig.type)
                statusBanner = if (report.hasRemoteChanges) {
                    "已同步云端更新 ($backendLabel)"
                } else {
                    "已同步 ($backendLabel)"
                }
                if (userInitiated) {
                    notify(
                        "同步完成",
                        "合并 ${report.mergedDocs} / 上传 ${report.uploadedDocs} / 资源 ↓${report.downloadedBlobs} ↑${report.uploadedBlobs}",
                    )
                }
            } else {
                consecutiveFailures++
                lastSyncError = report.errors.firstOrNull()
                cloudSyncStatus = CloudSyncStatus.OFFLINE
                statusBanner = "离线，修改已保存在本地 CRDT"
                if (userInitiated) {
                    notify("同步出错", report.errors.firstOrNull())
                }
            }
        }
    }

    /**
     * Hot-merges remote Automerge CRDT updates into the active UI state without flickering
     * or disturbing the user if nothing actually changed.
     */
    private fun applyRemoteChangesSilently(report: SyncReport) {
        if (!report.hasRemoteChanges) return
        notes = repository.listNotes()
        casResources = repository.cas.listAllRefs().sortedBy { it.fileName.lowercase() }
        casBlobCount = casResources.size
        val validIds = notes.map { it.meta.id }.toSet()
        openTabIds = openTabIds.filter { it in validIds }
        if (selectedNoteId !in validIds) {
            selectedNoteId = openTabIds.lastOrNull() ?: notes.firstOrNull()?.meta?.id
            loadActiveNoteContent()
            return
        }
        val activeId = selectedNoteId ?: return
        if (activeId in report.mergedNoteIds || report.indexChanged || report.downloadedBlobs > 0) {
            val note = selectedNote ?: return
            when (note.meta.type) {
                NoteType.FOLIO -> {
                    val merged = repository.readFolioContent(activeId)
                    if (merged != activeFolioMarkdown) activeFolioMarkdown = merged
                }
                NoteType.CANVAS -> {
                    val merged = repository.readCanvasDocument(activeId)
                    if (merged != activeCanvasDoc) activeCanvasDoc = merged
                }
                NoteType.GRID -> {
                    val merged = repository.readGridDocument(activeId)
                    if (merged != activeGridDoc) activeGridDoc = merged
                }
            }
        }
    }

    fun reloadNotes() {
        notes = repository.listNotes()
        folders = repository.listFolders()
        casBlobCount = repository.cas.listHashes().size
        val validIds = notes.map { it.meta.id }.toSet()
        openTabIds = openTabIds.filter { it in validIds }
        if (selectedNoteId !in validIds) {
            selectedNoteId = openTabIds.lastOrNull() ?: notes.firstOrNull()?.meta?.id
        }
        val cur = selectedNoteId
        if (cur != null && cur !in openTabIds) {
            openTabIds = openTabIds + cur
        }
        loadActiveNoteContent()
    }

    fun selectNote(noteId: String?) {
        if (noteId == selectedNoteId && (noteId == null || noteId in openTabIds)) return
        flushPendingSave()
        selectedNoteId = noteId
        if (noteId != null && noteId !in openTabIds) {
            openTabIds = openTabIds + noteId
        }
        loadActiveNoteContent()
        backlinkVersion++
    }

    fun closeTab(noteId: String) {
        flushPendingSave()
        val idx = openTabIds.indexOf(noteId)
        if (idx == -1) return
        closedTabStack.remove(noteId)
        closedTabStack.addLast(noteId)
        if (closedTabStack.size > 30) closedTabStack.removeFirst()
        openTabIds = openTabIds.filterNot { it == noteId }
        if (selectedNoteId == noteId) {
            selectedNoteId = openTabIds.getOrNull((idx - 1).coerceAtLeast(0))
            loadActiveNoteContent()
        }
    }

    fun closeCurrentTab() {
        selectedNoteId?.let { closeTab(it) }
    }

    fun reopenLastClosedTab(): Boolean {
        val validIds = notes.map { it.meta.id }.toSet()
        while (closedTabStack.isNotEmpty()) {
            val candidate = closedTabStack.removeLast()
            if (candidate in validIds && candidate !in openTabIds) {
                selectNote(candidate)
                return true
            }
        }
        return false
    }

    fun selectNextTab() {
        if (openTabIds.size < 2) return
        val idx = openTabIds.indexOf(selectedNoteId)
        val nextIdx = if (idx == -1) 0 else (idx + 1) % openTabIds.size
        selectNote(openTabIds[nextIdx])
    }

    fun selectPrevTab() {
        if (openTabIds.size < 2) return
        val idx = openTabIds.indexOf(selectedNoteId)
        val prevIdx = if (idx <= 0) openTabIds.lastIndex else idx - 1
        selectNote(openTabIds[prevIdx])
    }

    fun selectTabAt(index: Int) {
        val target = openTabIds.getOrNull(index) ?: return
        selectNote(target)
    }

    private fun loadActiveNoteContent() {
        val note = selectedNote ?: return
        when (note.meta.type) {
            NoteType.FOLIO -> {
                val content = repository.readFolioContent(note.meta.id)
                activeFolioMarkdown = content
                activeFolioSelection = TextRange(content.length)
            }
            NoteType.CANVAS -> activeCanvasDoc = repository.readCanvasDocument(note.meta.id)
            NoteType.GRID -> activeGridDoc = repository.readGridDocument(note.meta.id)
        }
    }

    fun createNote(type: NoteType, title: String, folder: String = "") {
        flushPendingSave()
        val cleanFolder = repository.normalizeFolderPath(folder)
        val meta = repository.createNote(type, title, cleanFolder)
        if (cleanFolder.isNotEmpty()) expandPathWithAncestors(cleanFolder)
        reloadNotes()
        selectNote(meta.id)
        markDirtyAndAutoPush(noteId = meta.id, index = true)
        notify("已新建${type.zhName}", meta.title)
    }

    fun renameNote(noteId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        notes = notes.map {
            if (it.meta.id == noteId) it.copy(meta = it.meta.copy(title = clean)) else it
        }
        scope.launch(Dispatchers.IO) {
            repository.renameNote(noteId, clean)
            markDirtyAndAutoPush(index = true)
        }
    }

    fun togglePin(noteId: String) {
        flushPendingSave()
        repository.togglePin(noteId)
        reloadNotes()
        markDirtyAndAutoPush(index = true)
    }

    fun deleteNote(noteId: String) {
        flushPendingSave()
        repository.deleteNote(noteId)
        openTabIds = openTabIds.filterNot { it == noteId }
        if (selectedNoteId == noteId) {
            selectedNoteId = openTabIds.lastOrNull()
        }
        reloadNotes()
        markDirtyAndAutoPush(index = true)
        notify("已移至回收站")
    }

    fun updateFolioSelection(range: TextRange) {
        val len = activeFolioMarkdown.length
        activeFolioSelection = TextRange(range.start.coerceIn(0, len), range.end.coerceIn(0, len))
    }

    fun insertIntoActiveFolioAtCursor(snippet: String) {
        val md = activeFolioMarkdown
        val sMin = minOf(activeFolioSelection.start, activeFolioSelection.end).coerceIn(0, md.length)
        val sMax = maxOf(activeFolioSelection.start, activeFolioSelection.end).coerceIn(0, md.length)
        val updated = md.substring(0, sMin) + snippet + md.substring(sMax)
        val nextPos = (sMin + snippet.length).coerceIn(0, updated.length)
        activeFolioSelection = TextRange(nextPos)
        folioSelectionSyncToken++
        updateFolioMarkdown(updated)
    }

    fun updateFolioMarkdown(markdown: String) {
        activeFolioMarkdown = markdown
        val id = selectedNoteId ?: return
        // Do NOT recreate `notes` list on every keystroke (prevents full Sidebar recomposition!)
        scheduleAsyncSave(noteId = id) {
            repository.updateFolioContent(id, markdown)
            repository.recordHistorySnapshot(id)
        }
    }

    fun updateCanvasDocument(doc: ExcalidrawDocument) {
        activeCanvasDoc = doc
        val id = selectedNoteId ?: return
        scheduleAsyncSave(noteId = id) {
            repository.updateCanvasDocument(id, doc)
            repository.recordHistorySnapshot(id)
        }
    }

    fun updateGridCell(address: String, rawValue: String) {
        val id = selectedNoteId ?: return
        val key = address.uppercase()
        val newCells = activeGridDoc.cells.toMutableMap()
        if (rawValue.isEmpty()) newCells.remove(key) else newCells[key] = rawValue
        val updated = activeGridDoc.copy(cells = newCells)
        activeGridDoc = updated
        scheduleAsyncSave(noteId = id) {
            repository.updateGridDocument(id, updated)
        }
    }

    fun updateGridSize(rows: Int, cols: Int) {
        val id = selectedNoteId ?: return
        val updated = activeGridDoc.copy(rowCount = rows, colCount = cols)
        activeGridDoc = updated
        scheduleAsyncSave(noteId = id) {
            repository.updateGridDocument(id, updated)
        }
    }

    fun updateGridDocument(updated: GridDocument) {
        val id = selectedNoteId ?: return
        activeGridDoc = updated
        scheduleAsyncSave(noteId = id) {
            repository.updateGridDocument(id, updated)
        }
    }

    fun importCsvIntoGrid() {
        val id = selectedNoteId ?: return
        scope.launch {
            val picked = PlatformBridge.pickFile("导入 CSV 数据源", listOf("csv", "tsv", "txt"))
                ?: return@launch
            val parsed = withContext(Dispatchers.Default) {
                GridCodec.importCsv(picked.bytes.decodeToString())
            }
            val ds = GridDataSource(
                id = "ds-${UUID.randomUUID().toString().take(8)}",
                name = picked.fileName,
                kind = GridDataSourceKind.CSV_FILE,
                sourceRef = picked.fileName,
                lastRefreshedAt = System.currentTimeMillis(),
            )
            val mergedCells = activeGridDoc.cells + parsed.cells
            val updated = activeGridDoc.copy(
                rowCount = maxOf(activeGridDoc.rowCount, parsed.rowCount),
                colCount = maxOf(activeGridDoc.colCount, parsed.colCount),
                cells = mergedCells,
                dataSources = activeGridDoc.dataSources + ds,
            )
            updateGridDocument(updated)
            notify("已导入 CSV 数据源", "${picked.fileName} (${parsed.cells.size} 格)")
        }
    }

    fun addUrlDataSourceToGrid(name: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                GridCodec.fetchUrlDataSource(cleanUrl)
            }
            res.fold(
                onSuccess = { parsed ->
                    val ds = GridDataSource(
                        id = "ds-${UUID.randomUUID().toString().take(8)}",
                        name = name.ifBlank { cleanUrl.substringAfterLast('/').ifBlank { "URL 数据源" } },
                        kind = GridDataSourceKind.HTTP_URL,
                        sourceRef = cleanUrl,
                        lastRefreshedAt = System.currentTimeMillis(),
                    )
                    val updated = activeGridDoc.copy(
                        rowCount = maxOf(activeGridDoc.rowCount, parsed.rowCount),
                        colCount = maxOf(activeGridDoc.colCount, parsed.colCount),
                        cells = activeGridDoc.cells + parsed.cells,
                        dataSources = activeGridDoc.dataSources + ds,
                    )
                    updateGridDocument(updated)
                    notify("数据源加载成功", "${ds.name} (${parsed.cells.size} 格)")
                },
                onFailure = { err ->
                    notify("数据源加载失败", err.message)
                },
            )
        }
    }

    fun refreshGridDataSource(ds: GridDataSource) {
        if (ds.kind != GridDataSourceKind.HTTP_URL) return
        scope.launch {
            val res = withContext(Dispatchers.IO) { GridCodec.fetchUrlDataSource(ds.sourceRef) }
            res.fold(
                onSuccess = { parsed ->
                    val updatedSources = activeGridDoc.dataSources.map {
                        if (it.id == ds.id) it.copy(lastRefreshedAt = System.currentTimeMillis()) else it
                    }
                    val updated = activeGridDoc.copy(
                        rowCount = maxOf(activeGridDoc.rowCount, parsed.rowCount),
                        colCount = maxOf(activeGridDoc.colCount, parsed.colCount),
                        cells = activeGridDoc.cells + parsed.cells,
                        dataSources = updatedSources,
                    )
                    updateGridDocument(updated)
                    notify("已刷新数据源", ds.name)
                },
                onFailure = { err -> notify("刷新失败", err.message) },
            )
        }
    }

    fun removeGridDataSource(dsId: String) {
        updateGridDocument(activeGridDoc.copy(dataSources = activeGridDoc.dataSources.filterNot { it.id == dsId }))
    }

    fun navigateByWikilink(rawTarget: String) {
        val withoutAlias = rawTarget.substringBefore("|").trim()
        val heading = if ('#' in withoutAlias) withoutAlias.substringAfter("#").trim() else null
        val targetTitle = withoutAlias.substringBefore("#").trim()
        if (targetTitle.isEmpty()) return

        val target = notes.firstOrNull { it.meta.title.equals(targetTitle, ignoreCase = true) }
            ?: notes.firstOrNull {
                val full = if (it.meta.folder.isBlank()) it.meta.title else "${it.meta.folder}/${it.meta.title}"
                full.equals(targetTitle, ignoreCase = true)
            }
        if (target != null) {
            selectNote(target.meta.id)
            if (!heading.isNullOrBlank() && target.meta.type == NoteType.FOLIO) {
                val meta = renako.core.folio.ObsidianMarkdownParser.extractMetadata(activeFolioMarkdown)
                meta.toc.firstOrNull { it.text.equals(heading, ignoreCase = true) }?.let { h ->
                    jumpToHeadingLine(h.lineIndex)
                }
            }
        } else {
            createNote(NoteType.FOLIO, targetTitle, activeFolder)
        }
    }

    fun importImageIntoFolio() {
        val id = selectedNoteId ?: return
        scope.launch {
            val picked = PlatformBridge.pickFile("插入图片（SHA-256 内容寻址）", listOf("png", "jpg", "jpeg", "webp", "gif"))
                ?: return@launch
            val ref = withContext(Dispatchers.IO) {
                repository.cas.put(picked.bytes, picked.fileName, picked.mimeType)
            }
            casBlobCount = repository.cas.listHashes().size
            insertIntoActiveFolioAtCursor("![${ref.fileName}](${ref.uri})")
            markDirtyAndAutoPush(noteId = id, blobs = true)
            notify("图片已存入 CAS 并插入光标处", "SHA-256: ${ref.sha256.take(12)}…")
        }
    }

    fun importPdfIntoCanvas() {
        val id = selectedNoteId ?: return
        scope.launch {
            val picked = PlatformBridge.pickFile("插入 PDF 并批注（SHA-256 内容寻址）", listOf("pdf"))
                ?: return@launch
            val (ref, pageCount) = withContext(Dispatchers.IO) {
                val blobRef = repository.cas.put(picked.bytes, picked.fileName, "application/pdf")
                val count = PlatformBridge.getPdfPageCount(picked.bytes).coerceAtLeast(1)
                blobRef to count
            }
            val startY = (activeCanvasDoc.renakoPdfPages.maxOfOrNull { it.y + it.height + 36.0 } ?: 40.0)
            val pagesToAdd = (0 until minOf(pageCount, 20)).map { idx ->
                PdfCanvasPage(
                    id = "pdf-${UUID.randomUUID().toString().take(8)}-p$idx",
                    pdfBlobSha256 = ref.sha256,
                    fileName = ref.fileName,
                    pageIndex = idx,
                    totalPages = pageCount,
                    x = 40.0,
                    y = startY + idx * (842.0 + 32.0),
                    width = 595.0,
                    height = 842.0,
                )
            }
            updateCanvasDocument(activeCanvasDoc.copy(renakoPdfPages = activeCanvasDoc.renakoPdfPages + pagesToAdd))
            casBlobCount = repository.cas.listHashes().size
            markDirtyAndAutoPush(noteId = id, blobs = true)
            notify("已插入 PDF 批注", "${ref.fileName}（$pageCount 页）")
        }
    }

    fun importExcalidrawIntoCanvas() {
        if (selectedNoteId == null) return
        scope.launch {
            val picked = PlatformBridge.pickFile("导入 Excalidraw 文件", listOf("excalidraw", "json"))
                ?: return@launch
            val parsed = runCatching { ExcalidrawCodec.decode(picked.bytes.decodeToString()) }.getOrNull()
            if (parsed != null) {
                updateCanvasDocument(parsed)
                notify("已导入 Excalidraw", "${picked.fileName}（${parsed.elements.size} 个图形）")
            } else {
                notify("导入失败", "无法解析 ${picked.fileName}")
            }
        }
    }

    fun exportNote(noteId: String? = selectedNoteId) {
        val id = noteId ?: return
        val meta = notes.firstOrNull { it.meta.id == id }?.meta ?: return
        flushPendingSave()
        scope.launch {
            val (fileName, content) = withContext(Dispatchers.IO) {
                when (meta.type) {
                    NoteType.FOLIO -> "${meta.title}.md" to repository.readFolioContent(id)
                    NoteType.CANVAS -> "${meta.title}.excalidraw" to ExcalidrawCodec.encode(repository.readCanvasDocument(id))
                    NoteType.GRID -> "${meta.title}.csv" to GridCodec.exportCsv(repository.readGridDocument(id), evaluateFormulas = true)
                }
            }
            val ok = PlatformBridge.exportTextFile(fileName, content)
            if (ok) notify("导出成功", fileName)
        }
    }

    fun saveSyncConfig(config: SyncConfig) {
        syncConfig = config
        consecutiveFailures = 0
        scope.launch(Dispatchers.IO) {
            syncEngine.saveConfig(config)
        }
        restartAutoSyncLoop()
    }

    fun syncNow() {
        val backend = syncConfig.buildBackend()
        if (backend == null) {
            showSyncDialog = true
            notify("请先配置同步后端", "支持 S3 / WebDAV / 本地目录")
            return
        }
        if (isSyncing) return
        scope.launch(Dispatchers.IO) {
            performFullSyncInternal(backend, userInitiated = true)
        }
    }
}
