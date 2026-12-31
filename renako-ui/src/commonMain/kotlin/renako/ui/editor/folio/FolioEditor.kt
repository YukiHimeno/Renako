package renako.ui.editor.folio

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import renako.core.cas.ContentAddressedStore
import renako.core.folio.MarkdownBlock
import renako.core.folio.ObsidianMarkdownParser
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme

private enum class FolioViewMode(val label: String, val icon: String) {
    LIVE("流式编辑", "file-pen-line"),
    SPLIT("双栏对照", "columns-2"),
    PREVIEW("阅读模式", "book-open"),
    SOURCE("源码", "code"),
}

private data class TaskLineEntry(
    val lineIndex: Int,
    val checked: Boolean,
    val text: String,
    val indentLevel: Int,
)

private sealed class DocSegment {
    data class TextFlow(val startLine: Int, val endLine: Int, val text: String) : DocSegment()
    data class TaskListEmbed(val startLine: Int, val endLine: Int, val items: List<TaskLineEntry>, val raw: String) : DocSegment()
    data class TableEmbed(val startLine: Int, val endLine: Int, val headers: List<String>, val rows: List<List<String>>, val raw: String) : DocSegment()
    data class CalloutEmbed(val startLine: Int, val endLine: Int, val kind: String, val title: String, val body: String, val raw: String) : DocSegment()
    data class CodeEmbed(val startLine: Int, val endLine: Int, val language: String, val code: String, val raw: String) : DocSegment()
    data class LatexEmbed(val startLine: Int, val endLine: Int, val expression: String, val raw: String) : DocSegment()
    data class MermaidEmbed(val startLine: Int, val endLine: Int, val source: String, val raw: String) : DocSegment()
    data class GraphEmbed(val startLine: Int, val endLine: Int, val source: String, val raw: String) : DocSegment()
    data class ImageEmbed(val startLine: Int, val endLine: Int, val alt: String, val target: String, val sha256: String?, val raw: String) : DocSegment()
}

private fun parsePipeRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

private fun isTableSeparator(line: String): Boolean {
    val cells = parsePipeRow(line)
    return cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-{2,}:?$")) }
}

private fun splitIntoLiveSegments(markdown: String): List<DocSegment> {
    val lines = markdown.lines()
    val result = mutableListOf<DocSegment>()
    val textBuf = mutableListOf<String>()
    var textStart = 0

    fun flushText(endLine: Int) {
        if (textBuf.isNotEmpty()) {
            result.add(DocSegment.TextFlow(textStart, endLine, textBuf.joinToString("\n")))
            textBuf.clear()
        }
    }

    val singleLineLatex = Regex("^\\$\\$(.+)\\$\\$$")
    val imgRegex = Regex("^!\\[([^\\]]*)\\]\\(([^)]+)\\)$")
    val calloutRegex = Regex("^>\\s*\\[!([a-zA-Z]+)\\]\\s*(.*)$")
    val taskRegex = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s*(.*)$")

    var i = 0
    while (i < lines.size) {
        val trimmed = lines[i].trim()

        // 0. Interactive GFM Task List (- [ ] / - [x])
        if (taskRegex.matchEntire(lines[i]) != null) {
            flushText(i - 1)
            val start = i
            val tasks = mutableListOf<TaskLineEntry>()
            while (i < lines.size) {
                val tm = taskRegex.matchEntire(lines[i]) ?: break
                val indent = (tm.groupValues[1].length / 2).coerceIn(0, 4)
                val checked = tm.groupValues[2].equals("x", ignoreCase = true)
                tasks.add(TaskLineEntry(lineIndex = i, checked = checked, text = tm.groupValues[3], indentLevel = indent))
                i++
            }
            val end = (i - 1).coerceAtLeast(start)
            val raw = lines.subList(start, end + 1).joinToString("\n")
            result.add(DocSegment.TaskListEmbed(start, end, tasks, raw))
            textStart = i
            continue
        }

        // 1. Fenced code / mermaid / math block
        if (trimmed.startsWith("```")) {
            flushText(i - 1)
            val lang = trimmed.removePrefix("```").trim()
            val start = i
            val inner = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                inner.add(lines[i])
                i++
            }
            val end = i.coerceAtMost(lines.lastIndex)
            val raw = lines.subList(start, end + 1).joinToString("\n")
            val body = inner.joinToString("\n")
            when {
                lang.equals("mermaid", ignoreCase = true) -> result.add(DocSegment.MermaidEmbed(start, end, body, raw))
                lang.equals("graph", ignoreCase = true) || lang.equals("functionplot", ignoreCase = true) || lang.equals("plot", ignoreCase = true) ->
                    result.add(DocSegment.GraphEmbed(start, end, body, raw))
                lang.equals("math", ignoreCase = true) || lang.equals("latex", ignoreCase = true) -> result.add(DocSegment.LatexEmbed(start, end, body, raw))
                else -> result.add(DocSegment.CodeEmbed(start, end, lang, body, raw))
            }
            i++
            textStart = i
            continue
        }

        // 2. GFM Table (header row + separator row + body rows)
        if (trimmed.contains("|") && i + 1 < lines.size && isTableSeparator(lines[i + 1])) {
            flushText(i - 1)
            val start = i
            val headers = parsePipeRow(lines[i])
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().contains("|") && lines[i].trim().isNotEmpty()) {
                rows.add(parsePipeRow(lines[i]))
                i++
            }
            val end = (i - 1).coerceAtLeast(start)
            val raw = lines.subList(start, end + 1).joinToString("\n")
            result.add(DocSegment.TableEmbed(start, end, headers, rows, raw))
            textStart = i
            continue
        }

        // 3. Obsidian Callout (> [!KIND] Title)
        calloutRegex.matchEntire(trimmed)?.let { m ->
            flushText(i - 1)
            val start = i
            val kind = m.groupValues[1].lowercase()
            val title = m.groupValues[2].ifBlank { kind.replaceFirstChar { it.uppercase() } }
            val bodyLines = mutableListOf<String>()
            i++
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                bodyLines.add(lines[i].trimStart().removePrefix(">").trimStart())
                i++
            }
            val end = (i - 1).coerceAtLeast(start)
            val raw = lines.subList(start, end + 1).joinToString("\n")
            result.add(DocSegment.CalloutEmbed(start, end, kind, title, bodyLines.joinToString("\n"), raw))
            textStart = i
            continue
        }

        // 4. Display LaTeX $$...$$
        singleLineLatex.matchEntire(trimmed)?.let { m ->
            flushText(i - 1)
            result.add(DocSegment.LatexEmbed(i, i, m.groupValues[1].trim(), lines[i]))
            i++
            textStart = i
            continue
        }
        if (trimmed == "$$") {
            flushText(i - 1)
            val start = i
            val inner = mutableListOf<String>()
            i++
            while (i < lines.size && lines[i].trim() != "$$") {
                inner.add(lines[i])
                i++
            }
            val end = i.coerceAtMost(lines.lastIndex)
            val raw = lines.subList(start, end + 1).joinToString("\n")
            result.add(DocSegment.LatexEmbed(start, end, inner.joinToString("\n"), raw))
            i++
            textStart = i
            continue
        }

        // 5. Standalone CAS image embed
        imgRegex.matchEntire(trimmed)?.let { m ->
            val target = m.groupValues[2].trim()
            val sha = renako.core.model.BlobRef.parseSha256(target)
            if (sha != null) {
                flushText(i - 1)
                result.add(DocSegment.ImageEmbed(i, i, m.groupValues[1], target, sha, lines[i]))
                i++
                textStart = i
                continue
            }
        }

        if (textBuf.isEmpty()) textStart = i
        textBuf.add(lines[i])
        i++
    }
    flushText(lines.lastIndex)
    if (result.isEmpty()) {
        result.add(DocSegment.TextFlow(0, 0, ""))
    }
    return result
}

private fun replaceLineRange(markdown: String, startLine: Int, endLine: Int, replacement: String): String {
    val lines = markdown.lines()
    val before = if (startLine > 0) lines.subList(0, startLine.coerceAtMost(lines.size)) else emptyList()
    val after = if (endLine + 1 < lines.size) lines.subList(endLine + 1, lines.size) else emptyList()
    return (before + replacement.lines() + after).joinToString("\n")
}

/**
 * 笺纸 (Folio) — True Typora / Obsidian Live Preview WYSIWYG editor:
 * - Prose flows continuously with cursor-aware syntax concealment (`LivePreviewVisualTransformation`)
 * - LaTeX formulas (`jlatexmath`), Mermaid diagrams, and CAS images render IN PLACE inline
 * - Click any formula/diagram to edit its source inline
 * - Pure lightweight Compose primitives + Lucide vector icons (zero Mochi widgets in document viewport)
 */
@Composable
fun FolioEditor(
    noteId: String,
    markdown: String,
    cas: ContentAddressedStore,
    onMarkdownChange: (String) -> Unit,
    onWikilinkClick: (String) -> Unit,
    onInsertImage: () -> Unit,
    onExportMarkdown: () -> Unit,
    contentFontFamily: FontFamily = FontFamily.Default,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val isDark = palette.isDark
    val bg = palette.surfaceContainerLowest
    val surface = palette.surfaceContainerLow
    val fg = palette.onSurface
    val fgMuted = palette.onSurfaceVariant
    val accent = palette.primary
    val codeBg = palette.surfaceContainerHigh
    val borderCol = palette.outlineVariant.copy(alpha = 0.55f)

    var viewMode by remember {
        val initial = runCatching {
            System.getProperty("renako.folioMode")?.let { FolioViewMode.valueOf(it.uppercase()) }
        }.getOrNull() ?: FolioViewMode.LIVE
        mutableStateOf(initial)
    }
    val blocks = remember(markdown) { ObsidianMarkdownParser.parseBlocks(markdown) }

    Column(modifier = modifier.fillMaxSize().background(bg)) {
        // Slim Lucide-icon Formatting & View Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceContainerHigh)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                FolioViewMode.entries.forEach { mode ->
                    val active = viewMode == mode
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) bg else Color.Transparent)
                            .clickable { viewMode = mode }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        MochiLucideIcon(name = mode.icon, size = 13.dp, tint = if (active) fg else fgMuted)
                        BasicText(
                            text = mode.label,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) fg else fgMuted,
                            ),
                        )
                    }
                }
            }

            Spacer(Modifier.width(4.dp))
            ToolIconChip("heading-2", "标题", fg, bg, borderCol) { onMarkdownChange(markdown.trimEnd() + "\n\n## 新标题\n") }
            ToolIconChip("check-square", "待办", fg, bg, borderCol) { onMarkdownChange(markdown.trimEnd() + "\n- [ ] 待办事项") }
            ToolIconChip("table", "表格", fg, bg, borderCol) {
                onMarkdownChange(markdown.trimEnd() + "\n\n| 列 1 | 列 2 |\n| --- | --- |\n| 值 A | 值 B |\n")
            }
            ToolIconChip("sigma", "LaTeX", Color(0xFF0D9488), bg, borderCol) {
                onMarkdownChange(markdown.trimEnd() + "\n\n$$\\int_{-\\infty}^{\\infty} e^{-x^2}\\,dx = \\sqrt{\\pi}$$\n")
            }
            ToolIconChip("git-branch", "Mermaid", accent, bg, borderCol) {
                onMarkdownChange(
                    markdown.trimEnd() + "\n\n```mermaid\nflowchart LR\n  A[笔记] --> B(Automerge CRDT)\n  B --> C{S3 / WebDAV}\n```\n"
                )
            }
            ToolIconChip("trending-up", "函数", accent, bg, borderCol) {
                onMarkdownChange(
                    markdown.trimEnd() + "\n\n```graph\ntitle: 三角函数与抛物线\nbounds: [-8, 5, 8, -5]\nelements:\n  - {type: slider, def: [[1, 3], [5, 3], [0.5, 2, 4]], att: {name: \"a\"}}\n  - {type: functiongraph, def: [\"f:a * Math.sin(x)\"], att: {name: \"a*sin(x)\"}}\n  - {type: functiongraph, def: [\"f:0.15 * x^2 - 2\"], att: {name: \"0.15x^2 - 2\"}}\n```\n"
                )
            }
            ToolIconChip("image", "图片", fg, bg, borderCol, onInsertImage)
            ToolIconChip("download", "导出", fgMuted, bg, borderCol, onExportMarkdown)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))

        // Main Editor Content
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (viewMode) {
                FolioViewMode.LIVE -> {
                    LivePreviewFlowDocument(
                        noteId = noteId,
                        markdown = markdown,
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        onMarkdownChange = onMarkdownChange,
                        onWikilinkClick = onWikilinkClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                FolioViewMode.SPLIT -> {
                    Row(modifier = Modifier.fillMaxSize()) {
                        PlainSourceEditor(
                            markdown = markdown,
                            onMarkdownChange = onMarkdownChange,
                            fg = fg,
                            fgMuted = fgMuted,
                            accent = accent,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        Box(Modifier.width(1.dp).fillMaxHeight().background(borderCol))
                        RenderedDocumentPane(
                            markdown = markdown,
                            blocks = blocks,
                            cas = cas,
                            isDark = isDark,
                            contentFontFamily = contentFontFamily,
                            onMarkdownChange = onMarkdownChange,
                            onWikilinkClick = onWikilinkClick,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
                FolioViewMode.PREVIEW -> {
                    RenderedDocumentPane(
                        markdown = markdown,
                        blocks = blocks,
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        onMarkdownChange = onMarkdownChange,
                        onWikilinkClick = onWikilinkClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                FolioViewMode.SOURCE -> {
                    PlainSourceEditor(
                        markdown = markdown,
                        onMarkdownChange = onMarkdownChange,
                        fg = fg,
                        fgMuted = fgMuted,
                        accent = accent,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/**
 * True Typora / Obsidian Live Preview:
 * Contiguous prose sections use `LivePreviewVisualTransformation` (hiding `#`, `**`, `[[`, etc. on inactive lines),
 * while LaTeX, Mermaid, and CAS images render IN PLACE inline and toggle to source on click!
 */
@Composable
private fun LivePreviewFlowDocument(
    noteId: String,
    markdown: String,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    onMarkdownChange: (String) -> Unit,
    onWikilinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val fg = palette.onSurface
    val fgMuted = palette.onSurfaceVariant
    val accent = palette.primary
    val codeBg = palette.surfaceContainerHigh
    val surface = palette.surfaceContainerLow
    val borderCol = palette.outlineVariant.copy(alpha = 0.55f)

    val segments = remember(markdown) { splitIntoLiveSegments(markdown) }
    var editingEmbedStartLine by remember(noteId) { mutableStateOf<Int?>(null) }
    val scroll = rememberScrollState()

    Box(
        modifier = modifier.verticalScroll(scroll),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 820.dp)
                .fillMaxWidth()
                .padding(horizontal = 40.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            segments.forEachIndexed { segIdx, seg ->
                when (seg) {
                    is DocSegment.TextFlow -> {
                        // Key by (noteId, segIdx) — NOT endLine! So pressing Enter to add a line
                        // NEVER resets TextFieldValue or jumps the cursor back to 0!
                        var tfv by remember(noteId, segIdx) { mutableStateOf(TextFieldValue(seg.text)) }
                        if (tfv.text != seg.text) {
                            val clampedSel = androidx.compose.ui.text.TextRange(
                                tfv.selection.start.coerceIn(0, seg.text.length),
                                tfv.selection.end.coerceIn(0, seg.text.length),
                            )
                            tfv = TextFieldValue(text = seg.text, selection = clampedSel)
                        }
                        val transformation = remember(tfv.selection, fg, fgMuted, accent, codeBg) {
                            LivePreviewVisualTransformation(
                                selection = tfv.selection,
                                textColor = fg,
                                syntaxMutedColor = fgMuted.copy(alpha = 0.45f),
                                accentColor = accent,
                                codeBgColor = codeBg,
                                mathColor = Color(0xFF0D9488),
                            )
                        }
                        Box(modifier = Modifier.fillMaxWidth()) {
                            if (tfv.text.isEmpty() && segments.size == 1) {
                                BasicText(
                                    text = "开始输入… 离开当前行时自动隐藏 Markdown 语法，支持 LaTeX 与 Mermaid 内联渲染",
                                    style = TextStyle(fontSize = 15.sp, color = fgMuted.copy(alpha = 0.6f)),
                                )
                            }
                            BasicTextField(
                                value = tfv,
                                onValueChange = { next ->
                                    tfv = next
                                    if (next.text != seg.text) {
                                        onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, next.text))
                                    }
                                },
                                visualTransformation = transformation,
                                textStyle = TextStyle(fontSize = 15.sp, lineHeight = 27.sp, color = fg, fontFamily = contentFontFamily),
                                cursorBrush = SolidColor(accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    is DocSegment.TaskListEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "待办列表",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated -> onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated)) },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                seg.items.forEach { task ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = (task.indentLevel * 20).dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        MochiCheckbox(
                                            checked = task.checked,
                                            onCheckedChange = {
                                                onMarkdownChange(ObsidianMarkdownParser.toggleTaskAtLine(markdown, task.lineIndex))
                                            },
                                        )
                                        BasicText(
                                            text = renderInline(task.text, accent, codeBg, onWikilinkClick),
                                            style = TextStyle(
                                                fontSize = 15.sp,
                                                lineHeight = 24.sp,
                                                color = if (task.checked) fgMuted else fg,
                                                textDecoration = if (task.checked) TextDecoration.LineThrough else TextDecoration.None,
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { editingEmbedStartLine = seg.startLine },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is DocSegment.TableEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "GFM 表格",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated -> onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated)) },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(1.dp, borderCol, RoundedCornerShape(8.dp))
                                    .clickable { editingEmbedStartLine = seg.startLine },
                            ) {
                                if (seg.headers.isNotEmpty()) {
                                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(codeBg)) {
                                        seg.headers.forEach { h ->
                                            Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 8.dp)) {
                                                BasicText(h, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg))
                                            }
                                        }
                                    }
                                }
                                seg.rows.forEach { r ->
                                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                        for (colIdx in 0 until maxOf(seg.headers.size, r.size)) {
                                            Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 7.dp)) {
                                                BasicText(r.getOrElse(colIdx) { "" }, style = TextStyle(fontSize = 13.sp, color = fg))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is DocSegment.CalloutEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "Callout 提示框",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated -> onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated)) },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.primaryContainer.copy(alpha = 0.35f))
                                    .border(1.dp, accent.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                                    .clickable { editingEmbedStartLine = seg.startLine }
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BasicText("${seg.kind.uppercase()} ${seg.title}", style = TextStyle(fontSize = 13.sp, color = accent, fontWeight = FontWeight.SemiBold))
                                BasicText(renderInline(seg.body, accent, codeBg, onWikilinkClick), style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = fg))
                            }
                        }
                    }
                    is DocSegment.CodeEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "代码块 (${seg.language.ifBlank { "text" }})",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated -> onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated)) },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(codeBg)
                                    .clickable { editingEmbedStartLine = seg.startLine }
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (seg.language.isNotBlank()) BasicText(seg.language, style = TextStyle(fontSize = 11.sp, color = fgMuted))
                                BasicText(seg.code, style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace, color = fg))
                            }
                        }
                    }
                    is DocSegment.LatexEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "LaTeX 公式",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated ->
                                    onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated))
                                },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Box(modifier = Modifier.clickable { editingEmbedStartLine = seg.startLine }) {
                                LatexBlockView(seg.expression, fg, isDark, surface, borderCol)
                            }
                        }
                    }
                    is DocSegment.MermaidEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "Mermaid 图表",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated ->
                                    onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated))
                                },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            Box(modifier = Modifier.clickable { editingEmbedStartLine = seg.startLine }) {
                                MermaidDiagramView(seg.source, isDark, accent)
                            }
                        }
                    }
                    is DocSegment.GraphEmbed -> {
                        if (editingEmbedStartLine == seg.startLine) {
                            InlineSourceEditBox(
                                label = "函数图像 (obsidian-graphs)",
                                raw = seg.raw,
                                fg = fg,
                                accent = accent,
                                bg = codeBg,
                                onSave = { updated ->
                                    onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, updated))
                                },
                                onDone = { editingEmbedStartLine = null },
                            )
                        } else {
                            FunctionGraphView(
                                source = seg.source,
                                isDark = isDark,
                                accent = accent,
                                onEditClick = { editingEmbedStartLine = seg.startLine },
                            )
                        }
                    }
                    is DocSegment.ImageEmbed -> {
                        CasImageEmbedView(
                            alt = seg.alt,
                            target = seg.target,
                            blobSha256 = seg.sha256,
                            cas = cas,
                            fgMuted = fgMuted,
                            surface = surface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineSourceEditBox(
    label: String,
    raw: String,
    fg: Color,
    accent: Color,
    bg: Color,
    onSave: (String) -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent))
            BasicText(
                text = "完成预览",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = accent),
                modifier = Modifier.clickable(onClick = onDone),
            )
        }
        BasicTextField(
            value = raw,
            onValueChange = onSave,
            textStyle = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace, color = fg),
            cursorBrush = SolidColor(accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PlainSourceEditor(
    markdown: String,
    onMarkdownChange: (String) -> Unit,
    fg: Color,
    fgMuted: Color,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val codeStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontFamily = FontFamily.Monospace, color = fg)
    val gutterStyle = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = fgMuted.copy(alpha = 0.55f))

    val lineStartOffsets = remember(markdown) {
        val offsets = ArrayList<Int>(64)
        offsets.add(0)
        for (idx in markdown.indices) {
            if (markdown[idx] == '\n') offsets.add(idx + 1)
        }
        offsets
    }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }

    Row(modifier = modifier.verticalScroll(vScroll).padding(vertical = 18.dp, horizontal = 14.dp)) {
        val layout = textLayout
        val gutterHeightDp = if (layout != null) with(density) { layout.size.height.toDp() } else (lineStartOffsets.size * 22).dp
        Box(
            modifier = Modifier
                .width(44.dp)
                .height(gutterHeightDp)
                .padding(end = 12.dp),
        ) {
            if (layout != null && layout.lineCount > 0) {
                val maxChar = markdown.length
                lineStartOffsets.forEachIndexed { lineIdx, startOffset ->
                    val safeOffset = startOffset.coerceIn(0, maxChar)
                    val visualLine = layout.getLineForOffset(safeOffset).coerceIn(0, layout.lineCount - 1)
                    val topPx = layout.getLineTop(visualLine)
                    val bottomPx = layout.getLineBottom(visualLine)
                    val lineHeightDp = with(density) { (bottomPx - topPx).coerceAtLeast(1f).toDp() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset { IntOffset(0, topPx.roundToInt()) }
                            .height(lineHeightDp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        BasicText(text = (lineIdx + 1).toString(), style = gutterStyle)
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    for (i in 1..maxOf(lineStartOffsets.size, 1)) {
                        BasicText(text = i.toString(), style = gutterStyle.copy(lineHeight = 22.sp))
                    }
                }
            }
        }
        Box(modifier = Modifier.weight(1f).horizontalScroll(hScroll)) {
            BasicTextField(
                value = markdown,
                onValueChange = onMarkdownChange,
                onTextLayout = { textLayout = it },
                textStyle = codeStyle,
                cursorBrush = SolidColor(accent),
                modifier = Modifier.widthIn(min = 640.dp),
            )
        }
    }
}

@Composable
private fun RenderedDocumentPane(
    markdown: String,
    blocks: List<MarkdownBlock>,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    onMarkdownChange: (String) -> Unit,
    onWikilinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val fg = palette.onSurface
    val fgMuted = palette.onSurfaceVariant
    val accent = palette.primary
    val codeBg = palette.surfaceContainerHigh
    val surface = palette.surfaceContainerLow
    val borderCol = palette.outlineVariant.copy(alpha = 0.55f)

    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.widthIn(max = 820.dp).fillMaxSize().padding(horizontal = 36.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(blocks, key = { idx, b -> "${b.lineIndex}-$idx-${b::class.simpleName}" }) { _, block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) { 1 -> 28.sp; 2 -> 22.sp; 3 -> 18.sp; else -> 16.sp }
                        BasicText(renderInline(block.text, accent, codeBg, onWikilinkClick), style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold, color = fg, lineHeight = size * 1.35f, fontFamily = contentFontFamily))
                    }
                    is MarkdownBlock.Paragraph -> {
                        BasicText(renderInline(block.text, accent, codeBg, onWikilinkClick), style = TextStyle(fontSize = 15.sp, lineHeight = 26.sp, color = fg, fontFamily = contentFontFamily))
                    }
                    is MarkdownBlock.TaskItem -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MochiCheckbox(
                                checked = block.checked,
                                onCheckedChange = { onMarkdownChange(ObsidianMarkdownParser.toggleTaskAtLine(markdown, block.lineIndex)) },
                            )
                            BasicText(
                                text = renderInline(block.text, accent, codeBg, onWikilinkClick),
                                style = TextStyle(
                                    fontSize = 15.sp,
                                    color = if (block.checked) fgMuted else fg,
                                    textDecoration = if (block.checked) TextDecoration.LineThrough else TextDecoration.None,
                                ),
                            )
                        }
                    }
                    is MarkdownBlock.BulletItem -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicText(block.ordinal?.let { "$it." } ?: "•", style = TextStyle(fontSize = 15.sp, color = accent, fontWeight = FontWeight.Bold))
                            BasicText(renderInline(block.text, accent, codeBg, onWikilinkClick), style = TextStyle(fontSize = 15.sp, lineHeight = 24.sp, color = fg))
                        }
                    }
                    is MarkdownBlock.Quote -> {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(surface).padding(12.dp)) {
                            Box(Modifier.width(3.dp).height(20.dp).background(accent))
                            Spacer(Modifier.width(10.dp))
                            BasicText(block.text, style = TextStyle(fontSize = 14.sp, color = fgMuted, fontStyle = FontStyle.Italic))
                        }
                    }
                    is MarkdownBlock.Callout -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.primaryContainer.copy(alpha = 0.35f))
                                .border(1.dp, accent.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            BasicText("${block.kind.uppercase()} ${block.title}", style = TextStyle(fontSize = 13.sp, color = accent, fontWeight = FontWeight.SemiBold))
                            BasicText(renderInline(block.body, accent, codeBg, onWikilinkClick), style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = fg))
                        }
                    }
                    is MarkdownBlock.CodeBlock -> {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(codeBg).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (block.language.isNotBlank()) BasicText(block.language, style = TextStyle(fontSize = 11.sp, color = fgMuted))
                            BasicText(block.code, style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace, color = fg))
                        }
                    }
                    is MarkdownBlock.LatexBlock -> LatexBlockView(block.expression, fg, isDark, surface, borderCol)
                    is MarkdownBlock.MermaidDiagram -> MermaidDiagramView(block.source, isDark, accent)
                    is MarkdownBlock.FunctionGraph -> FunctionGraphView(block.source, isDark, accent)
                    is MarkdownBlock.Table -> {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, borderCol, RoundedCornerShape(8.dp))) {
                            if (block.headers.isNotEmpty()) {
                                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(codeBg)) {
                                    block.headers.forEach { h ->
                                        Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 8.dp)) {
                                            BasicText(h, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg))
                                        }
                                    }
                                }
                            }
                            block.rows.forEach { r ->
                                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                                    r.forEach { cell ->
                                        Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 7.dp)) {
                                            BasicText(cell, style = TextStyle(fontSize = 13.sp, color = fg))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is MarkdownBlock.ImageEmbed -> CasImageEmbedView(block.alt, block.target, block.blobSha256, cas, fgMuted, surface)
                    is MarkdownBlock.Divider -> Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
                }
            }
        }
    }
}

@Composable
private fun LatexBlockView(
    expression: String,
    fg: Color,
    isDark: Boolean,
    surface: Color,
    borderCol: Color,
) {
    var rendered by remember(expression, isDark) { mutableStateOf<ImageBitmap?>(null) }
    val argb = fg.toArgb()
    LaunchedEffect(expression, argb) {
        rendered = withContext(Dispatchers.Default) {
            PlatformBridge.renderLatex(expression, fontSizePx = 28f, colorArgb = argb)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(surface)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = rendered
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = expression,
                contentScale = ContentScale.Fit,
                modifier = Modifier.height((bmp.height / 1.4f).coerceIn(28f, 120f).dp),
            )
        } else {
            BasicText(expression, style = TextStyle(fontSize = 14.sp, fontFamily = FontFamily.Monospace, color = fg))
        }
    }
}

@Composable
private fun CasImageEmbedView(
    alt: String,
    target: String,
    blobSha256: String?,
    cas: ContentAddressedStore,
    fgMuted: Color,
    surface: Color,
) {
    var bitmap by remember(blobSha256) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(blobSha256) {
        bitmap = withContext(Dispatchers.IO) {
            blobSha256?.let { hash -> cas.getBytes(hash)?.let { PlatformBridge.decodeImageBitmap(it) } }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(surface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bmp, contentDescription = alt, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(240.dp))
        } else {
            BasicText("CAS 图片: $target", style = TextStyle(fontSize = 12.sp, color = fgMuted))
        }
        BasicText(
            text = "${alt.ifBlank { "图片" }} (${blobSha256?.take(12) ?: ""})",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 11.sp, color = fgMuted),
        )
    }
}

@Composable
private fun ToolIconChip(icon: String, label: String, fg: Color, bg: Color, border: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MochiLucideIcon(name = icon, size = 13.dp, tint = fg)
        BasicText(label, style = TextStyle(fontSize = 12.sp, color = fg))
    }
}

private fun renderInline(
    raw: String,
    accentColor: Color,
    codeBg: Color,
    onWikilinkClick: (String) -> Unit,
) = buildAnnotatedString {
    val tokenRegex = Regex("(\\*\\*[^*]+\\*\\*|~~[^~]+~~|`[^`]+`|\\[\\[[^\\]]+\\]\\]|\\$[^$\\n]+\\$|\\*[^*]+\\*)")
    var lastIdx = 0
    for (m in tokenRegex.findAll(raw)) {
        if (m.range.first > lastIdx) append(raw.substring(lastIdx, m.range.first))
        val token = m.value
        when {
            token.startsWith("**") && token.endsWith("**") ->
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(token.removeSurrounding("**")) }
            token.startsWith("~~") && token.endsWith("~~") ->
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(token.removeSurrounding("~~")) }
            token.startsWith("`") && token.endsWith("`") ->
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(" ${token.removeSurrounding("`")} ") }
            token.startsWith("[[") && token.endsWith("]]") -> {
                val target = token.removeSurrounding("[[", "]]").substringBefore("|").substringBefore("#").trim()
                val label = token.removeSurrounding("[[", "]]").substringAfter("|", target)
                pushLink(
                    LinkAnnotation.Clickable(
                        tag = "wikilink",
                        styles = TextLinkStyles(
                            style = SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                        ),
                        linkInteractionListener = { onWikilinkClick(target) },
                    )
                )
                append(label)
                pop()
            }
            token.startsWith("$") && token.endsWith("$") ->
                withStyle(SpanStyle(color = Color(0xFF0D9488), fontFamily = FontFamily.Monospace)) { append(token.removeSurrounding("$")) }
            token.startsWith("*") && token.endsWith("*") ->
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(token.removeSurrounding("*")) }
            else -> append(token)
        }
        lastIdx = m.range.last + 1
    }
    if (lastIdx < raw.length) append(raw.substring(lastIdx))
}
