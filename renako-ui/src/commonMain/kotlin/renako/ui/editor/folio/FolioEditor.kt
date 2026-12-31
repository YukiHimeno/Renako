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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import androidx.compose.ui.text.style.BaselineShift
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
import renako.core.folio.NetworkImageLoader
import renako.core.folio.ObsidianMarkdownParser
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToInt

private enum class FolioViewMode(val label: String) {
    LIVE("流式编辑"),
    PREVIEW("阅读模式"),
    SOURCE("源码"),
}

private sealed class DocSegment {
    abstract val startLine: Int
    abstract val endLine: Int
    abstract val raw: String

    data class TextFlow(override val startLine: Int, override val endLine: Int, override val raw: String) : DocSegment()
    data class TableEmbed(override val startLine: Int, override val endLine: Int, val headers: List<String>, val rows: List<List<String>>, override val raw: String) : DocSegment()
    data class CalloutEmbed(override val startLine: Int, override val endLine: Int, val kind: String, val title: String, val body: String, override val raw: String) : DocSegment()
    data class CodeEmbed(override val startLine: Int, override val endLine: Int, val language: String, val code: String, override val raw: String) : DocSegment()
    data class LatexEmbed(override val startLine: Int, override val endLine: Int, val expression: String, override val raw: String) : DocSegment()
    data class MermaidEmbed(override val startLine: Int, override val endLine: Int, val source: String, override val raw: String) : DocSegment()
    data class GraphEmbed(override val startLine: Int, override val endLine: Int, val source: String, override val raw: String) : DocSegment()
    data class ImageEmbed(override val startLine: Int, override val endLine: Int, val alt: String, val target: String, val sha256: String?, override val raw: String) : DocSegment()
}

private fun parsePipeRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

private fun isTableSeparator(line: String): Boolean {
    val cells = parsePipeRow(line)
    return cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-{2,}:?$")) }
}

/**
 * Splits Markdown into continuous [DocSegment.TextFlow] sections (which include headings,
 * paragraphs, lists, tasks `- [ ]`, quotes, horizontal rules, links, inline math) and
 * true visual embeds (Tables, Callouts, Code, Block LaTeX, Mermaid, Function Graphs, Images).
 *
 * Notice: Tasks `- [ ]` stay inside [DocSegment.TextFlow] so typing/Enter/Backspace across
 * prose and todo lists is 100% continuous and NEVER loses focus!
 */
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

    var i = 0
    while (i < lines.size) {
        val trimmed = lines[i].trim()

        // 1. Fenced code / mermaid / graph / math block (only split if properly closed with ```)
        if (trimmed.startsWith("```")) {
            val lang = trimmed.removePrefix("```").trim()
            val start = i
            var closeIdx = -1
            var j = i + 1
            while (j < lines.size) {
                if (lines[j].trim().startsWith("```")) {
                    closeIdx = j
                    break
                }
                j++
            }
            if (closeIdx != -1) {
                flushText(start - 1)
                val body = lines.subList(start + 1, closeIdx).joinToString("\n")
                val raw = lines.subList(start, closeIdx + 1).joinToString("\n")
                when {
                    lang.equals("mermaid", ignoreCase = true) -> result.add(DocSegment.MermaidEmbed(start, closeIdx, body, raw))
                    lang.equals("graph", ignoreCase = true) || lang.equals("functionplot", ignoreCase = true) || lang.equals("plot", ignoreCase = true) ->
                        result.add(DocSegment.GraphEmbed(start, closeIdx, body, raw))
                    lang.equals("math", ignoreCase = true) || lang.equals("latex", ignoreCase = true) ->
                        result.add(DocSegment.LatexEmbed(start, closeIdx, body, raw))
                    else -> result.add(DocSegment.CodeEmbed(start, closeIdx, lang, body, raw))
                }
                i = closeIdx + 1
                textStart = i
                continue
            }
        }

        // 2. GFM Table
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
            result.add(DocSegment.TableEmbed(start, end, headers, rows, lines.subList(start, end + 1).joinToString("\n")))
            textStart = i
            continue
        }

        // 3. Obsidian Callout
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
            result.add(DocSegment.CalloutEmbed(start, end, kind, title, bodyLines.joinToString("\n"), lines.subList(start, end + 1).joinToString("\n")))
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
            var closeIdx = -1
            var j = i + 1
            while (j < lines.size) {
                if (lines[j].trim() == "$$") {
                    closeIdx = j
                    break
                }
                j++
            }
            if (closeIdx != -1) {
                flushText(i - 1)
                val body = lines.subList(i + 1, closeIdx).joinToString("\n")
                val raw = lines.subList(i, closeIdx + 1).joinToString("\n")
                result.add(DocSegment.LatexEmbed(i, closeIdx, body, raw))
                i = closeIdx + 1
                textStart = i
                continue
            }
        }

        // 5. Standalone Image (BOTH network https://... AND local CAS renako-blob://...)
        imgRegex.matchEntire(trimmed)?.let { m ->
            val target = m.groupValues[2].trim()
            val sha = renako.core.model.BlobRef.parseSha256(target)
            flushText(i - 1)
            result.add(DocSegment.ImageEmbed(i, i, m.groupValues[1], target, sha, lines[i]))
            i++
            textStart = i
            continue
        }

        if (textBuf.isEmpty()) textStart = i
        textBuf.add(lines[i])
        i++
    }
    flushText(lines.lastIndex)
    if (result.isEmpty()) result.add(DocSegment.TextFlow(0, 0, ""))
    return result
}

private fun replaceLineRange(markdown: String, startLine: Int, endLine: Int, replacement: String): String {
    val lines = markdown.lines()
    val before = if (startLine > 0) lines.subList(0, startLine.coerceAtMost(lines.size)) else emptyList()
    val after = if (endLine + 1 < lines.size) lines.subList(endLine + 1, lines.size) else emptyList()
    return (before + replacement.lines() + after).joinToString("\n")
}

internal fun prettifyInlineLatex(expr: String): String {
    var s = expr.trim()
    val fracRegex = Regex("\\\\frac\\{([^{}]+)\\}\\{([^{}]+)\\}")
    s = fracRegex.replace(s) { m ->
        val a = m.groupValues[1].trim()
        val b = m.groupValues[2].trim()
        when ("$a/$b") {
            "1/2" -> "½"
            "1/3" -> "⅓"
            "2/3" -> "⅔"
            "1/4" -> "¼"
            "3/4" -> "¾"
            else -> "$a/$b"
        }
    }
    s = Regex("\\\\sqrt\\{([^{}]+)\\}").replace(s) { m -> "√(${m.groupValues[1]})" }
    return s
        .replace("\\alpha", "α").replace("\\beta", "β").replace("\\gamma", "γ")
        .replace("\\delta", "δ").replace("\\theta", "θ").replace("\\lambda", "λ")
        .replace("\\mu", "μ").replace("\\pi", "π").replace("\\sigma", "σ").replace("\\omega", "ω")
        .replace("\\Delta", "Δ").replace("\\Sigma", "Σ").replace("\\Omega", "Ω")
        .replace("\\infty", "∞").replace("\\sum", "∑").replace("\\prod", "∏").replace("\\int", "∫")
        .replace("\\sqrt", "√").replace("\\pm", "±").replace("\\times", "×").replace("\\div", "÷")
        .replace("\\le", "≤").replace("\\ge", "≥").replace("\\neq", "≠").replace("\\approx", "≈")
        .replace("\\to", "→").replace("\\Rightarrow", "⇒").replace("\\in", "∈")
        .replace("^2", "²").replace("^3", "³")
        .replace("{", "").replace("}", "")
}

/**
 * Applies Obsidian-style smart list/task/quote continuation when user inserts a newline.
 */
private fun applySmartEnterIfNeeded(oldText: String, next: TextFieldValue): TextFieldValue {
    if (next.text.length != oldText.length + 1) return next
    val pos = next.selection.start
    if (pos <= 0 || next.text[pos - 1] != '\n') return next

    val prevLineStart = next.text.lastIndexOf('\n', pos - 2).let { if (it == -1) 0 else it + 1 }
    val prevLine = next.text.substring(prevLineStart, pos - 1)

    // Empty list/task/quote prefix -> clear it instead of continuing
    if (Regex("^\\s*(?:[-*+]\\s+\\[[ xX]\\]|[-*+]|\\d+\\.|>)\\s*$").matches(prevLine)) {
        val cleared = next.text.substring(0, prevLineStart) + "\n" + next.text.substring(pos)
        return TextFieldValue(cleared, TextRange(prevLineStart + 1))
    }

    val continuation = when {
        Regex("^(\\s*[-*+]\\s+)\\[[ xX]\\]\\s+").find(prevLine) != null -> {
            val indent = Regex("^(\\s*[-*+]\\s+)").find(prevLine)!!.groupValues[1]
            "${indent}[ ] "
        }
        Regex("^(\\s*[-*+]\\s+)").find(prevLine) != null -> {
            Regex("^(\\s*[-*+]\\s+)").find(prevLine)!!.groupValues[1]
        }
        Regex("^(\\s*)(\\d+)\\.\\s+").find(prevLine) != null -> {
            val m = Regex("^(\\s*)(\\d+)\\.\\s+").find(prevLine)!!
            "${m.groupValues[1]}${(m.groupValues[2].toIntOrNull() ?: 1) + 1}. "
        }
        Regex("^(\\s*>+\\s+)").find(prevLine) != null -> {
            Regex("^(\\s*>+\\s+)").find(prevLine)!!.groupValues[1]
        }
        else -> return next
    }

    val updated = next.text.substring(0, pos) + continuation + next.text.substring(pos)
    return TextFieldValue(updated, TextRange(pos + continuation.length))
}

/**
 * 笺纸 (Folio) — True Single-Column Obsidian/Typora WYSIWYG Editor:
 * - Prose, headings, lists, tasks, quotes, links, inline math, underline, sub/sup flow continuously
 *   with exact `OffsetMapping` syntax concealment and smart Enter continuation.
 * - Tables, Callouts, Code, Block LaTeX, Mermaid, Function Graphs, and Network/CAS Images render
 *   RIGHT IN PLACE identically to Reading Mode.
 * - Stable `FocusRequester` pool guarantees focus NEVER drops while typing, arrow keys (`↑`/`↓`)
 *   and `Backspace` cross every boundary seamlessly, and leaving any block immediately restores preview!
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
    val borderCol = palette.outlineVariant.copy(alpha = 0.5f)
    val mathColor = Color(0xFF0D9488)

    var viewMode by remember {
        val initial = runCatching {
            System.getProperty("renako.folioMode")?.let { FolioViewMode.valueOf(it.uppercase()) }
        }.getOrNull() ?: FolioViewMode.LIVE
        mutableStateOf(initial)
    }

    var globalCursorOffset by remember(noteId) { mutableStateOf(markdown.length) }
    var sourceTfv by remember(noteId) { mutableStateOf(TextFieldValue(markdown)) }
    if (sourceTfv.text != markdown) {
        val c = sourceTfv.selection.start.coerceIn(0, markdown.length)
        sourceTfv = TextFieldValue(markdown, TextRange(c))
    }

    fun insertAtCursor(snippet: String) {
        val pos = globalCursorOffset.coerceIn(0, markdown.length)
        val updated = markdown.substring(0, pos) + snippet + markdown.substring(pos)
        globalCursorOffset = (pos + snippet.length).coerceIn(0, updated.length)
        sourceTfv = TextFieldValue(updated, TextRange(globalCursorOffset))
        onMarkdownChange(updated)
    }

    val blocks = remember(markdown) { ObsidianMarkdownParser.parseBlocks(markdown) }
    val modeLabels = remember { persistentListOf("流式编辑", "阅读模式", "源码") }
    val modeIdx = FolioViewMode.entries.indexOf(viewMode).coerceAtLeast(0)

    Column(modifier = modifier.fillMaxSize().background(bg)) {
        // Clean flat rectangular toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MochiSegmentedControl(
                selectedIndex = modeIdx,
                onSelect = { idx -> viewMode = FolioViewMode.entries[idx] },
                items = modeLabels,
                modifier = Modifier.width(204.dp),
            )

            Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(18.dp).background(borderCol))

            CompactToolBtn("heading-2", "标题", fg) { insertAtCursor("\n## ") }
            CompactToolBtn("check-square", "待办", fg) { insertAtCursor("\n- [ ] ") }
            CompactToolBtn("link", "链接", fg) { insertAtCursor("[链接文字](https://)") }
            CompactToolBtn("table", "表格", fg) { insertAtCursor("\n| 列 1 | 列 2 |\n| --- | --- |\n| 值 A | 值 B |\n") }
            CompactToolBtn("sigma", "公式", mathColor) { insertAtCursor("\$E = mc^2\$") }
            CompactToolBtn("git-branch", "Mermaid", accent) {
                insertAtCursor("\n```mermaid\nflowchart LR\n  A[笔记] --> B(Automerge CRDT)\n  B --> C{S3 / WebDAV}\n```\n")
            }
            CompactToolBtn("trending-up", "函数", accent) {
                insertAtCursor("\n```graph\ntitle: 函数图像\nbounds: [-8, 5, 8, -5]\nelements:\n  - {type: slider, def: [[1, 3], [5, 3], [0.5, 2, 4]], att: {name: \"a\"}}\n  - {type: functiongraph, def: [\"f:a * Math.sin(x)\"], att: {name: \"a*sin(x)\"}}\n```\n")
            }
            CompactToolBtn("image", "图片", fg, onInsertImage)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (viewMode) {
                FolioViewMode.LIVE -> {
                    ObsidianInlineFlowDocument(
                        noteId = noteId,
                        markdown = markdown,
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        jumpToLineRequest = jumpToLineRequest,
                        onCursorGlobalChange = { globalCursorOffset = it },
                        onMarkdownChange = onMarkdownChange,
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
                        tfv = sourceTfv,
                        onTfvChange = { next ->
                            val changed = next.text != sourceTfv.text
                            sourceTfv = next
                            globalCursorOffset = next.selection.start
                            if (changed) onMarkdownChange(next.text)
                        },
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

@Composable
private fun CompactToolBtn(
    icon: String,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MochiLucideIcon(name = icon, size = 14.dp, tint = tint)
        BasicText(label, style = TextStyle(fontSize = 12.sp, color = tint.copy(alpha = 0.92f)))
    }
}

/**
 * True Single-Column Obsidian Live Preview with STABLE FocusRequester pool (zero focus drops!),
 * smart Enter list/task continuation, seamless Arrow Up/Down & Backspace cross-block navigation,
 * and automatic preview restoration the instant focus leaves any rich embed.
 */
@Composable
private fun ObsidianInlineFlowDocument(
    noteId: String,
    markdown: String,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    jumpToLineRequest: Pair<Int, Long>?,
    onCursorGlobalChange: (Int) -> Unit,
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
    val mathColor = Color(0xFF0D9488)

    val segments = remember(markdown) { splitIntoLiveSegments(markdown) }
    val lineStarts = remember(markdown) {
        val lines = markdown.lines()
        val arr = IntArray(lines.size)
        var off = 0
        for (idx in lines.indices) {
            arr[idx] = off
            off += lines[idx].length + 1
        }
        arr
    }

    var activeSegIdx by remember(noteId) { mutableStateOf<Int?>(null) }
    var focusHandoff by remember(noteId) { mutableStateOf<Triple<Int, Boolean, Long>?>(null) }
    // STABLE FocusRequester pool — NEVER recreated when segments.size changes!
    val requesterPool = remember(noteId) { mutableMapOf<Int, FocusRequester>() }
    fun requesterFor(idx: Int): FocusRequester = requesterPool.getOrPut(idx) { FocusRequester() }
    val scroll = rememberScrollState()

    fun moveFocusToSegment(targetIdx: Int, placeAtEnd: Boolean) {
        if (targetIdx !in segments.indices) return
        activeSegIdx = targetIdx
        focusHandoff = Triple(targetIdx, placeAtEnd, System.nanoTime())
    }

    LaunchedEffect(focusHandoff) {
        val req = focusHandoff ?: return@LaunchedEffect
        // Wait one composition frame so newly-mounted Embed editors attach their FocusRequester first
        withFrameNanos { }
        runCatching { requesterFor(req.first).requestFocus() }
    }

    LaunchedEffect(jumpToLineRequest) {
        val targetLine = jumpToLineRequest?.first ?: return@LaunchedEffect
        val segIdx = segments.indexOfFirst { targetLine in it.startLine..it.endLine }.coerceAtLeast(0)
        moveFocusToSegment(segIdx, placeAtEnd = false)
        val frac = if (segments.size > 1) segIdx.toFloat() / (segments.size - 1) else 0f
        scroll.animateScrollTo((scroll.maxValue * frac).roundToInt())
    }

    Box(
        modifier = modifier.verticalScroll(scroll),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 820.dp)
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            segments.forEachIndexed { segIdx, seg ->
                val segStartChar = lineStarts.getOrElse(seg.startLine) { 0 }
                val requester = requesterFor(segIdx)

                when (seg) {
                    is DocSegment.TextFlow -> {
                        var tfv by remember(noteId, segIdx) { mutableStateOf(TextFieldValue(seg.raw)) }
                        var textLayout by remember(noteId, segIdx) { mutableStateOf<TextLayoutResult?>(null) }
                        val bringIntoView = remember(noteId, segIdx) { BringIntoViewRequester() }
                        if (tfv.text != seg.raw) {
                            val c = tfv.selection.start.coerceIn(0, seg.raw.length)
                            tfv = TextFieldValue(seg.raw, TextRange(c))
                        }
                        LaunchedEffect(focusHandoff) {
                            val req = focusHandoff
                            if (req != null && req.first == segIdx) {
                                val pos = if (req.second) tfv.text.length else 0
                                tfv = tfv.copy(selection = TextRange(pos))
                                onCursorGlobalChange(segStartChar + pos)
                                withFrameNanos { }
                                runCatching { bringIntoView.bringIntoView() }
                                runCatching { requester.requestFocus() }
                            }
                        }
                        val transformation = remember(tfv.selection, activeSegIdx == segIdx, fg, fgMuted, accent, codeBg) {
                            val effSel = if (activeSegIdx == segIdx) tfv.selection else null
                            LivePreviewVisualTransformation(
                                selection = effSel,
                                textColor = fg,
                                syntaxMutedColor = fgMuted.copy(alpha = 0.55f),
                                accentColor = accent,
                                codeBgColor = codeBg,
                                mathColor = mathColor,
                            )
                        }
                        BasicTextField(
                            value = tfv,
                            onValueChange = { rawNext ->
                                val next = applySmartEnterIfNeeded(tfv.text, rawNext)
                                val changed = next.text != tfv.text
                                tfv = next
                                onCursorGlobalChange(segStartChar + next.selection.start)
                                if (changed) {
                                    onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, next.text))
                                }
                            },
                            onTextLayout = { textLayout = it },
                            visualTransformation = transformation,
                            textStyle = TextStyle(fontSize = 15.sp, lineHeight = 27.sp, color = fg, fontFamily = contentFontFamily),
                            cursorBrush = SolidColor(accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .bringIntoViewRequester(bringIntoView)
                                .focusRequester(requester)
                                .onFocusChanged { f ->
                                    if (f.isFocused) {
                                        activeSegIdx = segIdx
                                        onCursorGlobalChange(segStartChar + tfv.selection.start)
                                    }
                                }
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown || ev.isShiftPressed) return@onPreviewKeyEvent false
                                    val sel = tfv.selection.start.coerceIn(0, tfv.text.length)
                                    val layout = textLayout
                                    val mapping = transformation.lastOffsetMapping
                                    when (ev.key) {
                                        Key.DirectionDown -> {
                                            if (layout != null && layout.lineCount > 0) {
                                                val maxT = layout.layoutInput.text.length
                                                val curT = mapping.originalToTransformed(sel).coerceIn(0, maxT)
                                                val curVLine = layout.getLineForOffset(curT).coerceIn(0, layout.lineCount - 1)
                                                if (curVLine >= layout.lineCount - 1) {
                                                    if (segIdx < segments.lastIndex) {
                                                        moveFocusToSegment(segIdx + 1, placeAtEnd = false)
                                                    } else if (sel < tfv.text.length) {
                                                        tfv = tfv.copy(selection = TextRange(tfv.text.length))
                                                        onCursorGlobalChange(segStartChar + tfv.text.length)
                                                    }
                                                    true
                                                } else {
                                                    val curX = layout.getHorizontalPosition(curT, usePrimaryDirection = true)
                                                    val nextY = (layout.getLineTop(curVLine + 1) + layout.getLineBottom(curVLine + 1)) * 0.5f
                                                    val nextT = layout.getOffsetForPosition(Offset(curX, nextY)).coerceIn(0, maxT)
                                                    var nextOrig = mapping.transformedToOriginal(nextT).coerceIn(0, tfv.text.length)
                                                    if (nextOrig <= sel) {
                                                        val nextNl = tfv.text.indexOf('\n', sel)
                                                        nextOrig = if (nextNl != -1) (nextNl + 1).coerceAtMost(tfv.text.length) else tfv.text.length
                                                    }
                                                    if (nextOrig <= sel && segIdx < segments.lastIndex) {
                                                        moveFocusToSegment(segIdx + 1, placeAtEnd = false)
                                                    } else {
                                                        tfv = tfv.copy(selection = TextRange(nextOrig))
                                                        onCursorGlobalChange(segStartChar + nextOrig)
                                                    }
                                                    true
                                                }
                                            } else {
                                                val onLastLine = !tfv.text.substring(sel).contains('\n')
                                                if (onLastLine && segIdx < segments.lastIndex) {
                                                    moveFocusToSegment(segIdx + 1, placeAtEnd = false)
                                                    true
                                                } else false
                                            }
                                        }
                                        Key.DirectionUp -> {
                                            if (layout != null && layout.lineCount > 0) {
                                                val maxT = layout.layoutInput.text.length
                                                val curT = mapping.originalToTransformed(sel).coerceIn(0, maxT)
                                                val curVLine = layout.getLineForOffset(curT).coerceIn(0, layout.lineCount - 1)
                                                if (curVLine <= 0) {
                                                    if (segIdx > 0) {
                                                        moveFocusToSegment(segIdx - 1, placeAtEnd = true)
                                                    } else if (sel > 0) {
                                                        tfv = tfv.copy(selection = TextRange(0))
                                                        onCursorGlobalChange(segStartChar)
                                                    }
                                                    true
                                                } else {
                                                    val curX = layout.getHorizontalPosition(curT, usePrimaryDirection = true)
                                                    val prevY = (layout.getLineTop(curVLine - 1) + layout.getLineBottom(curVLine - 1)) * 0.5f
                                                    val prevT = layout.getOffsetForPosition(Offset(curX, prevY)).coerceIn(0, maxT)
                                                    var prevOrig = mapping.transformedToOriginal(prevT).coerceIn(0, tfv.text.length)
                                                    if (prevOrig >= sel) {
                                                        val prevNl = tfv.text.lastIndexOf('\n', (sel - 1).coerceAtLeast(0))
                                                        prevOrig = if (prevNl != -1) prevNl else 0
                                                    }
                                                    if (prevOrig >= sel && segIdx > 0) {
                                                        moveFocusToSegment(segIdx - 1, placeAtEnd = true)
                                                    } else {
                                                        tfv = tfv.copy(selection = TextRange(prevOrig))
                                                        onCursorGlobalChange(segStartChar + prevOrig)
                                                    }
                                                    true
                                                }
                                            } else {
                                                val onFirstLine = !tfv.text.substring(0, sel).contains('\n')
                                                if (onFirstLine && segIdx > 0) {
                                                    moveFocusToSegment(segIdx - 1, placeAtEnd = true)
                                                    true
                                                } else false
                                            }
                                        }
                                        Key.Backspace if sel == 0 && tfv.selection.collapsed && segIdx > 0 -> {
                                            moveFocusToSegment(segIdx - 1, placeAtEnd = true)
                                            true
                                        }
                                        else -> false
                                    }
                                },
                        )
                    }

                    else -> {
                        val isEditing = activeSegIdx == segIdx
                        if (isEditing) {
                            var tfv by remember(noteId, segIdx) { mutableStateOf(TextFieldValue(seg.raw)) }
                            var hadFocus by remember(noteId, segIdx) { mutableStateOf(false) }
                            var textLayout by remember(noteId, segIdx) { mutableStateOf<TextLayoutResult?>(null) }
                            val bringIntoView = remember(noteId, segIdx) { BringIntoViewRequester() }
                            if (tfv.text != seg.raw) {
                                val c = tfv.selection.start.coerceIn(0, seg.raw.length)
                                tfv = TextFieldValue(seg.raw, TextRange(c))
                            }
                            LaunchedEffect(focusHandoff) {
                                val req = focusHandoff
                                if (req != null && req.first == segIdx) {
                                    val pos = if (req.second) tfv.text.length else 0
                                    tfv = tfv.copy(selection = TextRange(pos))
                                    onCursorGlobalChange(segStartChar + pos)
                                }
                            }
                            LaunchedEffect(isEditing) {
                                if (isEditing) {
                                    withFrameNanos { }
                                    runCatching { bringIntoView.bringIntoView() }
                                    runCatching { requester.requestFocus() }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bringIntoViewRequester(bringIntoView)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(codeBg.copy(alpha = 0.72f))
                                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                BasicTextField(
                                    value = tfv,
                                    onValueChange = { next ->
                                        val changed = next.text != tfv.text
                                        tfv = next
                                        onCursorGlobalChange(segStartChar + next.selection.start)
                                        if (changed) onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, next.text))
                                    },
                                    onTextLayout = { textLayout = it },
                                    textStyle = TextStyle(fontSize = 13.5.sp, lineHeight = 22.sp, fontFamily = FontFamily.Monospace, color = fg),
                                    cursorBrush = SolidColor(accent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(requester)
                                        .onFocusChanged { f ->
                                            if (f.isFocused) {
                                                hadFocus = true
                                            } else if (hadFocus && activeSegIdx == segIdx) {
                                                activeSegIdx = null
                                            }
                                        }
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type != KeyEventType.KeyDown || ev.isShiftPressed) return@onPreviewKeyEvent false
                                            val sel = tfv.selection.start.coerceIn(0, tfv.text.length)
                                            val layout = textLayout
                                            val onFirstLine = if (layout != null && layout.lineCount > 0) {
                                                layout.getLineForOffset(sel.coerceIn(0, layout.layoutInput.text.length)) <= 0
                                            } else !tfv.text.substring(0, sel).contains('\n')
                                            val onLastLine = if (layout != null && layout.lineCount > 0) {
                                                layout.getLineForOffset(sel.coerceIn(0, layout.layoutInput.text.length)) >= layout.lineCount - 1
                                            } else !tfv.text.substring(sel).contains('\n')
                                            when (ev.key) {
                                                Key.Escape -> {
                                                    activeSegIdx = null
                                                    true
                                                }
                                                Key.DirectionUp if onFirstLine && segIdx > 0 -> {
                                                    moveFocusToSegment(segIdx - 1, placeAtEnd = true)
                                                    true
                                                }
                                                Key.DirectionDown if onLastLine && segIdx < segments.lastIndex -> {
                                                    moveFocusToSegment(segIdx + 1, placeAtEnd = false)
                                                    true
                                                }
                                                else -> false
                                            }
                                        },
                                )
                            }
                        } else {
                            // Rendered inline — 100% identical to Reading Mode!
                            when (seg) {
                                is DocSegment.TableEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    FolioTableCard(seg.headers, seg.rows, fg, accent, codeBg, borderCol, contentFontFamily, onWikilinkClick)
                                }
                                is DocSegment.CalloutEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    FolioCalloutCard(seg.kind, seg.title, seg.body, fg, accent, codeBg, palette.primaryContainer, contentFontFamily, onWikilinkClick)
                                }
                                is DocSegment.CodeEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    FolioCodeCard(seg.language, seg.code, fg, fgMuted, codeBg)
                                }
                                is DocSegment.LatexEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    LatexBlockView(seg.expression, fg, isDark, surface, borderCol)
                                }
                                is DocSegment.MermaidEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    MermaidDiagramView(seg.source, isDark, accent)
                                }
                                is DocSegment.GraphEmbed -> FunctionGraphView(
                                    source = seg.source,
                                    isDark = isDark,
                                    accent = accent,
                                    onEditClick = { moveFocusToSegment(segIdx, false) },
                                )
                                is DocSegment.ImageEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    FolioImageEmbedView(seg.alt, seg.target, seg.sha256, cas, fgMuted, surface, borderCol)
                                }
                                is DocSegment.TextFlow -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlainSourceEditor(
    tfv: TextFieldValue,
    onTfvChange: (TextFieldValue) -> Unit,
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
            modifier = Modifier.widthIn(max = 820.dp).fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(blocks, key = { idx, b -> "${b.lineIndex}-$idx-${b::class.simpleName}" }) { _, block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) { 1 -> 26.sp; 2 -> 21.sp; 3 -> 18.sp; else -> 16.sp }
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
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(fontSize = 14.sp, color = fgMuted, fontStyle = FontStyle.Italic, fontFamily = contentFontFamily),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = fgMuted,
                                onWikilinkClick = onWikilinkClick,
                            )
                        }
                    }
                    is MarkdownBlock.Callout -> FolioCalloutCard(block.kind, block.title, block.body, fg, accent, codeBg, palette.primaryContainer, contentFontFamily, onWikilinkClick)
                    is MarkdownBlock.CodeBlock -> FolioCodeCard(block.language, block.code, fg, fgMuted, codeBg)
                    is MarkdownBlock.LatexBlock -> LatexBlockView(block.expression, fg, isDark, surface, borderCol)
                    is MarkdownBlock.MermaidDiagram -> MermaidDiagramView(block.source, isDark, accent)
                    is MarkdownBlock.FunctionGraph -> FunctionGraphView(block.source, isDark, accent)
                    is MarkdownBlock.Table -> FolioTableCard(block.headers, block.rows, fg, accent, codeBg, borderCol, contentFontFamily, onWikilinkClick)
                    is MarkdownBlock.ImageEmbed -> FolioImageEmbedView(block.alt, block.target, block.blobSha256, cas, fgMuted, surface, borderCol)
                    is MarkdownBlock.Divider -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(borderCol))
                }
            }
        }
    }
}

@Composable
private fun FolioTableCard(
    headers: List<String>,
    rows: List<List<String>>,
    fg: Color,
    accent: Color,
    codeBg: Color,
    borderCol: Color,
    fontFamily: FontFamily,
    onWikilinkClick: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, borderCol, RoundedCornerShape(8.dp))) {
        if (headers.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(codeBg)) {
                headers.forEach { h ->
                    Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 8.dp)) {
                        RichInlineText(
                            raw = h,
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg, fontFamily = fontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = onWikilinkClick,
                        )
                    }
                }
            }
        }
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                for (colIdx in 0 until maxOf(headers.size, r.size)) {
                    Box(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, borderCol).padding(horizontal = 10.dp, vertical = 7.dp)) {
                        RichInlineText(
                            raw = r.getOrElse(colIdx) { "" },
                            style = TextStyle(fontSize = 13.sp, color = fg, fontFamily = fontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = onWikilinkClick,
                        )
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
                modifier = Modifier.height((bmp.height / 1.4f).coerceIn(28f, 96f).dp),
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
private fun FolioImageEmbedView(
    alt: String,
    target: String,
    blobSha256: String?,
    cas: ContentAddressedStore,
    fgMuted: Color,
    surface: Color,
    borderCol: Color,
) {
    var bitmap by remember(blobSha256, target) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(blobSha256, target) { mutableStateOf(true) }

    LaunchedEffect(blobSha256, target) {
        loading = true
        bitmap = withContext(Dispatchers.IO) {
            val bytes = if (blobSha256 != null) {
                cas.getBytes(blobSha256)
            } else {
                NetworkImageLoader.fetchBytes(target)
            }
            bytes?.let { PlatformBridge.decodeImageBitmap(it) }
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(surface)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = alt,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(240.dp),
            )
        } else {
            BasicText(
                text = if (loading) "正在加载图片…" else "无法加载图片：$target",
                style = TextStyle(fontSize = 12.sp, color = fgMuted),
            )
        }
        if (alt.isNotBlank()) {
            BasicText(
                text = alt,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 11.sp, color = fgMuted),
            )
        }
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
        Regex(
            "(<https?://[^>\\s\\n]+>|\\[[^\\]\\n]+\\]\\([^)\\n]+\\)|<u>[^<\\n]+</u>|\\*\\*\\*[^*]+\\*\\*\\*|\\*\\*[^*]+\\*\\*|==[^=]+==|~~[^~]+~~|(?<!~)~[^~\\s\\n]+~(?!~)|\\^[^^\\s\\n]+\\^|`[^`]+`|\\[\\[[^\\]]+\\]\\]|\\$[^$\\n]+\\$|\\*[^*]+\\*)",
            RegexOption.IGNORE_CASE,
        )
    }
    val inlineMap = mutableMapOf<String, InlineTextContent>()
    var mathIdx = 0

    val annotated = buildAnnotatedString {
        var lastIdx = 0
        for (m in tokenRegex.findAll(raw)) {
            if (m.range.first > lastIdx) append(raw.substring(lastIdx, m.range.first))
            val token = m.value
            when {
                token.startsWith("<http", true) && token.endsWith(">") -> {
                    val url = token.substring(1, token.length - 1).trim()
                    pushLink(
                        LinkAnnotation.Clickable(
                            tag = "url",
                            styles = TextLinkStyles(
                                style = SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                            ),
                            linkInteractionListener = { PlatformBridge.openUrl(url) },
                        )
                    )
                    append(url)
                    pop()
                }
                token.startsWith("[") && !token.startsWith("[[") && token.contains("](") && token.endsWith(")") -> {
                    val split = token.indexOf("](")
                    val label = token.substring(1, split)
                    val url = token.substring(split + 2, token.length - 1).trim()
                    pushLink(
                        LinkAnnotation.Clickable(
                            tag = "url",
                            styles = TextLinkStyles(
                                style = SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                            ),
                            linkInteractionListener = { PlatformBridge.openUrl(url) },
                        )
                    )
                    append(label)
                    pop()
                }
                token.startsWith("<u>", true) && token.endsWith("</u>", true) ->
                    withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(token.substring(3, token.length - 4)) }
                token.startsWith("***") && token.endsWith("***") ->
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) { append(token.removeSurrounding("***")) }
                token.startsWith("**") && token.endsWith("**") ->
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(token.removeSurrounding("**")) }
                token.startsWith("==") && token.endsWith("==") ->
                    withStyle(SpanStyle(background = Color(0x55FACC15))) { append(token.removeSurrounding("==")) }
                token.startsWith("~~") && token.endsWith("~~") ->
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(token.removeSurrounding("~~")) }
                token.startsWith("~") && !token.startsWith("~~") && token.endsWith("~") ->
                    withStyle(SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Subscript)) { append(token.removeSurrounding("~")) }
                token.startsWith("^") && token.endsWith("^") ->
                    withStyle(SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Superscript)) { append(token.removeSurrounding("^")) }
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
