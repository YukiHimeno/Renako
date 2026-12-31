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
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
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
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import renako.core.cas.ContentAddressedStore
import renako.core.folio.MarkdownBlock
import renako.core.folio.ObsidianMarkdownParser
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToInt

private enum class FolioViewMode(val label: String) {
    LIVE("流式编辑"),
    PREVIEW("阅读模式"),
    SOURCE("源码"),
}

private sealed class ParsedRichBlock {
    abstract val slot: LiveBlockSlot

    data class Table(override val slot: LiveBlockSlot, val headers: List<String>, val rows: List<List<String>>) : ParsedRichBlock()
    data class Callout(override val slot: LiveBlockSlot, val kind: String, val title: String, val body: String) : ParsedRichBlock()
    data class Code(override val slot: LiveBlockSlot, val language: String, val code: String) : ParsedRichBlock()
    data class Latex(override val slot: LiveBlockSlot, val expression: String) : ParsedRichBlock()
    data class Mermaid(override val slot: LiveBlockSlot, val source: String) : ParsedRichBlock()
    data class Graph(override val slot: LiveBlockSlot, val source: String) : ParsedRichBlock()
    data class Image(override val slot: LiveBlockSlot, val alt: String, val target: String, val sha256: String?) : ParsedRichBlock()
}

private data class ParsedTaskLine(
    val lineIndex: Int,
    val startChar: Int,
    val endChar: Int,
    val checked: Boolean,
    val indentLevel: Int,
)

private data class ParsedInlineMath(
    val startChar: Int,
    val endChar: Int,
    val expression: String,
)

private fun parsePipeRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

private fun isTableSeparator(line: String): Boolean {
    val cells = parsePipeRow(line)
    return cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-{2,}:?$")) }
}

private data class DocumentLiveStructure(
    val lineStarts: IntArray,
    val richBlocks: List<ParsedRichBlock>,
    val taskLines: List<ParsedTaskLine>,
    val inlineMaths: List<ParsedInlineMath>,
)

private fun analyzeLiveDocument(markdown: String): DocumentLiveStructure {
    val lines = markdown.lines()
    val lineStarts = IntArray(lines.size)
    var off = 0
    for (idx in lines.indices) {
        lineStarts[idx] = off
        off += lines[idx].length + 1
    }
    fun lineEndChar(idx: Int): Int = lineStarts[idx] + lines[idx].length

    val richBlocks = mutableListOf<ParsedRichBlock>()
    val taskLines = mutableListOf<ParsedTaskLine>()
    val inlineMaths = mutableListOf<ParsedInlineMath>()

    val singleLineLatex = Regex("^\\$\\$(.+)\\$\\$$")
    val imgRegex = Regex("^!\\[([^\\]]*)\\]\\(([^)]+)\\)$")
    val calloutRegex = Regex("^>\\s*\\[!([a-zA-Z]+)\\]\\s*(.*)$")
    val taskRegex = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s+(.*)$")
    val inlineMathRegex = Regex("(?<!\\$)\\$([^$\\n]+)\\$(?!\\$)")

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // 1. Fenced code / mermaid / graph / math block
        if (trimmed.startsWith("```")) {
            val lang = trimmed.removePrefix("```").trim()
            val start = i
            val inner = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                inner.add(lines[i])
                i++
            }
            val end = i.coerceAtMost(lines.lastIndex)
            val body = inner.joinToString("\n")
            val sc = lineStarts[start]
            val ec = lineEndChar(end)
            when {
                lang.equals("mermaid", ignoreCase = true) -> {
                    richBlocks.add(ParsedRichBlock.Mermaid(LiveBlockSlot(start, end, sc, ec, 185f), body))
                }
                lang.equals("graph", ignoreCase = true) || lang.equals("functionplot", ignoreCase = true) || lang.equals("plot", ignoreCase = true) -> {
                    val hasSlider = body.contains("slider", ignoreCase = true)
                    richBlocks.add(ParsedRichBlock.Graph(LiveBlockSlot(start, end, sc, ec, if (hasSlider) 395f else 355f), body))
                }
                lang.equals("math", ignoreCase = true) || lang.equals("latex", ignoreCase = true) -> {
                    richBlocks.add(ParsedRichBlock.Latex(LiveBlockSlot(start, end, sc, ec, 90f), body))
                }
                else -> {
                    val estH = (inner.size.coerceAtLeast(1) * 21f + 56f).coerceIn(72f, 420f)
                    richBlocks.add(ParsedRichBlock.Code(LiveBlockSlot(start, end, sc, ec, estH), lang, body))
                }
            }
            i++
            continue
        }

        // 2. GFM Table
        if (trimmed.contains("|") && i + 1 < lines.size && isTableSeparator(lines[i + 1])) {
            val start = i
            val headers = parsePipeRow(lines[i])
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().contains("|") && lines[i].trim().isNotEmpty()) {
                rows.add(parsePipeRow(lines[i]))
                i++
            }
            val end = (i - 1).coerceAtLeast(start)
            val estH = ((rows.size + 1) * 38f + 16f).coerceAtLeast(80f)
            richBlocks.add(ParsedRichBlock.Table(LiveBlockSlot(start, end, lineStarts[start], lineEndChar(end), estH), headers, rows))
            continue
        }

        // 3. Obsidian Callout
        calloutRegex.matchEntire(trimmed)?.let { m ->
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
            val estVisualLines = bodyLines.sumOf { (it.length / 24 + 1) }.coerceAtLeast(1)
            val estH = (estVisualLines * 28f + 68f).coerceAtLeast(98f)
            richBlocks.add(
                ParsedRichBlock.Callout(
                    LiveBlockSlot(start, end, lineStarts[start], lineEndChar(end), estH),
                    kind,
                    title,
                    bodyLines.joinToString("\n"),
                )
            )
            continue
        }

        // 4. Display LaTeX $$...$$
        singleLineLatex.matchEntire(trimmed)?.let { m ->
            richBlocks.add(ParsedRichBlock.Latex(LiveBlockSlot(i, i, lineStarts[i], lineEndChar(i), 90f), m.groupValues[1].trim()))
            i++
            continue
        }
        if (trimmed == "$$") {
            val start = i
            val inner = mutableListOf<String>()
            i++
            while (i < lines.size && lines[i].trim() != "$$") {
                inner.add(lines[i])
                i++
            }
            val end = i.coerceAtMost(lines.lastIndex)
            richBlocks.add(ParsedRichBlock.Latex(LiveBlockSlot(start, end, lineStarts[start], lineEndChar(end), 96f), inner.joinToString("\n")))
            i++
            continue
        }

        // 5. Standalone CAS Image
        imgRegex.matchEntire(trimmed)?.let { m ->
            val target = m.groupValues[2].trim()
            val sha = renako.core.model.BlobRef.parseSha256(target)
            if (sha != null) {
                richBlocks.add(ParsedRichBlock.Image(LiveBlockSlot(i, i, lineStarts[i], lineEndChar(i), 275f), m.groupValues[1], target, sha))
                i++
                continue
            }
        }

        // 6. Task item line
        taskRegex.matchEntire(line)?.let { tm ->
            val indent = (tm.groupValues[1].length / 2).coerceIn(0, 4)
            val checked = tm.groupValues[2].equals("x", ignoreCase = true)
            taskLines.add(ParsedTaskLine(i, lineStarts[i], lineEndChar(i), checked, indent))
        }

        // 7. Inline LaTeX formulas ($...$)
        inlineMathRegex.findAll(line).forEach { m ->
            val expr = m.groupValues[1].trim()
            if (expr.isNotEmpty()) {
                inlineMaths.add(ParsedInlineMath(lineStarts[i] + m.range.first, lineStarts[i] + m.range.last + 1, expr))
            }
        }

        i++
    }

    return DocumentLiveStructure(lineStarts, richBlocks, taskLines, inlineMaths)
}

/**
 * Converts common LaTeX inline commands to crisp Unicode math typography as an instant fallback
 * on platforms without JLaTeXMath (e.g., Android).
 */
private fun prettifyInlineLatex(expr: String): String = expr
    .replace("\\alpha", "α").replace("\\beta", "β").replace("\\gamma", "γ")
    .replace("\\delta", "δ").replace("\\theta", "θ").replace("\\lambda", "λ")
    .replace("\\mu", "μ").replace("\\pi", "π").replace("\\sigma", "σ").replace("\\omega", "ω")
    .replace("\\Delta", "Δ").replace("\\Sigma", "Σ").replace("\\Omega", "Ω")
    .replace("\\infty", "∞").replace("\\sum", "∑").replace("\\prod", "∏").replace("\\int", "∫")
    .replace("\\sqrt", "√").replace("\\pm", "±").replace("\\times", "×").replace("\\div", "÷")
    .replace("\\le", "≤").replace("\\ge", "≥").replace("\\neq", "≠").replace("\\approx", "≈")
    .replace("\\to", "→").replace("\\Rightarrow", "⇒").replace("\\in", "∈")
    .replace("^2", "²").replace("^3", "³")

/**
 * 笺纸 (Folio) — True Single-Document Continuous Live Preview Editor.
 *
 * - ONE unified `BasicTextField` across the entire note (zero block-mode traps!).
 * - Arrow keys enter & exit every Table, Callout, Code, LaTeX, Mermaid, Graph, Task, and Inline Math seamlessly.
 * - Moving the cursor out of any block immediately collapses it back to its exact Reading-Mode rendered view.
 * - Toolbar insert actions always insert at the active cursor selection, never blindly at the end.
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
    jumpToLineRequest: Pair<Int, Long>? = null,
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

    // Single unified TextFieldValue shared across Live & Source modes so cursor position is ALWAYS preserved!
    var tfv by remember(noteId) { mutableStateOf(TextFieldValue(markdown)) }
    if (tfv.text != markdown) {
        val clampedStart = tfv.selection.start.coerceIn(0, markdown.length)
        val clampedEnd = tfv.selection.end.coerceIn(0, markdown.length)
        tfv = TextFieldValue(text = markdown, selection = TextRange(clampedStart, clampedEnd))
    }

    val focusRequester = remember { FocusRequester() }

    fun insertAtCursor(snippet: String, cursorOffsetInside: Int = snippet.length) {
        val text = tfv.text
        val start = minOf(tfv.selection.start, tfv.selection.end).coerceIn(0, text.length)
        val end = maxOf(tfv.selection.start, tfv.selection.end).coerceIn(0, text.length)
        val newText = text.substring(0, start) + snippet + text.substring(end)
        val newCursor = (start + cursorOffsetInside).coerceIn(0, newText.length)
        tfv = TextFieldValue(text = newText, selection = TextRange(newCursor))
        onMarkdownChange(newText)
        runCatching { focusRequester.requestFocus() }
    }

    val blocks = remember(markdown) { ObsidianMarkdownParser.parseBlocks(markdown) }
    val modeLabels = remember { persistentListOf("流式编辑", "阅读模式", "源码") }
    val modeIdx = FolioViewMode.entries.indexOf(viewMode).coerceAtLeast(0)

    Column(modifier = modifier.fillMaxSize().background(bg)) {
        // Unified Mochi Toolbar (zero duplicate actions; inserts at exact cursor position!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MochiSegmentedControl(
                selectedIndex = modeIdx,
                onSelect = { idx -> viewMode = FolioViewMode.entries[idx] },
                items = modeLabels,
                modifier = Modifier.width(220.dp),
            )

            Spacer(Modifier.width(4.dp))
            ToolIconButton("heading-2", "标题", fg) { insertAtCursor("\n## ", 4) }
            ToolIconButton("check-square", "待办", fg) { insertAtCursor("\n- [ ] ", 7) }
            ToolIconButton("table", "表格", fg) { insertAtCursor("\n| 列 1 | 列 2 |\n| --- | --- |\n| 值 A | 值 B |\n") }
            ToolIconButton("sigma", "行内公式", Color(0xFF0D9488)) { insertAtCursor("\$E = mc^2\$", 9) }
            ToolIconButton("square-function", "块公式", Color(0xFF0D9488)) { insertAtCursor("\n\$\$\\int_0^1 x^2\\,dx\$\$\n") }
            ToolIconButton("git-branch", "Mermaid", accent) {
                insertAtCursor("\n```mermaid\nflowchart LR\n  A[笔记] --> B(Automerge CRDT)\n  B --> C{S3 / WebDAV}\n```\n")
            }
            ToolIconButton("trending-up", "函数", accent) {
                insertAtCursor("\n```graph\ntitle: 函数图像\nbounds: [-8, 5, 8, -5]\nelements:\n  - {type: slider, def: [[1, 3], [5, 3], [0.5, 2, 4]], att: {name: \"a\"}}\n  - {type: functiongraph, def: [\"f:a * Math.sin(x)\"], att: {name: \"a*sin(x)\"}}\n```\n")
            }
            ToolIconButton("image", "图片", fg, onInsertImage)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))

        // Main Editor Viewport
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (viewMode) {
                FolioViewMode.LIVE -> {
                    SingleFieldLivePreview(
                        tfv = tfv,
                        onTfvChange = { next ->
                            val textChanged = next.text != tfv.text
                            tfv = next
                            if (textChanged) onMarkdownChange(next.text)
                        },
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        focusRequester = focusRequester,
                        jumpToLineRequest = jumpToLineRequest,
                        onMarkdownMutate = { updated ->
                            val clamped = tfv.selection.start.coerceIn(0, updated.length)
                            tfv = TextFieldValue(updated, TextRange(clamped))
                            onMarkdownChange(updated)
                        },
                        onWikilinkClick = onWikilinkClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                FolioViewMode.PREVIEW -> {
                    RenderedDocumentPane(
                        markdown = markdown,
                        blocks = blocks,
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        jumpToLineRequest = jumpToLineRequest,
                        onMarkdownChange = onMarkdownChange,
                        onWikilinkClick = onWikilinkClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                FolioViewMode.SOURCE -> {
                    PlainSourceEditor(
                        tfv = tfv,
                        onTfvChange = { next ->
                            val textChanged = next.text != tfv.text
                            tfv = next
                            if (textChanged) onMarkdownChange(next.text)
                        },
                        focusRequester = focusRequester,
                        jumpToLineRequest = jumpToLineRequest,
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
 * True Obsidian/Typora-style Single-Field Continuous Live Preview:
 * - ONE BasicTextField holds the entire Markdown document (arrow keys never get trapped!)
 * - Inactive rich blocks (Table, Callout, Code, LaTeX, Mermaid, FunctionGraph, CAS Image)
 *   reserve exact vertical height inside the text layout and render the EXACT SAME widgets
 *   as Reading Mode directly over their reserved slot.
 * - Moving the cursor into any block via arrow keys or clicking immediately reveals its raw
 *   source; moving the cursor out immediately restores rendered preview.
 */
@Composable
private fun SingleFieldLivePreview(
    tfv: TextFieldValue,
    onTfvChange: (TextFieldValue) -> Unit,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    focusRequester: FocusRequester,
    jumpToLineRequest: Pair<Int, Long>?,
    onMarkdownMutate: (String) -> Unit,
    onWikilinkClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val density = LocalDensity.current
    val fg = palette.onSurface
    val fgMuted = palette.onSurfaceVariant
    val accent = palette.primary
    val codeBg = palette.surfaceContainerHigh
    val surface = palette.surfaceContainerLow
    val borderCol = palette.outlineVariant.copy(alpha = 0.55f)
    val mathColor = Color(0xFF0D9488)

    val structure = remember(tfv.text) { analyzeLiveDocument(tfv.text) }
    val scroll = rememberScrollState()
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }

    // Handle clickable TOC jump from Inspector
    LaunchedEffect(jumpToLineRequest) {
        val targetLine = jumpToLineRequest?.first ?: return@LaunchedEffect
        val offset = structure.lineStarts.getOrNull(targetLine.coerceIn(0, (structure.lineStarts.size - 1).coerceAtLeast(0))) ?: 0
        onTfvChange(tfv.copy(selection = TextRange(offset.coerceIn(0, tfv.text.length))))
        val layout = textLayout
        if (layout != null && layout.lineCount > 0) {
            val vLine = layout.getLineForOffset(offset.coerceIn(0, tfv.text.length)).coerceIn(0, layout.lineCount - 1)
            val yPx = layout.getLineTop(vLine).roundToInt().coerceAtLeast(0)
            scroll.animateScrollTo(yPx)
        }
    }

    val selStart = minOf(tfv.selection.start, tfv.selection.end).coerceIn(0, tfv.text.length)
    val selEnd = maxOf(tfv.selection.start, tfv.selection.end).coerceIn(0, tfv.text.length)

    val slots = remember(structure) { structure.richBlocks.map { it.slot } }
    val transformation = remember(tfv.selection, slots, fg, fgMuted, accent, codeBg) {
        LivePreviewVisualTransformation(
            selection = tfv.selection,
            textColor = fg,
            syntaxMutedColor = fgMuted.copy(alpha = 0.5f),
            accentColor = accent,
            codeBgColor = codeBg,
            mathColor = mathColor,
            richBlocks = slots,
        )
    }

    fun jumpCursorTo(charOffset: Int) {
        val safe = charOffset.coerceIn(0, tfv.text.length)
        onTfvChange(tfv.copy(selection = TextRange(safe)))
        runCatching { focusRequester.requestFocus() }
    }

    Box(
        modifier = modifier.verticalScroll(scroll),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 820.dp)
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 24.dp),
        ) {
            if (tfv.text.isEmpty()) {
                BasicText(
                    text = "开始输入… 支持流式所见即所得、行内/块级 LaTeX、Mermaid 与函数图像",
                    style = TextStyle(fontSize = 15.sp, color = fgMuted.copy(alpha = 0.6f), fontFamily = contentFontFamily),
                )
            }

            // 1. THE SINGLE CONTINUOUS TEXT FIELD (arrow keys traverse the whole document seamlessly!)
            BasicTextField(
                value = tfv,
                onValueChange = onTfvChange,
                onTextLayout = { textLayout = it },
                visualTransformation = transformation,
                textStyle = TextStyle(fontSize = 15.sp, lineHeight = 27.sp, color = fg, fontFamily = contentFontFamily),
                cursorBrush = SolidColor(accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )

            // 2. INACTIVE RICH BLOCK OVERLAYS (positioned over their exact reserved slots; identical to Reading Mode!)
            val layout = textLayout
            if (layout != null && layout.lineCount > 0) {
                val maxChar = tfv.text.length

                // 2a. Rich Blocks (Table, Callout, Code, Block LaTeX, Mermaid, Graph, CAS Image)
                structure.richBlocks.forEach { block ->
                    val slot = block.slot
                    val isActive = selStart <= slot.endChar && selEnd >= slot.startChar
                    if (!isActive) {
                        val vStart = layout.getLineForOffset(slot.startChar.coerceIn(0, maxChar)).coerceIn(0, layout.lineCount - 1)
                        val vEnd = layout.getLineForOffset(slot.endChar.coerceIn(0, maxChar)).coerceIn(0, layout.lineCount - 1)
                        val topPx = layout.getLineTop(vStart)
                        val bottomPx = layout.getLineBottom(vEnd)
                        val slotHeightDp = with(density) { (bottomPx - topPx).coerceAtLeast(32f).toDp() }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(0, topPx.roundToInt()) }
                                .height(slotHeightDp)
                                .background(palette.surfaceContainerLowest),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            when (block) {
                                is ParsedRichBlock.Table -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        FolioTableCard(block.headers, block.rows, fg, codeBg, borderCol)
                                    }
                                }
                                is ParsedRichBlock.Callout -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        FolioCalloutCard(block.kind, block.title, block.body, fg, accent, codeBg, palette.primaryContainer, contentFontFamily, onWikilinkClick)
                                    }
                                }
                                is ParsedRichBlock.Code -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        FolioCodeCard(block.language, block.code, fg, fgMuted, codeBg)
                                    }
                                }
                                is ParsedRichBlock.Latex -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        LatexBlockView(block.expression, fg, isDark, surface, borderCol)
                                    }
                                }
                                is ParsedRichBlock.Mermaid -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        MermaidDiagramView(block.source, isDark, accent)
                                    }
                                }
                                is ParsedRichBlock.Graph -> {
                                    FunctionGraphView(
                                        source = block.source,
                                        isDark = isDark,
                                        accent = accent,
                                        onEditClick = { jumpCursorTo(slot.startChar) },
                                    )
                                }
                                is ParsedRichBlock.Image -> {
                                    Box(Modifier.fillMaxWidth().clickable { jumpCursorTo(slot.startChar) }) {
                                        CasImageEmbedView(block.alt, block.target, block.sha256, cas, fgMuted, surface)
                                    }
                                }
                            }
                        }
                    }
                }

                // 2b. Interactive MochiCheckboxes on inactive task lines
                structure.taskLines.forEach { task ->
                    val isLineActive = selStart <= task.endChar && selEnd >= task.startChar
                    if (!isLineActive) {
                        val vLine = layout.getLineForOffset(task.startChar.coerceIn(0, maxChar)).coerceIn(0, layout.lineCount - 1)
                        val topPx = layout.getLineTop(vLine)
                        val bottomPx = layout.getLineBottom(vLine)
                        val hDp = with(density) { (bottomPx - topPx).coerceAtLeast(22f).toDp() }
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(0, topPx.roundToInt()) }
                                .padding(start = (task.indentLevel * 18).dp)
                                .height(hDp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            MochiCheckbox(
                                checked = task.checked,
                                onCheckedChange = {
                                    onMarkdownMutate(ObsidianMarkdownParser.toggleTaskAtLine(tfv.text, task.lineIndex))
                                },
                            )
                        }
                    }
                }

                // 2c. Inline LaTeX rendered bitmaps on inactive $...$ tokens (Desktop JLaTeXMath)
                structure.inlineMaths.forEach { math ->
                    val cursorInside = selStart <= math.endChar && selEnd >= math.startChar
                    if (!cursorInside && math.startChar < maxChar && math.endChar <= maxChar) {
                        val boxStart = layout.getBoundingBox(math.startChar)
                        val boxEnd = layout.getBoundingBox((math.endChar - 1).coerceAtLeast(math.startChar))
                        // Only overlay single-line inline math spans
                        if (kotlin.math.abs(boxStart.top - boxEnd.top) < 8f) {
                            InlineLatexOverlay(
                                expression = math.expression,
                                fg = fg,
                                bg = palette.surfaceContainerLowest,
                                isDark = isDark,
                                leftPx = boxStart.left,
                                topPx = boxStart.top,
                                widthPx = (boxEnd.right - boxStart.left).coerceAtLeast(20f),
                                heightPx = (boxStart.bottom - boxStart.top).coerceAtLeast(18f),
                                onClick = { jumpCursorTo(math.startChar + 1) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineLatexOverlay(
    expression: String,
    fg: Color,
    bg: Color,
    isDark: Boolean,
    leftPx: Float,
    topPx: Float,
    widthPx: Float,
    heightPx: Float,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    val argb = fg.toArgb()
    var rendered by remember(expression, argb) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(expression, argb) {
        rendered = withContext(Dispatchers.Default) {
            PlatformBridge.renderLatex(expression, fontSizePx = 19f, colorArgb = argb)
        }
    }
    val bmp = rendered ?: return
    val wDp = with(density) { widthPx.toDp() }
    val hDp = with(density) { heightPx.toDp() }
    Box(
        modifier = Modifier
            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
            .widthIn(min = wDp)
            .height(hDp)
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Image(
            bitmap = bmp,
            contentDescription = expression,
            contentScale = ContentScale.Fit,
            modifier = Modifier.height(hDp),
        )
    }
}

@Composable
private fun PlainSourceEditor(
    tfv: TextFieldValue,
    onTfvChange: (TextFieldValue) -> Unit,
    focusRequester: FocusRequester,
    jumpToLineRequest: Pair<Int, Long>?,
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

    val lineStartOffsets = remember(tfv.text) {
        val offsets = ArrayList<Int>(64)
        offsets.add(0)
        for (idx in tfv.text.indices) {
            if (tfv.text[idx] == '\n') offsets.add(idx + 1)
        }
        offsets
    }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }

    LaunchedEffect(jumpToLineRequest) {
        val targetLine = jumpToLineRequest?.first ?: return@LaunchedEffect
        val offset = lineStartOffsets.getOrNull(targetLine.coerceIn(0, (lineStartOffsets.size - 1).coerceAtLeast(0))) ?: 0
        onTfvChange(tfv.copy(selection = TextRange(offset.coerceIn(0, tfv.text.length))))
        val layout = textLayout
        if (layout != null && layout.lineCount > 0) {
            val vLine = layout.getLineForOffset(offset.coerceIn(0, tfv.text.length)).coerceIn(0, layout.lineCount - 1)
            vScroll.animateScrollTo(layout.getLineTop(vLine).roundToInt().coerceAtLeast(0))
        }
    }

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
                val maxChar = tfv.text.length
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
            }
        }
        Box(modifier = Modifier.weight(1f).horizontalScroll(hScroll)) {
            BasicTextField(
                value = tfv,
                onValueChange = onTfvChange,
                onTextLayout = { textLayout = it },
                textStyle = codeStyle,
                cursorBrush = SolidColor(accent),
                modifier = Modifier.widthIn(min = 640.dp).focusRequester(focusRequester),
            )
        }
    }
}

/**
 * Reading Mode — uses the EXACT SAME `FolioTableCard`, `FolioCalloutCard`, `FolioCodeCard`,
 * `LatexBlockView`, `MermaidDiagramView`, `FunctionGraphView`, `MochiCheckbox`, and inline math
 * typography as Live Preview so both modes look visually identical!
 */
@Composable
private fun RenderedDocumentPane(
    markdown: String,
    blocks: List<MarkdownBlock>,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    jumpToLineRequest: Pair<Int, Long>?,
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
    val listState = rememberLazyListState()

    LaunchedEffect(jumpToLineRequest) {
        val targetLine = jumpToLineRequest?.first ?: return@LaunchedEffect
        val idx = blocks.indexOfFirst { it.lineIndex >= targetLine }.coerceAtLeast(0)
        if (blocks.isNotEmpty()) listState.animateScrollToItem(idx)
    }

    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = 820.dp).fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(blocks, key = { idx, b -> "${b.lineIndex}-$idx-${b::class.simpleName}" }) { _, block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) { 1 -> 28.sp; 2 -> 22.sp; 3 -> 18.sp; else -> 16.sp }
                        RichInlineText(
                            raw = block.text,
                            style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold, color = fg, lineHeight = size * 1.4f, fontFamily = contentFontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = onWikilinkClick,
                        )
                    }
                    is MarkdownBlock.Paragraph -> {
                        RichInlineText(
                            raw = block.text,
                            style = TextStyle(fontSize = 15.sp, lineHeight = 27.sp, color = fg, fontFamily = contentFontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = onWikilinkClick,
                        )
                    }
                    is MarkdownBlock.TaskItem -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MochiCheckbox(
                                checked = block.checked,
                                onCheckedChange = { onMarkdownChange(ObsidianMarkdownParser.toggleTaskAtLine(markdown, block.lineIndex)) },
                            )
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(
                                    fontSize = 15.sp,
                                    lineHeight = 25.sp,
                                    color = if (block.checked) fgMuted else fg,
                                    textDecoration = if (block.checked) TextDecoration.LineThrough else TextDecoration.None,
                                    fontFamily = contentFontFamily,
                                ),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = if (block.checked) fgMuted else fg,
                                onWikilinkClick = onWikilinkClick,
                            )
                        }
                    }
                    is MarkdownBlock.BulletItem -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicText(block.ordinal?.let { "$it." } ?: "•", style = TextStyle(fontSize = 15.sp, color = accent, fontWeight = FontWeight.Bold))
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(fontSize = 15.sp, lineHeight = 25.sp, color = fg, fontFamily = contentFontFamily),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = fg,
                                onWikilinkClick = onWikilinkClick,
                            )
                        }
                    }
                    is MarkdownBlock.Quote -> {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(surface).padding(12.dp)) {
                            Box(Modifier.width(3.dp).height(20.dp).background(accent))
                            Spacer(Modifier.width(10.dp))
                            BasicText(block.text, style = TextStyle(fontSize = 14.sp, color = fgMuted, fontStyle = FontStyle.Italic, fontFamily = contentFontFamily))
                        }
                    }
                    is MarkdownBlock.Callout -> FolioCalloutCard(block.kind, block.title, block.body, fg, accent, codeBg, palette.primaryContainer, contentFontFamily, onWikilinkClick)
                    is MarkdownBlock.CodeBlock -> FolioCodeCard(block.language, block.code, fg, fgMuted, codeBg)
                    is MarkdownBlock.LatexBlock -> LatexBlockView(block.expression, fg, isDark, surface, borderCol)
                    is MarkdownBlock.MermaidDiagram -> MermaidDiagramView(block.source, isDark, accent)
                    is MarkdownBlock.FunctionGraph -> FunctionGraphView(block.source, isDark, accent)
                    is MarkdownBlock.Table -> FolioTableCard(block.headers, block.rows, fg, codeBg, borderCol)
                    is MarkdownBlock.ImageEmbed -> CasImageEmbedView(block.alt, block.target, block.blobSha256, cas, fgMuted, surface)
                    is MarkdownBlock.Divider -> Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
                }
            }
        }
    }
}

// ==================== Shared Rendered Cards (Used identically by Live Preview & Reading Mode) ====================

@Composable
private fun FolioTableCard(
    headers: List<String>,
    rows: List<List<String>>,
    fg: Color,
    codeBg: Color,
    borderCol: Color,
) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, borderCol, RoundedCornerShape(8.dp))) {
        if (headers.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(codeBg)) {
                headers.forEach { h ->
                    Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 8.dp)) {
                        BasicText(h, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg))
                    }
                }
            }
        }
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                for (colIdx in 0 until maxOf(headers.size, r.size)) {
                    Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 7.dp)) {
                        BasicText(r.getOrElse(colIdx) { "" }, style = TextStyle(fontSize = 13.sp, color = fg))
                    }
                }
            }
        }
    }
}

@Composable
private fun FolioCalloutCard(
    kind: String,
    title: String,
    body: String,
    fg: Color,
    accent: Color,
    codeBg: Color,
    containerBg: Color,
    fontFamily: FontFamily,
    onWikilinkClick: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(containerBg.copy(alpha = 0.35f))
            .border(1.dp, accent.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText("${kind.uppercase()} $title", style = TextStyle(fontSize = 13.sp, color = accent, fontWeight = FontWeight.SemiBold))
        RichInlineText(
            raw = body,
            style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = fg, fontFamily = fontFamily),
            accentColor = accent,
            codeBg = codeBg,
            fg = fg,
            onWikilinkClick = onWikilinkClick,
        )
    }
}

@Composable
private fun FolioCodeCard(
    language: String,
    code: String,
    fg: Color,
    fgMuted: Color,
    codeBg: Color,
) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(codeBg).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (language.isNotBlank()) BasicText(language, style = TextStyle(fontSize = 11.sp, color = fgMuted))
        BasicText(code, style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace, color = fg))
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
                modifier = Modifier.height((bmp.height / 1.4f).coerceIn(28f, 72f).dp),
            )
        } else {
            BasicText(
                prettifyInlineLatex(expression),
                style = TextStyle(fontSize = 16.sp, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, color = fg),
            )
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
            Image(bmp, contentDescription = alt, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(230.dp))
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
private fun ToolIconButton(icon: String, label: String, tint: Color, onClick: () -> Unit) {
    MochiIconButton(onClick = onClick) {
        MochiLucideIcon(name = icon, size = 15.dp, tint = tint, contentDescription = label)
    }
}

@Composable
private fun RichInlineText(
    raw: String,
    style: TextStyle,
    accentColor: Color,
    codeBg: Color,
    fg: Color,
    onWikilinkClick: (String) -> Unit,
) {
    val argb = fg.toArgb()
    val tokenRegex = remember {
        Regex("(\\*\\*[^*]+\\*\\*|~~[^~]+~~|`[^`]+`|\\[\\[[^\\]]+\\]\\]|\\$[^$\\n]+\\$|\\*[^*]+\\*)")
    }
    val inlineMap = mutableMapOf<String, InlineTextContent>()
    var mathIdx = 0

    val annotated = buildAnnotatedString {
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
                token.startsWith("$") && token.endsWith("$") -> {
                    val expr = token.removeSurrounding("$").trim()
                    val bmp = PlatformBridge.renderLatex(expr, fontSizePx = 19f, colorArgb = argb)
                    if (bmp != null) {
                        val id = "math_${mathIdx++}"
                        val widthSp = (bmp.width * 0.72f).coerceIn(18f, 360f).sp
                        val heightSp = (bmp.height * 0.72f).coerceIn(18f, 44f).sp
                        inlineMap[id] = InlineTextContent(
                            Placeholder(width = widthSp, height = heightSp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter)
                        ) {
                            Image(bitmap = bmp, contentDescription = expr, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        }
                        appendInlineContent(id, expr)
                    } else {
                        withStyle(SpanStyle(color = Color(0xFF0D9488), fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic)) {
                            append(prettifyInlineLatex(expr))
                        }
                    }
                }
                token.startsWith("*") && token.endsWith("*") ->
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(token.removeSurrounding("*")) }
                else -> append(token)
            }
            lastIdx = m.range.last + 1
        }
        if (lastIdx < raw.length) append(raw.substring(lastIdx))
    }

    BasicText(text = annotated, style = style, inlineContent = inlineMap)
}
