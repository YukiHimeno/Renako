package renako.core.crdt

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.automerge.AmValue
import org.automerge.Document
import org.automerge.ObjectId
import org.automerge.ObjectType
import renako.core.canvas.ExcalidrawAppState
import renako.core.canvas.ExcalidrawCodec
import renako.core.canvas.ExcalidrawDocument
import renako.core.canvas.ExcalidrawElement
import renako.core.canvas.PdfCanvasPage
import renako.core.cas.ContentAddressedStore
import renako.core.folio.ObsidianMarkdownParser
import renako.core.grid.GridCodec
import renako.core.grid.GridDocument
import renako.core.model.NoteMeta
import renako.core.model.NoteSummary
import renako.core.model.NoteType
import java.io.File
import java.util.UUID

/**
 * Local-first Automerge CRDT repository for Renako.
 *
 * Storage layout under [vaultDir]:
 *   crdt/index.am                — Automerge doc indexing NoteMeta by noteId
 *   crdt/notes/<noteId>.am       — Per-note Automerge CRDT doc (Folio Text / Canvas Map / Grid Map)
 *   blobs/sha256/<aa>/<bb>/<h>   — ContentAddressedStore for PDFs, images, and attachments (NEVER in CRDT!)
 */
class AutomergeVaultRepository(
    val vaultDir: File,
) {
    val cas: ContentAddressedStore = ContentAddressedStore(vaultDir)

    private val crdtDir = File(vaultDir, "crdt")
    private val notesDir = File(crdtDir, "notes")
    private val indexFile = File(crdtDir, "index.am")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    init {
        notesDir.mkdirs()
        ensureIndexInitialized()
    }

    private fun ensureIndexInitialized() = synchronized(lock) {
        if (!indexFile.exists()) {
            crdtDir.mkdirs()
            val doc = Document()
            try {
                writeAtomic(indexFile, doc.save())
            } finally {
                doc.free()
            }
        }
    }

    /**
     * Permanently deletes ALL local vault data (CRDT notes, index, CAS blobs, history, configs, prefs)
     * and re-initializes a fresh empty Automerge vault directory.
     */
    fun resetAllLocalData() = synchronized(lock) {
        vaultDir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
        notesDir.mkdirs()
        ensureIndexInitialized()
    }

    fun seedDemoNotesIfEmpty() {
        if (listNotes().isNotEmpty()) return
        val folio = createNote(NoteType.FOLIO, "欢迎使用 Renako 笺纸")
        updateFolioContent(
            folio.id,
            """
            # 欢迎使用 Renako 笺纸 (Folio)

            Renako 是一款全平台、本地优先的 CRDT 记笔记软件，支持 **Windows**、**Linux** 与 **Android**。

            > [!TIP] 多端无冲突同步
            > 所有笔记均通过 **Automerge CRDT** 进行字符级与单元格级合并；而 PDF、图片等资源文件绝不塞入 CRDT，而是通过 **SHA-256 内容寻址** 独立存储与同步。

            ## 核心笔记类型

            | 类型 | 扩展名 | 特性 |
            | --- | --- | --- |
            | 笺纸 (Folio) | .md | 流式编辑, LaTeX, Mermaid |
            | 绘板 (Canvas) | .excalidraw | 手绘白板, 插入批注 PDF |
            | 算表 (Grid) | .grid | 25+ Excel 公式实时求值 |

            - [x] **笺纸 (Folio)**：Obsidian 风格 `.md` 所见即所得，支持 `[[双向链接]]` 与 `#标签`
            - [x] **绘板 (Canvas)**：Excalidraw 格式无限画板，支持插入并批注 PDF 页面
            - [x] **算表 (Grid)**：Excel 风格电子表格，内置公式引擎

            试试点击下方双向链接或任务复选框：[[项目预算表]] #renako #welcome

            ```kotlin
            // Automerge CRDT + SHA-256 CAS
            val blobRef = vault.cas.put(pdfBytes, "paper.pdf", "application/pdf")
            ```

            ## LaTeX 数学公式

            $$\int_{-\infty}^{\infty} e^{-x^2}\,dx = \sqrt{\pi}$$

            ## Mermaid 架构图

            ```mermaid
            flowchart LR
              A[笺纸 / 绘板 / 算表] --> B(Automerge CRDT)
              B --> C{S3 / WebDAV}
            ```

            ## 交互式函数图像

            ```graph
            title: 三角函数与二次曲线
            bounds: [-8, 5, 8, -5]
            elements:
              - {type: slider, def: [[1, 3], [5, 3], [0.5, 2, 4]], att: {name: "a"}}
              - {type: functiongraph, def: ["f:a * Math.sin(x)"], att: {name: "a*sin(x)"}}
              - {type: functiongraph, def: ["f:0.15 * x^2 - 2"], att: {name: "0.15x^2 - 2"}}
            ```
            """.trimIndent(),
        )

        val canvas = createNote(NoteType.CANVAS, "架构草图与 PDF 批注")
        updateCanvasDocument(
            canvas.id,
            ExcalidrawDocument(
                elements = listOf(
                    ExcalidrawElement(
                        id = "demo-rect-1",
                        type = "rectangle",
                        x = 80.0,
                        y = 80.0,
                        width = 220.0,
                        height = 100.0,
                        strokeColor = "#2563eb",
                        backgroundColor = "#dbeafe",
                        strokeWidth = 2.5,
                    ),
                    ExcalidrawElement(
                        id = "demo-text-1",
                        type = "text",
                        x = 115.0,
                        y = 118.0,
                        width = 160.0,
                        height = 28.0,
                        strokeColor = "#1e3a8a",
                        text = "Automerge CRDT",
                        fontSize = 18.0,
                    ),
                    ExcalidrawElement(
                        id = "demo-arrow-1",
                        type = "arrow",
                        x = 300.0,
                        y = 130.0,
                        width = 110.0,
                        height = 0.0,
                        strokeColor = "#475569",
                        strokeWidth = 2.5,
                        points = listOf(listOf(0.0, 0.0), listOf(110.0, 0.0)),
                    ),
                    ExcalidrawElement(
                        id = "demo-rect-2",
                        type = "ellipse",
                        x = 420.0,
                        y = 80.0,
                        width = 210.0,
                        height = 100.0,
                        strokeColor = "#059669",
                        backgroundColor = "#d1fae5",
                        strokeWidth = 2.5,
                    ),
                    ExcalidrawElement(
                        id = "demo-text-2",
                        type = "text",
                        x = 455.0,
                        y = 118.0,
                        width = 150.0,
                        height = 28.0,
                        strokeColor = "#065f46",
                        text = "SHA-256 CAS",
                        fontSize = 18.0,
                    ),
                ),
            ),
        )

        val grid = createNote(NoteType.GRID, "项目预算表")
        updateGridDocument(
            grid.id,
            GridDocument(
                rowCount = 24,
                colCount = 8,
                cells = mapOf(
                    "A1" to "项目",
                    "B1" to "单价",
                    "C1" to "数量",
                    "D1" to "小计",
                    "A2" to "云端对象存储 (R2/S3)",
                    "B2" to "15",
                    "C2" to "12",
                    "D2" to "=B2*C2",
                    "A3" to "域名续费",
                    "B3" to "88",
                    "C3" to "1",
                    "D3" to "=B3*C3",
                    "A4" to "测试设备配件",
                    "B4" to "129.5",
                    "C4" to "2",
                    "D4" to "=B4*C4",
                    "A6" to "合计",
                    "D6" to "=SUM(D2:D4)",
                    "A7" to "平均值",
                    "D7" to "=ROUND(AVERAGE(D2:D4), 2)",
                    "A8" to "预算状态",
                    "D8" to "=IF(D6<=600, \"预算内\", \"超支\")",
                ),
            ),
        )
    }

    fun listNotes(includeDeleted: Boolean = false): List<NoteSummary> = synchronized(lock) {
        loadDoc(indexFile).useDoc { doc ->
            val entries = doc.mapEntries(ObjectId.ROOT).orElse(emptyArray())
            entries.mapNotNull { entry ->
                if (!entry.key.startsWith(INDEX_NOTE_PREFIX)) return@mapNotNull null
                val raw = (entry.value as? AmValue.Str)?.value ?: return@mapNotNull null
                runCatching { json.decodeFromString<NoteMeta>(raw) }.getOrNull()
            }
                .filter { includeDeleted || !it.deleted }
                .sortedWith(compareByDescending<NoteMeta> { it.pinned }.thenByDescending { it.updatedAt })
                .map { meta ->
                    val preview = when (meta.type) {
                        NoteType.FOLIO -> ObsidianMarkdownParser.previewText(readFolioContent(meta.id))
                        NoteType.CANVAS -> {
                            val c = readCanvasDocument(meta.id)
                            "${c.elements.count { !it.isDeleted }} 个图形, ${c.renakoPdfPages.size} 页 PDF"
                        }
                        NoteType.GRID -> {
                            val g = readGridDocument(meta.id)
                            "${g.cells.size} 个非空单元格"
                        }
                    }
                    NoteSummary(meta, preview)
                }
        }
    }

    fun getNoteMeta(noteId: String): NoteMeta? = synchronized(lock) {
        loadDoc(indexFile).useDoc { doc ->
            val raw = doc.getString(ObjectId.ROOT, "$INDEX_NOTE_PREFIX$noteId") ?: return@useDoc null
            runCatching { json.decodeFromString<NoteMeta>(raw) }.getOrNull()
        }
    }

    fun createNote(type: NoteType, title: String, folder: String = ""): NoteMeta = synchronized(lock) {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val meta = NoteMeta(
            id = id,
            title = title.ifBlank { "未命名${type.zhName}" },
            type = type,
            folder = folder,
            createdAt = now,
            updatedAt = now,
        )

        // Create per-note Automerge document
        val noteDoc = Document()
        try {
            noteDoc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "id", id)
                tx.set(ObjectId.ROOT, "type", type.name)
                tx.set(ObjectId.ROOT, "title", meta.title)
                tx.set(ObjectId.ROOT, "updatedAt", now.toDouble())
                when (type) {
                    NoteType.FOLIO -> {
                        tx.set(ObjectId.ROOT, "content", ObjectType.TEXT)
                    }
                    NoteType.CANVAS -> {
                        tx.set(ObjectId.ROOT, "appState", ExcalidrawCodec.json.encodeToString(ExcalidrawAppState()))
                        tx.set(ObjectId.ROOT, "elements", ObjectType.MAP)
                        tx.set(ObjectId.ROOT, "pdfPages", ObjectType.MAP)
                    }
                    NoteType.GRID -> {
                        tx.set(ObjectId.ROOT, "rowCount", 30)
                        tx.set(ObjectId.ROOT, "colCount", 12)
                        tx.set(ObjectId.ROOT, "cells", ObjectType.MAP)
                    }
                }
                tx.commit()
            }
            writeAtomic(noteFile(id), noteDoc.save())
        } finally {
            noteDoc.free()
        }

        upsertIndexMeta(meta)
        meta
    }

    fun renameNote(noteId: String, newTitle: String): NoteMeta? = synchronized(lock) {
        val existing = getNoteMeta(noteId) ?: return null
        val updated = existing.copy(title = newTitle.ifBlank { existing.title }, updatedAt = System.currentTimeMillis())
        upsertIndexMeta(updated)
        val file = noteFile(noteId)
        if (file.exists()) {
            loadDoc(file).useDoc { doc ->
                doc.startTransaction().use { tx ->
                    tx.set(ObjectId.ROOT, "title", updated.title)
                    tx.set(ObjectId.ROOT, "updatedAt", updated.updatedAt.toDouble())
                    tx.commit()
                }
                writeAtomic(file, doc.save())
            }
        }
        updated
    }

    fun togglePin(noteId: String): NoteMeta? = synchronized(lock) {
        val existing = getNoteMeta(noteId) ?: return null
        val updated = existing.copy(pinned = !existing.pinned, updatedAt = System.currentTimeMillis())
        upsertIndexMeta(updated)
        updated
    }

    fun normalizeFolderPath(raw: String): String =
        raw.replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("/")

    private fun ancestorPaths(path: String): List<String> {
        val clean = normalizeFolderPath(path)
        if (clean.isEmpty()) return emptyList()
        val parts = clean.split('/')
        return (1..parts.size).map { parts.take(it).joinToString("/") }
    }

    fun moveNoteToFolder(noteId: String, folder: String): NoteMeta? = synchronized(lock) {
        val existing = getNoteMeta(noteId) ?: return null
        val cleanFolder = normalizeFolderPath(folder)
        if (cleanFolder.isNotEmpty()) createFolder(cleanFolder)
        val updated = existing.copy(folder = cleanFolder, updatedAt = System.currentTimeMillis())
        upsertIndexMeta(updated)
        updated
    }

    fun listFolders(): List<String> = synchronized(lock) {
        ensureIndexInitialized()
        val set = linkedSetOf<String>()
        loadDoc(indexFile).useDoc { doc ->
            val entries = doc.mapEntries(ObjectId.ROOT).orElse(emptyArray())
            for (entry in entries) {
                when {
                    entry.key.startsWith(INDEX_FOLDER_PREFIX) -> {
                        val active = (entry.value as? AmValue.Str)?.value
                        if (active == "1") {
                            val name = normalizeFolderPath(entry.key.removePrefix(INDEX_FOLDER_PREFIX))
                            if (name.isNotEmpty()) set.addAll(ancestorPaths(name))
                        }
                    }
                    entry.key.startsWith(INDEX_NOTE_PREFIX) -> {
                        val raw = (entry.value as? AmValue.Str)?.value ?: continue
                        val meta = runCatching { json.decodeFromString<NoteMeta>(raw) }.getOrNull() ?: continue
                        if (!meta.deleted && meta.folder.isNotBlank()) {
                            set.addAll(ancestorPaths(meta.folder))
                        }
                    }
                }
            }
        }
        set.sorted()
    }

    fun createFolder(folderPath: String) = synchronized(lock) {
        val ancestors = ancestorPaths(folderPath)
        if (ancestors.isEmpty()) return@synchronized
        ensureIndexInitialized()
        loadDoc(indexFile).useDoc { doc ->
            doc.startTransaction().use { tx ->
                for (p in ancestors) {
                    tx.set(ObjectId.ROOT, "$INDEX_FOLDER_PREFIX$p", "1")
                }
                tx.commit()
            }
            writeAtomic(indexFile, doc.save())
        }
    }

    fun renameFolder(oldPath: String, newPath: String) = synchronized(lock) {
        val cleanOld = normalizeFolderPath(oldPath)
        val cleanNew = normalizeFolderPath(newPath)
        if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return@synchronized
        // Prevent moving/renaming a folder inside itself
        if (cleanNew.startsWith("$cleanOld/")) return@synchronized
        ensureIndexInitialized()
        loadDoc(indexFile).useDoc { doc ->
            val entries = doc.mapEntries(ObjectId.ROOT).orElse(emptyArray())
            val oldPrefix = "$cleanOld/"
            doc.startTransaction().use { tx ->
                // Register all ancestors of new path
                for (p in ancestorPaths(cleanNew)) {
                    tx.set(ObjectId.ROOT, "$INDEX_FOLDER_PREFIX$p", "1")
                }
                tx.set(ObjectId.ROOT, "$INDEX_FOLDER_PREFIX$cleanOld", "0")
                // Recursively rename descendant folders
                for (entry in entries) {
                    if (!entry.key.startsWith(INDEX_FOLDER_PREFIX)) continue
                    val active = (entry.value as? AmValue.Str)?.value
                    if (active != "1") continue
                    val fPath = normalizeFolderPath(entry.key.removePrefix(INDEX_FOLDER_PREFIX))
                    if (fPath == cleanOld || fPath.startsWith(oldPrefix)) {
                        tx.set(ObjectId.ROOT, entry.key, "0")
                        val remapped = if (fPath == cleanOld) cleanNew else "$cleanNew/${fPath.removePrefix(oldPrefix)}"
                        tx.set(ObjectId.ROOT, "$INDEX_FOLDER_PREFIX$remapped", "1")
                    }
                }
                // Recursively update notes inside oldPath or any descendant folder
                for (entry in entries) {
                    if (!entry.key.startsWith(INDEX_NOTE_PREFIX)) continue
                    val raw = (entry.value as? AmValue.Str)?.value ?: continue
                    val meta = runCatching { json.decodeFromString<NoteMeta>(raw) }.getOrNull() ?: continue
                    val nf = normalizeFolderPath(meta.folder)
                    if (nf == cleanOld || nf.startsWith(oldPrefix)) {
                        val remapped = if (nf == cleanOld) cleanNew else "$cleanNew/${nf.removePrefix(oldPrefix)}"
                        val updated = meta.copy(folder = remapped, updatedAt = System.currentTimeMillis())
                        tx.set(ObjectId.ROOT, entry.key, json.encodeToString(updated))
                    }
                }
                tx.commit()
            }
            writeAtomic(indexFile, doc.save())
        }
    }

    fun moveFolder(oldPath: String, newParentPath: String) {
        val cleanOld = normalizeFolderPath(oldPath)
        val cleanParent = normalizeFolderPath(newParentPath)
        if (cleanOld.isEmpty()) return
        val leafName = cleanOld.substringAfterLast('/')
        val targetPath = if (cleanParent.isEmpty()) leafName else "$cleanParent/$leafName"
        if (targetPath == cleanOld || targetPath.startsWith("$cleanOld/")) return
        renameFolder(cleanOld, targetPath)
    }

    fun deleteFolder(folderPath: String) = synchronized(lock) {
        val clean = normalizeFolderPath(folderPath)
        if (clean.isEmpty()) return@synchronized
        val parentFolder = clean.substringBeforeLast('/', "")
        val prefix = "$clean/"
        ensureIndexInitialized()
        loadDoc(indexFile).useDoc { doc ->
            val entries = doc.mapEntries(ObjectId.ROOT).orElse(emptyArray())
            doc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "$INDEX_FOLDER_PREFIX$clean", "0")
                for (entry in entries) {
                    if (!entry.key.startsWith(INDEX_FOLDER_PREFIX)) continue
                    val fPath = normalizeFolderPath(entry.key.removePrefix(INDEX_FOLDER_PREFIX))
                    if (fPath == clean || fPath.startsWith(prefix)) {
                        tx.set(ObjectId.ROOT, entry.key, "0")
                    }
                }
                for (entry in entries) {
                    if (!entry.key.startsWith(INDEX_NOTE_PREFIX)) continue
                    val raw = (entry.value as? AmValue.Str)?.value ?: continue
                    val meta = runCatching { json.decodeFromString<NoteMeta>(raw) }.getOrNull() ?: continue
                    val nf = normalizeFolderPath(meta.folder)
                    if (nf == clean || nf.startsWith(prefix)) {
                        val updated = meta.copy(folder = parentFolder, updatedAt = System.currentTimeMillis())
                        tx.set(ObjectId.ROOT, entry.key, json.encodeToString(updated))
                    }
                }
                tx.commit()
            }
            writeAtomic(indexFile, doc.save())
        }
    }

    fun deleteNote(noteId: String) {
        synchronized(lock) {
            val existing = getNoteMeta(noteId) ?: return
            upsertIndexMeta(existing.copy(deleted = true, updatedAt = System.currentTimeMillis()))
        }
    }

    // ==================== 笺纸 (Folio) CRDT Operations ====================

    fun readFolioContent(noteId: String): String = synchronized(lock) {
        val file = noteFile(noteId)
        if (!file.exists()) return ""
        loadDoc(file).useDoc { doc ->
            val textId = doc.getTextId(ObjectId.ROOT, "content") ?: return@useDoc ""
            doc.text(textId).orElse("")
        }
    }

    fun updateFolioContent(noteId: String, newMarkdown: String) = synchronized(lock) {
        val file = noteFile(noteId)
        val doc = if (file.exists()) loadDoc(file) else Document()
        try {
            doc.startTransaction().use { tx ->
                val textId = doc.getTextId(ObjectId.ROOT, "content")
                    ?: tx.set(ObjectId.ROOT, "content", ObjectType.TEXT)
                val oldText = doc.text(textId).orElse("")
                if (oldText != newMarkdown) {
                    applyMinimalTextSplice(tx, textId, oldText, newMarkdown)
                }
                tx.set(ObjectId.ROOT, "updatedAt", System.currentTimeMillis().toDouble())
                tx.commit()
            }
            writeAtomic(file, doc.save())
        } finally {
            doc.free()
        }

        val extracted = ObsidianMarkdownParser.extractMetadata(newMarkdown)
        getNoteMeta(noteId)?.let { meta ->
            val now = System.currentTimeMillis()
            val metaChanged = meta.tags != extracted.tags ||
                meta.referencedBlobs != extracted.referencedBlobs ||
                (now - meta.updatedAt) >= 30_000L
            if (metaChanged) {
                upsertIndexMeta(
                    meta.copy(
                        tags = extracted.tags,
                        referencedBlobs = extracted.referencedBlobs,
                        updatedAt = now,
                    )
                )
            }
        }
    }

    // ==================== 绘板 (Canvas) CRDT Operations ====================

    fun readCanvasDocument(noteId: String): ExcalidrawDocument = synchronized(lock) {
        val file = noteFile(noteId)
        if (!file.exists()) return ExcalidrawDocument()
        loadDoc(file).useDoc { doc ->
            val appStateRaw = doc.getString(ObjectId.ROOT, "appState")
            val appState = appStateRaw?.let {
                runCatching { ExcalidrawCodec.json.decodeFromString<ExcalidrawAppState>(it) }.getOrNull()
            } ?: ExcalidrawAppState()

            val elements = mutableListOf<ExcalidrawElement>()
            doc.getMapId(ObjectId.ROOT, "elements")?.let { elemMapId ->
                doc.mapEntries(elemMapId).orElse(emptyArray()).forEach { entry ->
                    val raw = (entry.value as? AmValue.Str)?.value ?: return@forEach
                    runCatching { ExcalidrawCodec.json.decodeFromString<ExcalidrawElement>(raw) }
                        .getOrNull()?.let(elements::add)
                }
            }

            val pdfPages = mutableListOf<PdfCanvasPage>()
            doc.getMapId(ObjectId.ROOT, "pdfPages")?.let { pdfMapId ->
                doc.mapEntries(pdfMapId).orElse(emptyArray()).forEach { entry ->
                    val raw = (entry.value as? AmValue.Str)?.value ?: return@forEach
                    runCatching { ExcalidrawCodec.json.decodeFromString<PdfCanvasPage>(raw) }
                        .getOrNull()?.let(pdfPages::add)
                }
            }

            ExcalidrawDocument(
                elements = elements.sortedBy { it.id },
                appState = appState,
                renakoPdfPages = pdfPages.sortedWith(compareBy<PdfCanvasPage> { it.y }.thenBy { it.pageIndex }),
            )
        }
    }

    fun updateCanvasDocument(noteId: String, canvasDoc: ExcalidrawDocument) = synchronized(lock) {
        val file = noteFile(noteId)
        val doc = if (file.exists()) loadDoc(file) else Document()
        try {
            doc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "appState", ExcalidrawCodec.json.encodeToString(canvasDoc.appState))

                val elemMapId = doc.getMapId(ObjectId.ROOT, "elements")
                    ?: tx.set(ObjectId.ROOT, "elements", ObjectType.MAP)
                val existingElemKeys = doc.keys(elemMapId).orElse(emptyArray()).toSet()
                val newElemById = canvasDoc.elements.associateBy { it.id }
                for (removed in existingElemKeys - newElemById.keys) {
                    tx.delete(elemMapId, removed)
                }
                for ((id, elem) in newElemById) {
                    val encoded = ExcalidrawCodec.json.encodeToString(elem)
                    if (doc.getString(elemMapId, id) != encoded) {
                        tx.set(elemMapId, id, encoded)
                    }
                }

                val pdfMapId = doc.getMapId(ObjectId.ROOT, "pdfPages")
                    ?: tx.set(ObjectId.ROOT, "pdfPages", ObjectType.MAP)
                val existingPdfKeys = doc.keys(pdfMapId).orElse(emptyArray()).toSet()
                val newPdfById = canvasDoc.renakoPdfPages.associateBy { it.id }
                for (removed in existingPdfKeys - newPdfById.keys) {
                    tx.delete(pdfMapId, removed)
                }
                for ((id, page) in newPdfById) {
                    val encoded = ExcalidrawCodec.json.encodeToString(page)
                    if (doc.getString(pdfMapId, id) != encoded) {
                        tx.set(pdfMapId, id, encoded)
                    }
                }

                tx.set(ObjectId.ROOT, "updatedAt", System.currentTimeMillis().toDouble())
                tx.commit()
            }
            writeAtomic(file, doc.save())
        } finally {
            doc.free()
        }

        val blobs = ExcalidrawCodec.extractReferencedBlobs(canvasDoc)
        getNoteMeta(noteId)?.let { meta ->
            upsertIndexMeta(meta.copy(referencedBlobs = blobs, updatedAt = System.currentTimeMillis()))
        }
    }

    // ==================== 算表 (Grid) CRDT Operations ====================

    fun readGridDocument(noteId: String): GridDocument = synchronized(lock) {
        val file = noteFile(noteId)
        if (!file.exists()) return GridDocument()
        loadDoc(file).useDoc { doc ->
            val rowCount = doc.getLong(ObjectId.ROOT, "rowCount")?.toInt() ?: 30
            val colCount = doc.getLong(ObjectId.ROOT, "colCount")?.toInt() ?: 12
            val cells = linkedMapOf<String, String>()
            doc.getMapId(ObjectId.ROOT, "cells")?.let { cellsMapId ->
                doc.mapEntries(cellsMapId).orElse(emptyArray()).forEach { entry ->
                    val value = (entry.value as? AmValue.Str)?.value ?: return@forEach
                    cells[entry.key] = value
                }
            }
            val dataSourcesRaw = doc.getString(ObjectId.ROOT, "dataSources")
            val dataSources = dataSourcesRaw?.let {
                runCatching { GridCodec.json.decodeFromString<List<renako.core.grid.GridDataSource>>(it) }.getOrNull()
            } ?: emptyList()
            val colWidthsRaw = doc.getString(ObjectId.ROOT, "columnWidths")
            val columnWidths = colWidthsRaw?.let {
                runCatching { GridCodec.json.decodeFromString<Map<Int, Float>>(it) }.getOrNull()
            } ?: emptyMap()
            val cellStylesRaw = doc.getString(ObjectId.ROOT, "cellStyles")
            val cellStyles = cellStylesRaw?.let {
                runCatching { GridCodec.json.decodeFromString<Map<String, renako.core.grid.CellStyle>>(it) }.getOrNull()
            } ?: emptyMap()
            GridDocument(
                rowCount = rowCount,
                colCount = colCount,
                cells = cells,
                columnWidths = columnWidths,
                cellStyles = cellStyles,
                dataSources = dataSources,
            )
        }
    }

    fun updateGridCell(noteId: String, address: String, rawValue: String) = synchronized(lock) {
        val key = address.uppercase()
        val file = noteFile(noteId)
        val doc = if (file.exists()) loadDoc(file) else Document()
        try {
            doc.startTransaction().use { tx ->
                val cellsMapId = doc.getMapId(ObjectId.ROOT, "cells")
                    ?: tx.set(ObjectId.ROOT, "cells", ObjectType.MAP)
                if (rawValue.isEmpty()) {
                    if (doc.getString(cellsMapId, key) != null) {
                        tx.delete(cellsMapId, key)
                    }
                } else {
                    tx.set(cellsMapId, key, rawValue)
                }
                tx.set(ObjectId.ROOT, "updatedAt", System.currentTimeMillis().toDouble())
                tx.commit()
            }
            writeAtomic(file, doc.save())
        } finally {
            doc.free()
        }
        getNoteMeta(noteId)?.let { meta ->
            upsertIndexMeta(meta.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    fun updateGridDocument(noteId: String, gridDoc: GridDocument) = synchronized(lock) {
        val file = noteFile(noteId)
        val doc = if (file.exists()) loadDoc(file) else Document()
        try {
            doc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "rowCount", gridDoc.rowCount)
                tx.set(ObjectId.ROOT, "colCount", gridDoc.colCount)
                val cellsMapId = doc.getMapId(ObjectId.ROOT, "cells")
                    ?: tx.set(ObjectId.ROOT, "cells", ObjectType.MAP)
                val existingKeys = doc.keys(cellsMapId).orElse(emptyArray()).toSet()
                val normalized = gridDoc.cells
                    .filterValues { it.isNotEmpty() }
                    .mapKeys { it.key.uppercase() }
                for (removed in existingKeys - normalized.keys) {
                    tx.delete(cellsMapId, removed)
                }
                for ((k, v) in normalized) {
                    if (doc.getString(cellsMapId, k) != v) {
                        tx.set(cellsMapId, k, v)
                    }
                }
                tx.set(ObjectId.ROOT, "dataSources", GridCodec.json.encodeToString(gridDoc.dataSources))
                tx.set(ObjectId.ROOT, "columnWidths", GridCodec.json.encodeToString(gridDoc.columnWidths))
                tx.set(ObjectId.ROOT, "cellStyles", GridCodec.json.encodeToString(gridDoc.cellStyles))
                tx.set(ObjectId.ROOT, "updatedAt", System.currentTimeMillis().toDouble())
                tx.commit()
            }
            writeAtomic(file, doc.save())
        } finally {
            doc.free()
        }
        getNoteMeta(noteId)?.let { meta ->
            upsertIndexMeta(meta.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    // ==================== Local Note Version History (Timeline & Restore) ====================

    data class NoteHistorySnapshot(
        val id: String,
        val timestampMs: Long,
        val sizeBytes: Long,
        val preview: String,
    )

    private fun historyDir(noteId: String): File = File(crdtDir, "history/$noteId")

    /**
     * Records a lightweight local snapshot of [noteId]'s current Automerge doc (deduplicated & throttled).
     * Keeps at most 20 recent versions per note so disk usage stays tiny.
     */
    fun recordHistorySnapshot(noteId: String, minIntervalMs: Long = 30_000L) = synchronized(lock) {
        val src = noteFile(noteId)
        if (!src.exists()) return
        val dir = historyDir(noteId)
        dir.mkdirs()
        val existing = dir.listFiles()?.filter { it.name.endsWith(".am") }?.sortedByDescending { it.name }.orEmpty()
        val now = System.currentTimeMillis()
        val latest = existing.firstOrNull()
        if (latest != null) {
            val latestTs = latest.nameWithoutExtension.toLongOrNull() ?: 0L
            if (now - latestTs < minIntervalMs) return
        }
        val bytes = src.readBytes()
        if (latest != null && latest.readBytes().contentEquals(bytes)) return
        File(dir, "$now.am").writeBytes(bytes)
        // Prune old snapshots beyond 20
        existing.drop(19).forEach { it.delete() }
    }

    fun listHistorySnapshots(noteId: String): List<NoteHistorySnapshot> = synchronized(lock) {
        val dir = historyDir(noteId)
        if (!dir.exists()) return emptyList()
        val type = getNoteMeta(noteId)?.type ?: NoteType.FOLIO
        dir.listFiles()
            ?.filter { it.name.endsWith(".am") }
            ?.sortedByDescending { it.name }
            ?.map { f ->
                val ts = f.nameWithoutExtension.toLongOrNull() ?: f.lastModified()
                val preview = runCatching {
                    loadDoc(f).useDoc { doc ->
                        when (type) {
                            NoteType.FOLIO -> {
                                val tid = doc.getTextId(ObjectId.ROOT, "content")
                                val raw = tid?.let { doc.text(it).orElse("") }.orEmpty()
                                ObsidianMarkdownParser.previewText(raw).take(72)
                            }
                            NoteType.CANVAS -> {
                                val elemCount = doc.getMapId(ObjectId.ROOT, "elements")?.let { doc.keys(it).orElse(emptyArray()).size } ?: 0
                                "$elemCount 个绘板元素"
                            }
                            NoteType.GRID -> {
                                val cellCount = doc.getMapId(ObjectId.ROOT, "cells")?.let { doc.keys(it).orElse(emptyArray()).size } ?: 0
                                "$cellCount 个非空单元格"
                            }
                        }
                    }
                }.getOrDefault("历史快照")
                NoteHistorySnapshot(f.name, ts, f.length(), preview)
            }.orEmpty()
    }

    fun restoreHistorySnapshot(noteId: String, snapshotId: String): Boolean = synchronized(lock) {
        val snapFile = File(historyDir(noteId), snapshotId)
        if (!snapFile.exists()) return false
        val type = getNoteMeta(noteId)?.type ?: return false
        // Save current state before restoring so restore is always reversible!
        recordHistorySnapshot(noteId, minIntervalMs = 0L)
        val restored = runCatching {
            when (type) {
                NoteType.FOLIO -> {
                    val md = loadDoc(snapFile).useDoc { doc ->
                        doc.getTextId(ObjectId.ROOT, "content")?.let { doc.text(it).orElse("") }.orEmpty()
                    }
                    updateFolioContent(noteId, md)
                }
                NoteType.CANVAS -> {
                    val doc = loadDoc(snapFile).useDoc { d ->
                        val elems = mutableListOf<ExcalidrawElement>()
                        d.getMapId(ObjectId.ROOT, "elements")?.let { m ->
                            d.mapEntries(m).orElse(emptyArray()).forEach { e ->
                                (e.value as? AmValue.Str)?.value?.let { raw ->
                                    runCatching { ExcalidrawCodec.json.decodeFromString<ExcalidrawElement>(raw) }.getOrNull()?.let(elems::add)
                                }
                            }
                        }
                        val pdfs = mutableListOf<PdfCanvasPage>()
                        d.getMapId(ObjectId.ROOT, "pdfPages")?.let { m ->
                            d.mapEntries(m).orElse(emptyArray()).forEach { e ->
                                (e.value as? AmValue.Str)?.value?.let { raw ->
                                    runCatching { ExcalidrawCodec.json.decodeFromString<PdfCanvasPage>(raw) }.getOrNull()?.let(pdfs::add)
                                }
                            }
                        }
                        ExcalidrawDocument(elements = elems, renakoPdfPages = pdfs)
                    }
                    updateCanvasDocument(noteId, doc)
                }
                NoteType.GRID -> {
                    val grid = loadDoc(snapFile).useDoc { d ->
                        val rows = d.getLong(ObjectId.ROOT, "rowCount")?.toInt() ?: 30
                        val cols = d.getLong(ObjectId.ROOT, "colCount")?.toInt() ?: 12
                        val cells = linkedMapOf<String, String>()
                        d.getMapId(ObjectId.ROOT, "cells")?.let { m ->
                            d.mapEntries(m).orElse(emptyArray()).forEach { e ->
                                (e.value as? AmValue.Str)?.value?.let { cells[e.key] = it }
                            }
                        }
                        GridDocument(rowCount = rows, colCount = cols, cells = cells)
                    }
                    updateGridDocument(noteId, grid)
                }
            }
            true
        }.getOrDefault(false)
        restored
    }

    // ==================== CRDT Binary Sync Primitives ====================

    fun exportIndexBytes(): ByteArray = synchronized(lock) {
        ensureIndexInitialized()
        indexFile.readBytes()
    }

    fun mergeIndexBytes(remoteBytes: ByteArray): Boolean = synchronized(lock) {
        ensureIndexInitialized()
        mergeFileWithRemoteBytes(indexFile, remoteBytes)
    }

    fun listLocalNoteDocIds(): Set<String> = synchronized(lock) {
        notesDir.listFiles()
            ?.filter { it.isFile && it.extension == "am" }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            ?: emptySet()
    }

    fun exportNoteDocBytes(noteId: String): ByteArray? = synchronized(lock) {
        val f = noteFile(noteId)
        if (f.exists()) f.readBytes() else null
    }

    fun mergeNoteDocBytes(noteId: String, remoteBytes: ByteArray): Boolean = synchronized(lock) {
        mergeFileWithRemoteBytes(noteFile(noteId), remoteBytes)
    }

    fun collectAllReferencedBlobs(): Set<String> = synchronized(lock) {
        listNotes(includeDeleted = false)
            .flatMap { it.meta.referencedBlobs }
            .toSet()
    }

    private fun mergeFileWithRemoteBytes(localFile: File, remoteBytes: ByteArray): Boolean {
        if (!localFile.exists()) {
            // Validate remote Automerge document before saving
            val remoteDoc = Document.load(remoteBytes)
            try {
                writeAtomic(localFile, remoteDoc.save())
            } finally {
                remoteDoc.free()
            }
            return true
        }

        val localDoc = Document.load(localFile.readBytes())
        val remoteDoc = Document.load(remoteBytes)
        return try {
            val headsBefore = localDoc.heads.map { it.bytes.contentHashCode() }.toSet()
            localDoc.merge(remoteDoc)
            val headsAfter = localDoc.heads.map { it.bytes.contentHashCode() }.toSet()
            if (headsBefore != headsAfter) {
                writeAtomic(localFile, localDoc.save())
                true
            } else {
                false
            }
        } finally {
            remoteDoc.free()
            localDoc.free()
        }
    }

    private fun upsertIndexMeta(meta: NoteMeta) {
        ensureIndexInitialized()
        loadDoc(indexFile).useDoc { doc ->
            doc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "$INDEX_NOTE_PREFIX${meta.id}", json.encodeToString(meta))
                tx.commit()
            }
            writeAtomic(indexFile, doc.save())
        }
    }

    companion object {
        private const val INDEX_NOTE_PREFIX = "note:"
        private const val INDEX_FOLDER_PREFIX = "folder:"
    }

    private fun noteFile(noteId: String): File = File(notesDir, "$noteId.am")

    private fun loadDoc(file: File): Document = Document.load(file.readBytes())

    private inline fun <T> Document.useDoc(block: (Document) -> T): T = try {
        block(this)
    } finally {
        this.free()
    }

    private fun Document.getMapId(obj: ObjectId, key: String): ObjectId? =
        (this.get(obj, key).orElse(null) as? AmValue.Map)?.id

    private fun Document.getTextId(obj: ObjectId, key: String): ObjectId? =
        (this.get(obj, key).orElse(null) as? AmValue.Text)?.id

    private fun Document.getString(obj: ObjectId, key: String): String? =
        (this.get(obj, key).orElse(null) as? AmValue.Str)?.value

    private fun Document.getLong(obj: ObjectId, key: String): Long? =
        when (val v = this.get(obj, key).orElse(null)) {
            is AmValue.Int -> v.value
            is AmValue.UInt -> v.value
            else -> null
        }

    /**
     * Computes minimal common prefix/suffix diff and splices Automerge TEXT object,
     * preserving character-level CRDT merge fidelity for concurrent edits.
     */
    private fun applyMinimalTextSplice(
        tx: org.automerge.Transaction,
        textId: ObjectId,
        oldText: String,
        newText: String,
    ) {
        var prefix = 0
        val minLen = minOf(oldText.length, newText.length)
        while (prefix < minLen && oldText[prefix] == newText[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (minLen - prefix) &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) {
            suffix++
        }
        val deleteCount = (oldText.length - prefix - suffix).toLong()
        val insertStr = newText.substring(prefix, newText.length - suffix)
        // Automerge spliceText operates on Unicode code point / UTF-8 indices; convert UTF-16 offset to code point count
        val startCp = oldText.codePointCount(0, prefix).toLong()
        val delCp = oldText.codePointCount(prefix, prefix + deleteCount.toInt()).toLong()
        tx.spliceText(textId, startCp, delCp, insertStr)
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}
