package renako.core.model

import kotlinx.serialization.Serializable

/**
 * The three note types supported by Renako:
 * - [FOLIO] (笺纸): Obsidian-style WYSIWYG Markdown (`.md`)
 * - [CANVAS] (绘板): Excalidraw-compatible whiteboard + PDF annotation (`.excalidraw`)
 * - [GRID] (算表): Excel-style spreadsheet with formula engine (`.grid`)
 */
@Serializable
enum class NoteType(
    val zhName: String,
    val enName: String,
    val extension: String,
) {
    FOLIO("笺纸", "Folio", ".md"),
    CANVAS("绘板", "Canvas", ".excalidraw"),
    GRID("算表", "Grid", ".grid"),
}

/**
 * Reference to a content-addressed resource file stored outside Automerge CRDT.
 * All images, PDFs, and binary attachments are stored in CAS by SHA-256 hash.
 */
@Serializable
data class BlobRef(
    val sha256: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
) {
    val uri: String get() = "renako-blob://$sha256"

    companion object {
        const val URI_PREFIX = "renako-blob://"

        fun parseSha256(uri: String): String? =
            if (uri.startsWith(URI_PREFIX)) uri.removePrefix(URI_PREFIX).takeIf { it.length == 64 } else null
    }
}

@Serializable
data class NoteMeta(
    val id: String,
    val title: String,
    val type: NoteType,
    val folder: String = "",
    val tags: List<String> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean = false,
    val deleted: Boolean = false,
    val referencedBlobs: List<String> = emptyList(),
)

@Serializable
data class NoteSummary(
    val meta: NoteMeta,
    val preview: String = "",
)
