package renako.core.crdt

import renako.core.canvas.ExcalidrawCodec
import renako.core.grid.GridCodec
import renako.core.model.BlobRef
import renako.core.model.NoteType
import renako.core.sync.RemoteStorageBackend
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Vault maintenance utilities:
 * - Orphan CAS blob detection & cleanup (local + optional remote)
 * - Full vault ZIP export to standard open formats (`.md` + `.excalidraw` + `.csv` + `attachments/`)
 * - Canvas PDF annotation summary generator
 */
object VaultMaintenance {

    fun findOrphanCasBlobs(repo: AutomergeVaultRepository): List<BlobRef> {
        val referenced = repo.collectAllReferencedBlobs()
        return repo.cas.listAllRefs().filter { it.sha256 !in referenced }
    }

    suspend fun purgeOrphanCasBlobs(
        repo: AutomergeVaultRepository,
        remote: RemoteStorageBackend? = null,
    ): Int {
        val orphans = findOrphanCasBlobs(repo)
        var removed = 0
        for (ref in orphans) {
            if (repo.cas.delete(ref.sha256)) removed++
            if (remote != null) {
                runCatching { remote.delete(repo.cas.relativeKey(ref.sha256)) }
                runCatching { remote.delete("blobs/meta/${ref.sha256}.json") }
            }
        }
        return removed
    }

    /**
     * Exports the entire Renako vault to standard, zero-lock-in open files inside a ZIP archive.
     */
    fun exportVaultZipBytes(repo: AutomergeVaultRepository): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val usedPaths = mutableSetOf<String>()
            fun uniquePath(base: String, ext: String): String {
                var candidate = "$base$ext"
                var n = 2
                while (!usedPaths.add(candidate)) {
                    candidate = "${base}_$n$ext"
                    n++
                }
                return candidate
            }

            for (summary in repo.listNotes()) {
                val meta = summary.meta
                val safeTitle = meta.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "未命名" }
                val folderPrefix = meta.folder.trim('/').let { if (it.isEmpty()) "" else "$it/" }
                val (ext, contentBytes) = when (meta.type) {
                    NoteType.FOLIO -> ".md" to repo.readFolioContent(meta.id).toByteArray(Charsets.UTF_8)
                    NoteType.CANVAS -> ".excalidraw" to ExcalidrawCodec.encode(repo.readCanvasDocument(meta.id)).toByteArray(Charsets.UTF_8)
                    NoteType.GRID -> ".csv" to GridCodec.exportCsv(repo.readGridDocument(meta.id), evaluateFormulas = true).toByteArray(Charsets.UTF_8)
                }
                val entryName = uniquePath("$folderPrefix$safeTitle", ext)
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(contentBytes)
                zos.closeEntry()
            }

            for (ref in repo.cas.listAllRefs()) {
                val bytes = repo.cas.getBytes(ref.sha256) ?: continue
                val safeName = ref.fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { ref.sha256.take(12) }
                val entryName = uniquePath("attachments/$safeName", "")
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Extracts text annotations and highlights from a Canvas note (especially PDF annotations)
     * into a structured Markdown reading note with backlink to the source Canvas.
     */
    fun buildCanvasAnnotationSummaryMarkdown(
        canvasTitle: String,
        repo: AutomergeVaultRepository,
        canvasNoteId: String,
    ): String {
        val doc = repo.readCanvasDocument(canvasNoteId)
        val texts = doc.elements.filter { !it.isDeleted && it.type == "text" && !it.text.isNullOrBlank() }
        val highlights = doc.elements.filter { !it.isDeleted && it.type == "freedraw" && it.opacity < 60 }
        val pages = doc.renakoPdfPages.sortedBy { it.y }

        return buildString {
            appendLine("# $canvasTitle 批注摘要")
            appendLine()
            appendLine("> 来源绘板：[[$canvasTitle]]")
            if (pages.isNotEmpty()) {
                val pdfNames = pages.map { it.fileName }.distinct().joinToString("、")
                appendLine("> 关联 PDF：$pdfNames（共 ${pages.size} 页）")
            }
            appendLine()

            if (pages.isNotEmpty()) {
                for (page in pages) {
                    val pTop = page.y
                    val pBottom = page.y + page.height
                    val pageTexts = texts.filter { it.y in (pTop - 20.0)..(pBottom + 20.0) }.sortedBy { it.y }
                    val pageHighlights = highlights.count { it.y in (pTop - 20.0)..(pBottom + 20.0) }
                    if (pageTexts.isNotEmpty() || pageHighlights > 0) {
                        appendLine("## ${page.fileName} 第 ${page.pageIndex + 1} 页")
                        if (pageHighlights > 0) {
                            appendLine("- 荧光笔标记：$pageHighlights 处")
                        }
                        pageTexts.forEach { t ->
                            appendLine("- ${t.text?.trim()}")
                        }
                        appendLine()
                    }
                }
            }

            val unmappedTexts = if (pages.isEmpty()) texts else texts.filter { t ->
                pages.none { p -> t.y in (p.y - 20.0)..(p.y + p.height + 20.0) }
            }
            if (unmappedTexts.isNotEmpty()) {
                appendLine("## 画板文字批注")
                unmappedTexts.sortedBy { it.y }.forEach { t ->
                    appendLine("- ${t.text?.trim()}")
                }
                appendLine()
            }

            if (texts.isEmpty() && highlights.isEmpty()) {
                appendLine("（当前绘板暂无文字或荧光笔批注）")
            }
        }.trimEnd()
    }
}
