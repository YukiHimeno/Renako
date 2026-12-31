package renako.ui.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily
import java.io.File

data class PickedFile(
    val fileName: String,
    val bytes: ByteArray,
    val mimeType: String,
)

data class RenderedPdfPage(
    val bitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val pageIndex: Int,
    val totalPages: Int,
)

expect object PlatformBridge {
    fun defaultVaultDir(): File
    fun decodeImageBitmap(bytes: ByteArray): ImageBitmap?
    fun renderLatex(latex: String, fontSizePx: Float = 36f, colorArgb: Int = 0xFF1E293B.toInt()): ImageBitmap?
    fun getPdfPageCount(pdfBytes: ByteArray): Int
    fun renderPdfPage(pdfBytes: ByteArray, pageIndex: Int, dpi: Float = 144f): RenderedPdfPage?
    suspend fun pickFile(title: String, extensions: List<String>): PickedFile?
    suspend fun exportTextFile(defaultFileName: String, content: String): Boolean
    fun detectSystemAccentColorArgb(): Int?
    fun resolveFontFamily(presetOrName: String): FontFamily
    fun openUrl(url: String)
    fun updateSystemBarsAppearance(isDark: Boolean)
}
