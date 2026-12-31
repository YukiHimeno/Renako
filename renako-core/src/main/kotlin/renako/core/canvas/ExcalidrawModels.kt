package renako.core.canvas

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Excalidraw-compatible `.excalidraw` v2 document format with Renako PDF annotation support.
 *
 * Notice how PDFs and images are referenced strictly by their CAS SHA-256 hash (`blobSha256`)
 * inside `customData` / `renakoPdfAttachments`, NEVER embedded as base64 inside CRDT!
 */
@Serializable
data class ExcalidrawDocument(
    val type: String = "excalidraw",
    val version: Int = 2,
    val source: String = "https://renako.app",
    val elements: List<ExcalidrawElement> = emptyList(),
    val appState: ExcalidrawAppState = ExcalidrawAppState(),
    val renakoPdfPages: List<PdfCanvasPage> = emptyList(),
)

@Serializable
data class ExcalidrawAppState(
    val viewBackgroundColor: String = "#ffffff",
    val gridSize: Int? = 20,
    val scrollX: Double = 0.0,
    val scrollY: Double = 0.0,
    val zoom: Double = 1.0,
)

@Serializable
data class ExcalidrawElement(
    val id: String,
    val type: String, // rectangle, ellipse, diamond, line, arrow, freedraw, text, image
    val x: Double,
    val y: Double,
    val width: Double = 0.0,
    val height: Double = 0.0,
    val angle: Double = 0.0,
    val strokeColor: String = "#1e1e1e",
    val backgroundColor: String = "transparent",
    val fillStyle: String = "solid",
    val strokeWidth: Double = 2.0,
    val strokeStyle: String = "solid",
    val roughness: Int = 1,
    val opacity: Int = 100, // 0..100 (e.g. 40 for PDF highlighter strokes!)
    val seed: Int = 1,
    val version: Int = 1,
    val versionNonce: Int = 1,
    val isDeleted: Boolean = false,
    val points: List<List<Double>> = emptyList(), // relative [[dx, dy], ...] for freedraw/line/arrow
    val pressures: List<Double> = emptyList(), // per-point stylus/simulated pressure (0.0..1.0)
    val text: String? = null,
    val fontSize: Double? = 20.0,
    val fileId: String? = null, // SHA-256 blob hash for image/pdf-page elements
    val customData: Map<String, String> = emptyMap(),
)

/**
 * A PDF page placed on the Excalidraw canvas so the user can draw highlights, ink strokes,
 * arrows, shapes, and sticky notes directly on top of the PDF page.
 *
 * The PDF binary itself is stored in ContentAddressedStore under [pdfBlobSha256].
 */
@Serializable
data class PdfCanvasPage(
    val id: String,
    val pdfBlobSha256: String,
    val fileName: String,
    val pageIndex: Int, // 0-based
    val totalPages: Int,
    val x: Double,
    val y: Double,
    val width: Double = 595.0,
    val height: Double = 842.0,
)

object ExcalidrawCodec {
    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(doc: ExcalidrawDocument): String = json.encodeToString(doc)

    fun decode(raw: String): ExcalidrawDocument {
        if (raw.isBlank()) return ExcalidrawDocument()
        return json.decodeFromString(raw)
    }

    fun extractReferencedBlobs(doc: ExcalidrawDocument): List<String> {
        val fromPdf = doc.renakoPdfPages.map { it.pdfBlobSha256 }
        val fromElements = doc.elements.mapNotNull { it.fileId?.takeIf { hash -> hash.length == 64 } }
        return (fromPdf + fromElements).distinct()
    }
}
