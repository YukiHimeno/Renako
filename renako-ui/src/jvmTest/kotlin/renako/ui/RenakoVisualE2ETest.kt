package renako.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import renako.core.canvas.ExcalidrawDocument
import renako.core.canvas.ExcalidrawElement
import renako.core.cas.ContentAddressedStore
import renako.ui.editor.canvas.CanvasEditor
import renako.ui.editor.folio.FolioEditor
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.darkColorScheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class RenakoVisualE2ETest {

    private fun saveScenePng(scene: ImageComposeScene, path: String) {
        val img = scene.render(nanoTime = System.nanoTime())
        val png = img.encodeToData(EncodedImageFormat.PNG)!!.bytes
        File(path).writeBytes(png)
    }

    @Test
    fun renderFolioLivePreviewAndCanvasDraggablePanels() {
        val tmpRoot = File(System.getProperty("java.io.tmpdir"))
        val tmpDir = File(tmpRoot, "renako_ui_test_cas").apply { deleteRecursively(); mkdirs() }
        val cas = ContentAddressedStore(tmpDir)
        // Store app icon in CAS so ImageEmbed renders a real image!
        val iconFile = File("../app-desktop/src/main/resources/icon.png")
        val blobUri = if (iconFile.exists()) {
            cas.put(iconFile.readBytes(), "icon.png", "image/png").uri
        } else {
            "https://raw.githubusercontent.com/YukiHimeno/Renako/main/app-desktop/src/main/resources/icon.png"
        }

        val richMd = """
            # Renako 流式编辑验收测试

            > [!TIP] 单栏所见即所得
            > 支持 **粗体**、*斜体*、<u>下划线</u>、H~2~O、X^2^、[GitHub](https://github.com)、<https://renako.app> 与行内公式 $\frac{1}{2} + \sqrt{x}$。

            - [x] 修复绘板拖拽与文字批注修改
            - [ ] 验收表格、公式、Mermaid 与图片

            | 模块 | 渲染方式 | 状态 |
            | --- | --- | --- |
            | **笺纸** | `LivePreview` | ✅ 完成 |
            | **绘板** | `CanvasEditor` | ✅ 完成 |

            $$\int_0^1 x^2\,dx = \frac{1}{3}$$

            ```mermaid
            flowchart LR
              A[流式编辑] --> B[阅读模式]
            ```

            ![Renako 图标]($blobUri)
        """.trimIndent()

        // 1. Render Folio Live Preview (1100 x 1400 tall so all blocks are visible!)
        val folioScene = ImageComposeScene(width = 1100, height = 1400, density = Density(1f)) {
            MochiTheme(colors = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
                    FolioEditor(
                        noteId = "test-folio",
                        markdown = richMd,
                        cas = cas,
                        contentFontFamily = FontFamily.SansSerif,
                        onMarkdownChange = {},
                        onWikilinkClick = {},
                        onInsertImage = {},
                        onExportMarkdown = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        // Pump frames so LaunchedEffect (LaTeX & Image async loads) complete
        repeat(8) {
            folioScene.render(nanoTime = it * 16_000_000L)
            Thread.sleep(60)
        }
        saveScenePng(folioScene, "/tmp/renako_verify_folio_live.png")
        folioScene.close()

        // 2. Render CanvasEditor initial + after dragging Left Style Inspector & Top Tool Palette!
        var doc = ExcalidrawDocument(
            elements = listOf(
                ExcalidrawElement(id = "r1", type = "rectangle", x = 320.0, y = 200.0, width = 200.0, height = 110.0, strokeColor = "#1971c2"),
                ExcalidrawElement(id = "t1", type = "text", x = 355.0, y = 240.0, width = 140.0, height = 32.0, text = "可编辑文字批注", fontSize = 20.0, strokeColor = "#f3f4f6"),
            ),
        )
        val canvasScene = ImageComposeScene(width = 1100, height = 760, density = Density(1f)) {
            MochiTheme(colors = darkColorScheme()) {
                Box(Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
                    CanvasEditor(
                        noteId = "test-canvas",
                        document = doc,
                        cas = cas,
                        onDocumentChange = { doc = it },
                        onInsertPdf = {},
                        onImportExcalidraw = {},
                        onExportExcalidraw = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        repeat(4) { canvasScene.render(nanoTime = it * 16_000_000L) }
        saveScenePng(canvasScene, "/tmp/renako_verify_canvas_initial.png")

        // Simulate dragging the Left Style Inspector (around x=50, y=320) right by +180px, down by +60px
        var t = 100_000_000L
        canvasScene.sendPointerEvent(PointerEventType.Press, Offset(50f, 320f), timeMillis = t / 1_000_000L)
        for (step in 1..10) {
            t += 16_000_000L
            canvasScene.sendPointerEvent(PointerEventType.Move, Offset(50f + step * 18f, 320f + step * 6f), timeMillis = t / 1_000_000L)
            canvasScene.render(nanoTime = t)
        }
        t += 16_000_000L
        canvasScene.sendPointerEvent(PointerEventType.Release, Offset(230f, 380f), timeMillis = t / 1_000_000L)
        canvasScene.render(nanoTime = t)

        // Simulate dragging the Top-Center Tool Palette (around x=550, y=32) down by +90px
        t += 50_000_000L
        canvasScene.sendPointerEvent(PointerEventType.Press, Offset(550f, 32f), timeMillis = t / 1_000_000L)
        for (step in 1..10) {
            t += 16_000_000L
            canvasScene.sendPointerEvent(PointerEventType.Move, Offset(550f + step * 12f, 32f + step * 9f), timeMillis = t / 1_000_000L)
            canvasScene.render(nanoTime = t)
        }
        t += 16_000_000L
        canvasScene.sendPointerEvent(PointerEventType.Release, Offset(670f, 122f), timeMillis = t / 1_000_000L)
        canvasScene.render(nanoTime = t)

        saveScenePng(canvasScene, "/tmp/renako_verify_canvas_dragged.png")
        canvasScene.close()

        assertTrue(File("/tmp/renako_verify_folio_live.png").length() > 1000)
        assertTrue(File("/tmp/renako_verify_canvas_dragged.png").length() > 1000)
    }
}
