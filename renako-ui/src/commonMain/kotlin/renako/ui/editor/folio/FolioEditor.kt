package renako.ui.editor.folio

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed as isPointerCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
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
import java.time.LocalDate
import renako.core.canvas.ExcalidrawDocument
import renako.core.cas.ContentAddressedStore
import renako.core.folio.MarkdownBlock
import renako.core.folio.NetworkImageLoader
import renako.core.folio.ObsidianMarkdownParser
import renako.core.grid.CellCoord
import renako.core.grid.FormulaEngine
import renako.core.grid.GridDocument
import renako.core.model.NoteSummary
import renako.core.model.NoteType
import renako.ui.components.EditorRightClickMenuHost
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToInt

private sealed class DetectedFolioLink {
    data class WebUrl(val url: String, val label: String) : DetectedFolioLink()
    data class Wikilink(val target: String, val display: String) : DetectedFolioLink()
}

private val folioLinkScanRegex = Regex(
    """(!?\[\[[^\]]+\]\]|<https?://[^>\s\n]+>|(?<!!)\[[^\]\n]+\]\([^)\n]+\)|https?://[^\s<>()\[\]"']+)""",
    RegexOption.IGNORE_CASE,
)

private fun normalizeExternalUrl(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) || trimmed.startsWith("mailto:", true)) {
        trimmed
    } else "https://$trimmed"
}

private fun findLinkAtOffset(text: String, offset: Int): DetectedFolioLink? {
    if (text.isEmpty() || offset < 0 || offset > text.length) return null
    val lineStart = text.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', offset.coerceAtMost(text.length)).let { if (it == -1) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val localOffset = (offset - lineStart).coerceIn(0, line.length)

    for (m in folioLinkScanRegex.findAll(line)) {
        if (localOffset in m.range.first..(m.range.last + 1)) {
            val tok = m.value
            return when {
                tok.startsWith("![[") && tok.endsWith("]]") -> {
                    val inner = tok.removeSurrounding("![[", "]]")
                    DetectedFolioLink.Wikilink(target = inner, display = inner.substringBefore("|").trim())
                }
                tok.startsWith("[[") && tok.endsWith("]]") -> {
                    val inner = tok.removeSurrounding("[[", "]]")
                    DetectedFolioLink.Wikilink(target = inner, display = inner.substringBefore("|").trim())
                }
                tok.startsWith("<http", true) && tok.endsWith(">") -> {
                    val url = tok.substring(1, tok.length - 1).trim()
                    DetectedFolioLink.WebUrl(url = url, label = url)
                }
                tok.startsWith("[") && tok.contains("](") && tok.endsWith(")") -> {
                    val split = tok.indexOf("](")
                    val label = tok.substring(1, split)
                    val url = tok.substring(split + 2, tok.length - 1).trim()
                    if (url.isNotEmpty()) DetectedFolioLink.WebUrl(url = normalizeExternalUrl(url), label = label.ifBlank { url }) else null
                }
                tok.startsWith("http://", true) || tok.startsWith("https://", true) -> {
                    val clean = tok.trimEnd('.', ',', ';', ')', ']', '。', '，')
                    DetectedFolioLink.WebUrl(url = clean, label = clean)
                }
                else -> null
            }
        }
    }
    return null
}

private data class SlashCommandItem(
    val id: String,
    val label: String,
    val keywords: String,
    val icon: String,
    val snippetProvider: () -> String,
)

private val FolioSlashCommands = listOf(
    SlashCommandItem("h1", "一级标题", "h1 heading 标题 bt", "heading-1") { "# " },
    SlashCommandItem("h2", "二级标题", "h2 heading 标题 bt", "heading-2") { "## " },
    SlashCommandItem("h3", "三级标题", "h3 heading 标题 bt", "heading-3") { "### " },
    SlashCommandItem("todo", "待办清单", "todo task check 待办 db", "check-square") { "- [ ] " },
    SlashCommandItem("table", "表格", "table bg 表格", "table") { "| 列 1 | 列 2 |\n| --- | --- |\n| 值 A | 值 B |\n" },
    SlashCommandItem("math", "块级公式", "math latex formula 公式 gs", "sigma") { "$$\nE = mc^2\n$$\n" },
    SlashCommandItem("inline-math", "行内公式", "inline math latex 行内公式", "sigma") { "\$x^2 + y^2 = r^2\$" },
    SlashCommandItem("code", "代码块", "code fence 代码 dm", "code") { "```\n\n```\n" },
    SlashCommandItem("callout", "提示卡片", "callout tip note warning 提示 ts", "info") { "> [!TIP] 提示\n> 在这里输入内容\n" },
    SlashCommandItem("quote", "引用块", "quote 引用 yy", "quote") { "> " },
    SlashCommandItem("mermaid", "Mermaid 图表", "mermaid flowchart diagram 流程图 lct", "git-branch") {
        "```mermaid\nflowchart LR\n  A[开始] --> B(处理)\n  B --> C{判断}\n```\n"
    },
    SlashCommandItem("graph", "函数图像", "graph plot function 函数 hs", "trending-up") {
        "```graph\ntitle: 函数图像\nbounds: [-8, 5, 8, -5]\nelements:\n  - {type: functiongraph, def: [\"f:Math.sin(x)\"], att: {name: \"sin(x)\"}}\n```\n"
    },
    SlashCommandItem("hr", "分割线", "hr divider line 分割线 fgx", "minus") { "---\n" },
    SlashCommandItem("date", "今日日期", "date today 日期 rq", "calendar") { LocalDate.now().toString() },
)

private val AutoWrapPairs = mapOf(
    '(' to ')',
    '[' to ']',
    '{' to '}',
    '`' to '`',
    '$' to '$',
    '*' to '*',
    '~' to '~',
    '=' to '=',
    '"' to '"',
    '\'' to '\'',
)

/**
 * Smart selection auto-wrap: when text is selected and the user types an opening/pairing symbol
 * like `(`, `[`, `{`, `` ` ``, `$`, `*`, `~`, `=`, wraps the selected text instead of deleting it!
 */
private fun applySmartAutoWrapIfNeeded(oldTfv: TextFieldValue, next: TextFieldValue): TextFieldValue? {
    if (oldTfv.selection.collapsed) return null
    val sMin = minOf(oldTfv.selection.start, oldTfv.selection.end).coerceIn(0, oldTfv.text.length)
    val sMax = maxOf(oldTfv.selection.start, oldTfv.selection.end).coerceIn(0, oldTfv.text.length)
    val selected = oldTfv.text.substring(sMin, sMax)
    if (selected.isEmpty()) return null

    // Detect single-char replacement of the selected range
    val expectedLen = oldTfv.text.length - selected.length + 1
    if (next.text.length != expectedLen) return null
    if (next.selection.start != sMin + 1 || !next.selection.collapsed) return null
    val typedChar = next.text.getOrNull(sMin) ?: return null
    val closingChar = AutoWrapPairs[typedChar] ?: return null

    val wrapped = oldTfv.text.substring(0, sMin) + typedChar + selected + closingChar + oldTfv.text.substring(sMax)
    return TextFieldValue(wrapped, TextRange(sMin + 1, sMax + 1))
}

private fun applyTabIndent(tfv: TextFieldValue, unindent: Boolean): TextFieldValue {
    val text = tfv.text
    val sMin = minOf(tfv.selection.start, tfv.selection.end).coerceIn(0, text.length)
    val sMax = maxOf(tfv.selection.start, tfv.selection.end).coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', (sMin - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', sMax).let { if (it == -1) text.length else it }
    val block = text.substring(lineStart, lineEnd)
    val lines = block.split('\n')

    var firstDelta = 0
    var totalDelta = 0
    val newLines = lines.mapIndexed { idx, line ->
        if (!unindent) {
            if (idx == 0) firstDelta = 2
            totalDelta += 2
            "  $line"
        } else {
            val removed = when {
                line.startsWith("  ") -> 2
                line.startsWith("\t") || line.startsWith(" ") -> 1
                else -> 0
            }
            if (idx == 0) firstDelta = -removed
            totalDelta -= removed
            line.drop(removed)
        }
    }
    val updated = text.substring(0, lineStart) + newLines.joinToString("\n") + text.substring(lineEnd)
    val newStart = (sMin + firstDelta).coerceIn(lineStart, updated.length)
    val newEnd = (sMax + totalDelta).coerceIn(newStart, updated.length)
    return TextFieldValue(updated, TextRange(newStart, newEnd))
}

private fun applyLineHeadingLevel(text: String, cursor: Int, level: Int): Pair<String, Int> {
    val safeCursor = cursor.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', (safeCursor - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', safeCursor).let { if (it == -1) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val existing = Regex("^(#{1,6})\\s+").find(line)
    val newPrefix = "${"#".repeat(level)} "
    val replacedLine = if (existing != null) {
        if (existing.groupValues[1].length == level) line.removePrefix(existing.value)
        else newPrefix + line.removePrefix(existing.value)
    } else {
        newPrefix + line
    }
    val delta = replacedLine.length - line.length
    val updated = text.substring(0, lineStart) + replacedLine + text.substring(lineEnd)
    return updated to (safeCursor + delta).coerceIn(lineStart, updated.length)
}

private fun toggleTaskPrefixAtCursor(text: String, cursor: Int): Pair<String, Int> {
    val safeCursor = cursor.coerceIn(0, text.length)
    val lineStart = text.lastIndexOf('\n', (safeCursor - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', safeCursor).let { if (it == -1) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val replaced = when {
        Regex("^(\\s*[-*+]\\s+)\\[ \\]\\s+").containsMatchIn(line) -> line.replaceFirst("[ ]", "[x]")
        Regex("^(\\s*[-*+]\\s+)\\[[xX]\\]\\s+").containsMatchIn(line) -> line.replaceFirst(Regex("\\[[xX]\\]"), "[ ]")
        else -> "- [ ] $line"
    }
    val delta = replaced.length - line.length
    val updated = text.substring(0, lineStart) + replaced + text.substring(lineEnd)
    return updated to (safeCursor + delta).coerceIn(lineStart, updated.length)
}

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
    data class NoteEmbed(override val startLine: Int, override val endLine: Int, val targetTitle: String, override val raw: String) : DocSegment()
    data class QuoteEmbed(override val startLine: Int, override val endLine: Int, val body: String, override val raw: String) : DocSegment()
    data class DividerEmbed(override val startLine: Int, override val endLine: Int, override val raw: String) : DocSegment()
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
    val noteEmbedRegex = Regex("^!\\[\\[([^\\]]+)\\]\\]$")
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

        // 6. Embedded Note ![[Title]] (live Canvas / Grid / Folio embed!)
        noteEmbedRegex.matchEntire(trimmed)?.let { m ->
            val targetTitle = m.groupValues[1].substringBefore("|").substringBefore("#").trim()
            flushText(i - 1)
            result.add(DocSegment.NoteEmbed(i, i, targetTitle, lines[i]))
            i++
            textStart = i
            continue
        }

        // 7. Standard Blockquote (> ...) — renders with exact Reading Mode accent card!
        if (trimmed.startsWith(">")) {
            flushText(i - 1)
            val start = i
            val bodyLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                bodyLines.add(lines[i].trimStart().removePrefix(">").trimStart())
                i++
            }
            val end = (i - 1).coerceAtLeast(start)
            result.add(DocSegment.QuoteEmbed(start, end, bodyLines.joinToString("\n"), lines.subList(start, end + 1).joinToString("\n")))
            textStart = i
            continue
        }

        // 8. Horizontal Rule (--- / *** / ___) — renders with exact Reading Mode 1.dp divider!
        if (Regex("^(?:---+|\\*\\*\\*+|___+)$").matches(trimmed)) {
            flushText(i - 1)
            result.add(DocSegment.DividerEmbed(i, i, lines[i]))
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
    onExportPdf: () -> Unit = {},
    onPasteClipboardImage: () -> String? = { null },
    allNotes: List<NoteSummary> = emptyList(),
    backlinks: List<Pair<NoteSummary, String>> = emptyList(),
    onOpenNoteById: (String) -> Unit = {},
    onResolveEmbedGrid: (String) -> GridDocument? = { null },
    onResolveEmbedCanvas: (String) -> ExcalidrawDocument? = { null },
    isCompactMobile: Boolean = false,
    contentFontFamily: FontFamily = FontFamily.Default,
    jumpToLineRequest: Pair<Int, Long>? = null,
    externalSelection: TextRange? = null,
    externalSelectionToken: Long = 0L,
    onGlobalSelectionChange: (TextRange) -> Unit = {},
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

    var globalSelection by remember(noteId) { mutableStateOf(TextRange(markdown.length)) }
    val globalCursorOffset = globalSelection.end
    var selectionSyncToken by remember(noteId) { mutableStateOf(0L) }

    LaunchedEffect(noteId, externalSelectionToken) {
        if (externalSelectionToken > 0L && externalSelection != null) {
            val safeSel = TextRange(
                externalSelection.start.coerceIn(0, markdown.length),
                externalSelection.end.coerceIn(0, markdown.length),
            )
            globalSelection = safeSel
            selectionSyncToken++
        }
    }
    var cursorAnchorInRoot by remember(noteId) { mutableStateOf<Offset?>(null) }
    var editorOriginInRoot by remember(noteId) { mutableStateOf(Offset.Zero) }
    var showFindReplace by remember(noteId) { mutableStateOf(false) }
    var findQuery by remember(noteId) { mutableStateOf("") }
    var replaceQuery by remember(noteId) { mutableStateOf("") }

    // Dedicated Undo/Redo stack so Ctrl+Z / Ctrl+Y works seamlessly for shortcuts, wrap-toggle, slash commands & typing!
    val folioUndoStack = remember(noteId) { mutableStateListOf<Pair<String, TextRange>>() }
    val folioRedoStack = remember(noteId) { mutableStateListOf<Pair<String, TextRange>>() }
    var lastTypingUndoPushMs by remember(noteId) { mutableStateOf(0L) }

    fun pushUndoSnapshot(text: String, sel: TextRange, force: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastTypingUndoPushMs) < 600L && folioUndoStack.isNotEmpty()) return
        if (folioUndoStack.lastOrNull()?.first == text) return
        folioUndoStack.add(text to sel)
        if (folioUndoStack.size > 80) folioUndoStack.removeAt(0)
        folioRedoStack.clear()
        lastTypingUndoPushMs = now
    }

    var sourceTfv by remember(noteId) { mutableStateOf(TextFieldValue(markdown)) }
    if (sourceTfv.text != markdown) {
        val s = globalSelection.start.coerceIn(0, markdown.length)
        val e = globalSelection.end.coerceIn(0, markdown.length)
        sourceTfv = TextFieldValue(markdown, TextRange(s, e))
    }

    fun applyMarkdownAndSelection(updated: String, nextSel: TextRange, recordUndo: Boolean = true) {
        if (recordUndo && updated != markdown) {
            pushUndoSnapshot(markdown, globalSelection, force = true)
        }
        val safeSel = TextRange(nextSel.start.coerceIn(0, updated.length), nextSel.end.coerceIn(0, updated.length))
        globalSelection = safeSel
        onGlobalSelectionChange(safeSel)
        selectionSyncToken++
        sourceTfv = TextFieldValue(updated, safeSel)
        onMarkdownChange(updated)
    }

    fun performUndo(): Boolean {
        if (folioUndoStack.isEmpty()) return false
        folioRedoStack.add(markdown to globalSelection)
        val (prevText, prevSel) = folioUndoStack.removeAt(folioUndoStack.lastIndex)
        applyMarkdownAndSelection(prevText, prevSel, recordUndo = false)
        return true
    }

    fun performRedo(): Boolean {
        if (folioRedoStack.isEmpty()) return false
        folioUndoStack.add(markdown to globalSelection)
        val (nextText, nextSel) = folioRedoStack.removeAt(folioRedoStack.lastIndex)
        applyMarkdownAndSelection(nextText, nextSel, recordUndo = false)
        return true
    }

    fun insertAtCursor(snippet: String) {
        val sMin = minOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)
        val sMax = maxOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)
        val updated = markdown.substring(0, sMin) + snippet + markdown.substring(sMax)
        val nextPos = (sMin + snippet.length).coerceIn(0, updated.length)
        applyMarkdownAndSelection(updated, TextRange(nextPos))
    }

    /**
     * Toggle-wrap selection: pressing Ctrl+B / Ctrl+I / etc. repeatedly alternates between
     * applying formatting and removing it (never stacking `****text****`!).
     */
    fun wrapSelectionOrInsert(prefix: String, suffix: String, placeholder: String = "") {
        val sMin = minOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)
        val sMax = maxOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)

        fun isSingleStarInsideBold(leftIdx: Int, rightIdx: Int): Boolean {
            if (prefix != "*" || suffix != "*") return false
            val doubleLeft = leftIdx >= 2 && markdown.substring(leftIdx - 2, leftIdx) == "**"
            val doubleRight = rightIdx + 2 <= markdown.length && markdown.substring(rightIdx, rightIdx + 2) == "**"
            val tripleLeft = leftIdx >= 3 && markdown.substring(leftIdx - 3, leftIdx) == "***"
            val tripleRight = rightIdx + 3 <= markdown.length && markdown.substring(rightIdx, rightIdx + 3) == "***"
            return doubleLeft && doubleRight && !(tripleLeft && tripleRight)
        }

        // Case A: Surrounding markers immediately outside the selection -> UNWRAP!
        val hasOuter = sMin >= prefix.length &&
            sMax + suffix.length <= markdown.length &&
            markdown.substring(sMin - prefix.length, sMin) == prefix &&
            markdown.substring(sMax, sMax + suffix.length) == suffix &&
            !isSingleStarInsideBold(sMin, sMax)
        if (hasOuter) {
            val inner = markdown.substring(sMin, sMax)
            val updated = markdown.substring(0, sMin - prefix.length) + inner + markdown.substring(sMax + suffix.length)
            val newStart = sMin - prefix.length
            applyMarkdownAndSelection(updated, TextRange(newStart, newStart + inner.length))
            return
        }

        // Case B: Selected text itself starts with prefix & ends with suffix -> UNWRAP!
        if (sMin < sMax) {
            val selected = markdown.substring(sMin, sMax)
            val startsWithSingleStarNotBold = if (prefix == "*" && suffix == "*") {
                selected.startsWith("*") && selected.endsWith("*") &&
                    !(selected.startsWith("**") && selected.endsWith("**") && !selected.startsWith("***"))
            } else {
                selected.startsWith(prefix) && selected.endsWith(suffix)
            }
            if (startsWithSingleStarNotBold && selected.length >= prefix.length + suffix.length) {
                val unwrapped = selected.substring(prefix.length, selected.length - suffix.length)
                val updated = markdown.substring(0, sMin) + unwrapped + markdown.substring(sMax)
                applyMarkdownAndSelection(updated, TextRange(sMin, sMin + unwrapped.length))
                return
            }
        }

        // Case C: Wrap selection (or insert pair with cursor inside)
        val inner = if (sMin < sMax) markdown.substring(sMin, sMax) else placeholder
        val updated = markdown.substring(0, sMin) + prefix + inner + suffix + markdown.substring(sMax)
        val selStart = sMin + prefix.length
        val selEnd = selStart + inner.length
        applyMarkdownAndSelection(updated, TextRange(selStart, selEnd))
    }

    // `/` Slash Command detection + keyboard navigation state
    val slashMatch = remember(markdown, globalCursorOffset, viewMode) {
        if (viewMode == FolioViewMode.PREVIEW) null
        else {
            val pos = globalCursorOffset.coerceIn(0, markdown.length)
            val lineStart = markdown.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (it == -1) 0 else it + 1 }
            val linePrefix = markdown.substring(lineStart, pos)
            val slashIdx = linePrefix.lastIndexOf('/')
            if (slashIdx != -1) {
                val beforeSlash = if (slashIdx > 0) linePrefix[slashIdx - 1] else ' '
                val query = linePrefix.substring(slashIdx + 1)
                if ((slashIdx == 0 || beforeSlash == ' ' || beforeSlash == '\t') && !query.contains(' ') && query.length <= 16) {
                    (lineStart + slashIdx) to query
                } else null
            } else null
        }
    }
    val slashCandidates = remember(slashMatch) {
        val q = slashMatch?.second ?: return@remember emptyList()
        if (q.isEmpty()) FolioSlashCommands
        else FolioSlashCommands.filter {
            it.id.contains(q, ignoreCase = true) ||
                it.label.contains(q, ignoreCase = true) ||
                it.keywords.contains(q, ignoreCase = true)
        }
    }
    var slashSelectedIdx by remember(slashMatch) { mutableStateOf(0) }
    var slashDismissedAt by remember(noteId) { mutableStateOf<Int?>(null) }
    if (slashMatch == null && slashDismissedAt != null) slashDismissedAt = null
    val showSlashPopup = slashMatch != null && slashCandidates.isNotEmpty() && slashDismissedAt != slashMatch.first

    fun confirmSlashCommand(cmd: SlashCommandItem) {
        val match = slashMatch ?: return
        val pos = globalCursorOffset.coerceIn(0, markdown.length)
        val start = match.first.coerceIn(0, pos)
        val snippet = cmd.snippetProvider()
        val updated = markdown.substring(0, start) + snippet + markdown.substring(pos)
        slashDismissedAt = null
        applyMarkdownAndSelection(updated, TextRange(start + snippet.length))
    }

    var zoomScale by remember(noteId) { mutableStateOf(1f) }
    var readerPanX by remember(noteId) { mutableStateOf(0f) }

    val blocks = remember(markdown) { ObsidianMarkdownParser.parseBlocks(markdown) }
    val modeLabels = remember { persistentListOf("流式编辑", "阅读模式", "源码") }
    val modeIdx = FolioViewMode.entries.indexOf(viewMode).coerceAtLeast(0)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .onGloballyPositioned { coords -> editorOriginInRoot = coords.positionInRoot() }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                // Cursor-anchored Slash Command popup keyboard control: Tab / Up / Down to cycle, Enter to confirm, Esc to dismiss!
                if (showSlashPopup) {
                    when (ev.key) {
                        Key.Tab -> {
                            slashSelectedIdx = if (ev.isShiftPressed) {
                                (slashSelectedIdx - 1 + slashCandidates.size) % slashCandidates.size
                            } else {
                                (slashSelectedIdx + 1) % slashCandidates.size
                            }
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionDown -> {
                            slashSelectedIdx = (slashSelectedIdx + 1) % slashCandidates.size
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionUp -> {
                            slashSelectedIdx = (slashSelectedIdx - 1 + slashCandidates.size) % slashCandidates.size
                            return@onPreviewKeyEvent true
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            val chosen = slashCandidates.getOrNull(slashSelectedIdx.coerceIn(0, slashCandidates.lastIndex))
                            if (chosen != null) confirmSlashCommand(chosen)
                            return@onPreviewKeyEvent true
                        }
                        Key.Escape -> {
                            slashDismissedAt = slashMatch?.first
                            return@onPreviewKeyEvent true
                        }
                        else -> Unit
                    }
                }

                if (ev.key == Key.Escape && showFindReplace) {
                    showFindReplace = false
                    return@onPreviewKeyEvent true
                }
                val mod = ev.isCtrlPressed || ev.isMetaPressed
                if (!mod) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.Z if viewMode != FolioViewMode.PREVIEW -> {
                        if (ev.isShiftPressed) performRedo() else performUndo()
                    }
                    Key.Y if viewMode != FolioViewMode.PREVIEW -> {
                        performRedo()
                    }
                    Key.F -> {
                        showFindReplace = !showFindReplace
                        true
                    }
                    Key.B if viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("**", "**")
                        true
                    }
                    Key.I if viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("*", "*")
                        true
                    }
                    Key.U if viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("<u>", "</u>")
                        true
                    }
                    Key.E if viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("`", "`")
                        true
                    }
                    Key.H if ev.isShiftPressed && viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("==", "==")
                        true
                    }
                    Key.X if ev.isShiftPressed && viewMode != FolioViewMode.PREVIEW -> {
                        wrapSelectionOrInsert("~~", "~~")
                        true
                    }
                    Key.T if ev.isShiftPressed && viewMode != FolioViewMode.PREVIEW -> {
                        val (nextMd, nextPos) = toggleTaskPrefixAtCursor(markdown, globalCursorOffset)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                        true
                    }
                    Key.One if viewMode != FolioViewMode.PREVIEW -> {
                        val (nextMd, nextPos) = applyLineHeadingLevel(markdown, globalCursorOffset, 1)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                        true
                    }
                    Key.Two if viewMode != FolioViewMode.PREVIEW -> {
                        val (nextMd, nextPos) = applyLineHeadingLevel(markdown, globalCursorOffset, 2)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                        true
                    }
                    Key.Three if viewMode != FolioViewMode.PREVIEW -> {
                        val (nextMd, nextPos) = applyLineHeadingLevel(markdown, globalCursorOffset, 3)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                        true
                    }
                    Key.Equals, Key.Plus, Key.NumPadAdd -> {
                        zoomScale = (zoomScale + 0.1f).coerceIn(0.6f, 2.5f)
                        true
                    }
                    Key.Minus, Key.NumPadSubtract -> {
                        zoomScale = (zoomScale - 0.1f).coerceIn(0.6f, 2.5f)
                        if (zoomScale <= 1.01f) readerPanX = 0f
                        true
                    }
                    Key.Zero, Key.NumPad0 -> {
                        zoomScale = 1f
                        readerPanX = 0f
                        true
                    }
                    Key.V -> {
                        val pastedUri = onPasteClipboardImage()
                        if (pastedUri != null) {
                            insertAtCursor("\n![剪贴板图片]($pastedUri)\n")
                            true
                        } else false
                    }
                    else -> false
                }
            }
            .pointerInput(noteId) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Scroll && event.keyboardModifiers.isPointerCtrlPressed) {
                            val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy != 0f) {
                                zoomScale = (zoomScale * if (dy < 0) 1.08f else 0.92f).coerceIn(0.6f, 2.5f)
                                if (zoomScale <= 1.01f) readerPanX = 0f
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
            },
    ) {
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
            CompactToolBtn("search", "查找", if (showFindReplace) accent else fgMuted) { showFindReplace = !showFindReplace }
            CompactToolBtn("file-down", "导出 PDF", fgMuted, onExportPdf)
            if (kotlin.math.abs(zoomScale - 1f) > 0.02f) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .clickable { zoomScale = 1f; readerPanX = 0f }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    BasicText("${(zoomScale * 100).roundToInt()}%", style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))

        // In-Note Find & Replace Bar (Ctrl+F)
        if (showFindReplace) {
            val matchCount = remember(markdown, findQuery) {
                if (findQuery.isEmpty()) 0
                else {
                    var count = 0
                    var idx = markdown.indexOf(findQuery, 0, ignoreCase = true)
                    while (idx != -1) {
                        count++
                        idx = markdown.indexOf(findQuery, idx + findQuery.length, ignoreCase = true)
                    }
                    count
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiLucideIcon(name = "search", size = 14.dp, tint = accent)
                Box(
                    modifier = Modifier
                        .width(150.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(bg)
                        .border(1.dp, borderCol, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    if (findQuery.isEmpty()) {
                        BasicText("查找内容…", style = TextStyle(fontSize = 12.sp, color = fgMuted.copy(alpha = 0.6f)))
                    }
                    BasicTextField(
                        value = findQuery,
                        onValueChange = { findQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 12.sp, color = fg),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BasicText(
                    text = if (findQuery.isEmpty()) "" else "$matchCount 处匹配",
                    style = TextStyle(fontSize = 11.sp, color = if (matchCount > 0) accent else fgMuted),
                )
                Box(
                    modifier = Modifier
                        .width(140.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(bg)
                        .border(1.dp, borderCol, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    if (replaceQuery.isEmpty()) {
                        BasicText("替换为…", style = TextStyle(fontSize = 12.sp, color = fgMuted.copy(alpha = 0.6f)))
                    }
                    BasicTextField(
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 12.sp, color = fg),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (matchCount > 0) accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable(enabled = matchCount > 0) {
                            val idx = markdown.indexOf(findQuery, 0, ignoreCase = true)
                            if (idx != -1) {
                                val updated = markdown.substring(0, idx) + replaceQuery + markdown.substring(idx + findQuery.length)
                                applyMarkdownAndSelection(updated, TextRange(idx + replaceQuery.length))
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    BasicText("替换", style = TextStyle(fontSize = 12.sp, color = if (matchCount > 0) accent else fgMuted))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (matchCount > 0) accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable(enabled = matchCount > 0) {
                            val updated = Regex(Regex.escape(findQuery), RegexOption.IGNORE_CASE).replace(markdown, Regex.escapeReplacement(replaceQuery))
                            applyMarkdownAndSelection(updated, TextRange(globalCursorOffset.coerceAtMost(updated.length)))
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    BasicText("全部替换", style = TextStyle(fontSize = 12.sp, color = if (matchCount > 0) accent else fgMuted))
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showFindReplace = false }
                        .padding(4.dp),
                ) {
                    MochiLucideIcon(name = "x", size = 14.dp, tint = fgMuted)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
        }

        // [[ Wikilink Autocomplete Strip (appears automatically when typing `[[`)
        val wikiQuery = remember(markdown, globalCursorOffset) {
            val pos = globalCursorOffset.coerceIn(0, markdown.length)
            val prefix = markdown.substring(0, pos)
            val openIdx = prefix.lastIndexOf("[[")
            if (openIdx != -1) {
                val after = prefix.substring(openIdx + 2)
                if (!after.contains("]]") && !after.contains("\n") && after.length <= 40) after else null
            } else null
        }
        val wikiSuggestions = remember(wikiQuery, allNotes) {
            if (wikiQuery == null) emptyList()
            else allNotes
                .filter { it.meta.id != noteId && (wikiQuery.isBlank() || it.meta.title.contains(wikiQuery, ignoreCase = true)) }
                .take(6)
        }
        if (wikiQuery != null && wikiSuggestions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiLucideIcon(name = "link", size = 12.dp, tint = accent)
                BasicText("补全双链：", style = TextStyle(fontSize = 11.sp, color = fgMuted))
                wikiSuggestions.forEach { target ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accent.copy(alpha = 0.12f))
                            .clickable {
                                val pos = globalCursorOffset.coerceIn(0, markdown.length)
                                val openIdx = markdown.substring(0, pos).lastIndexOf("[[")
                                if (openIdx != -1) {
                                    val replacement = "[[${target.meta.title}]]"
                                    val updated = markdown.substring(0, openIdx) + replacement + markdown.substring(pos)
                                    applyMarkdownAndSelection(updated, TextRange(openIdx + replacement.length))
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BasicText(target.meta.title, style = TextStyle(fontSize = 12.sp, color = accent, fontWeight = FontWeight.Medium))
                        BasicText(target.meta.type.zhName, style = TextStyle(fontSize = 10.sp, color = fgMuted))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
        }

        // Active Link Quick Action Strip (1-click open for URL / Wikilink under cursor in Live Preview & Source!)
        val activeCursorLink = remember(markdown, globalCursorOffset, viewMode) {
            if (viewMode == FolioViewMode.PREVIEW) null
            else findLinkAtOffset(markdown, globalCursorOffset)
        }
        if (activeCursorLink != null && wikiQuery == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surface)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (activeCursorLink) {
                    is DetectedFolioLink.WebUrl -> {
                        MochiLucideIcon(name = "external-link", size = 13.dp, tint = accent)
                        BasicText(
                            text = activeCursorLink.url,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 12.sp, color = fgMuted),
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accent.copy(alpha = 0.14f))
                                .clickable { PlatformBridge.openUrl(activeCursorLink.url) }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            BasicText("打开链接", style = TextStyle(fontSize = 12.sp, color = accent, fontWeight = FontWeight.SemiBold))
                        }
                    }
                    is DetectedFolioLink.Wikilink -> {
                        MochiLucideIcon(name = "link", size = 13.dp, tint = accent)
                        BasicText(
                            text = "双向链接：[[${activeCursorLink.display}]]",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 12.sp, color = fgMuted),
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accent.copy(alpha = 0.14f))
                                .clickable { onWikilinkClick(activeCursorLink.target) }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            BasicText("跳转笔记", style = TextStyle(fontSize = 12.sp, color = accent, fontWeight = FontWeight.SemiBold))
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
        }

        val folioContextMenuItems = remember(viewMode, folioUndoStack.size, folioRedoStack.size) {
            listOf(
                MochiItem(label = "复制选中", icon = { t -> MochiLucideIcon("copy", size = 14.dp, tint = t) }),
                MochiItem(label = "粘贴", icon = { t -> MochiLucideIcon("clipboard-paste", size = 14.dp, tint = t) }),
                MochiItem(label = "撤销 (Ctrl+Z)", divider = true, icon = { t -> MochiLucideIcon("undo-2", size = 14.dp, tint = t) }),
                MochiItem(label = "重做 (Ctrl+Y)", icon = { t -> MochiLucideIcon("redo-2", size = 14.dp, tint = t) }),
                MochiItem(label = "加粗 / 取消加粗 (Ctrl+B)", divider = true, icon = { t -> MochiLucideIcon("bold", size = 14.dp, tint = t) }),
                MochiItem(label = "斜体 / 取消斜体 (Ctrl+I)", icon = { t -> MochiLucideIcon("italic", size = 14.dp, tint = t) }),
                MochiItem(label = "下划线 (Ctrl+U)", icon = { t -> MochiLucideIcon("underline", size = 14.dp, tint = t) }),
                MochiItem(label = "高亮 (Ctrl+Shift+H)", icon = { t -> MochiLucideIcon("highlighter", size = 14.dp, tint = t) }),
                MochiItem(label = "行内代码 (Ctrl+E)", icon = { t -> MochiLucideIcon("code", size = 14.dp, tint = t) }),
                MochiItem(label = "插入公式", divider = true, icon = { t -> MochiLucideIcon("sigma", size = 14.dp, tint = t) }),
                MochiItem(label = "插入表格", icon = { t -> MochiLucideIcon("table", size = 14.dp, tint = t) }),
                MochiItem(label = "插入图片", icon = { t -> MochiLucideIcon("image", size = 14.dp, tint = t) }),
                MochiItem(label = "查找与替换 (Ctrl+F)", divider = true, icon = { t -> MochiLucideIcon("search", size = 14.dp, tint = t) }),
                MochiItem(label = "导出 PDF", icon = { t -> MochiLucideIcon("file-down", size = 14.dp, tint = t) }),
            )
        }

        EditorRightClickMenuHost(
            items = folioContextMenuItems,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            onItemClick = { idx ->
                when (idx) {
                    0 -> {
                        val sMin = minOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)
                        val sMax = maxOf(globalSelection.start, globalSelection.end).coerceIn(0, markdown.length)
                        val textToCopy = if (sMin < sMax) markdown.substring(sMin, sMax) else markdown
                        PlatformBridge.copyTextToClipboard(textToCopy)
                    }
                    1 -> {
                        val pastedImg = onPasteClipboardImage()
                        if (pastedImg != null) {
                            insertAtCursor("\n![剪贴板图片]($pastedImg)\n")
                        } else {
                            PlatformBridge.readTextFromClipboard()?.let { insertAtCursor(it) }
                        }
                    }
                    2 -> performUndo()
                    3 -> performRedo()
                    4 -> wrapSelectionOrInsert("**", "**")
                    5 -> wrapSelectionOrInsert("*", "*")
                    6 -> wrapSelectionOrInsert("<u>", "</u>")
                    7 -> wrapSelectionOrInsert("==", "==")
                    8 -> wrapSelectionOrInsert("`", "`")
                    9 -> wrapSelectionOrInsert("$", "$", "E = mc^2")
                    10 -> insertAtCursor("\n| 列 1 | 列 2 |\n| --- | --- |\n| 值 A | 值 B |\n")
                    11 -> onInsertImage()
                    12 -> showFindReplace = !showFindReplace
                    13 -> onExportPdf()
                }
            },
        ) {
        Box(modifier = Modifier.fillMaxSize()) {
            when (viewMode) {
                FolioViewMode.LIVE -> {
                    ObsidianInlineFlowDocument(
                        noteId = noteId,
                        markdown = markdown,
                        cas = cas,
                        isDark = isDark,
                        contentFontFamily = contentFontFamily,
                        zoomScale = zoomScale,
                        allNotes = allNotes,
                        backlinks = backlinks,
                        onOpenNoteById = onOpenNoteById,
                        onResolveEmbedGrid = onResolveEmbedGrid,
                        onResolveEmbedCanvas = onResolveEmbedCanvas,
                        jumpToLineRequest = jumpToLineRequest,
                        globalSelection = globalSelection,
                        selectionSyncToken = selectionSyncToken,
                        onSelectionGlobalChange = {
                            globalSelection = it
                            onGlobalSelectionChange(it)
                        },
                        onCursorAnchorChange = { cursorAnchorInRoot = it },
                        onBeforeTypingEdit = { pushUndoSnapshot(markdown, globalSelection, force = false) },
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
                        zoomScale = zoomScale,
                        panX = readerPanX,
                        onZoomPanChange = { nextZoom, nextPanX ->
                            zoomScale = nextZoom
                            readerPanX = nextPanX
                        },
                        allNotes = allNotes,
                        backlinks = backlinks,
                        onOpenNoteById = onOpenNoteById,
                        onResolveEmbedGrid = onResolveEmbedGrid,
                        onResolveEmbedCanvas = onResolveEmbedCanvas,
                        jumpToLineRequest = jumpToLineRequest,
                        onMarkdownChange = onMarkdownChange,
                        onWikilinkClick = onWikilinkClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                FolioViewMode.SOURCE -> {
                    PlainSourceEditor(
                        tfv = sourceTfv,
                        onTfvChange = { rawNext ->
                            val next = applySmartAutoWrapIfNeeded(sourceTfv, rawNext) ?: rawNext
                            val changed = next.text != sourceTfv.text
                            if (changed) pushUndoSnapshot(sourceTfv.text, sourceTfv.selection, force = false)
                            sourceTfv = next
                            globalSelection = next.selection
                            onGlobalSelectionChange(next.selection)
                            if (changed) onMarkdownChange(next.text)
                        },
                        onCursorAnchorChange = { cursorAnchorInRoot = it },
                        jumpToLineRequest = jumpToLineRequest,
                        fg = fg,
                        fgMuted = fgMuted,
                        accent = accent,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Cursor-anchored Slash Command Menu Popup (Mochi-styled, Tab/Up/Down to select, Enter to confirm!)
            if (showSlashPopup) {
                val anchor = cursorAnchorInRoot
                val popupOffset = if (anchor != null) {
                    IntOffset(
                        x = (anchor.x - editorOriginInRoot.x).roundToInt().coerceAtLeast(16),
                        y = (anchor.y - editorOriginInRoot.y - 36f).roundToInt().coerceAtLeast(12),
                    )
                } else {
                    IntOffset(36, 48)
                }
                Popup(
                    alignment = Alignment.TopStart,
                    offset = popupOffset,
                    onDismissRequest = { slashDismissedAt = slashMatch?.first },
                    properties = PopupProperties(focusable = false),
                ) {
                    Column(
                        modifier = Modifier
                            .width(236.dp)
                            .shadow(10.dp, MochiTheme.shapes.medium)
                            .clip(MochiTheme.shapes.medium)
                            .background(palette.surfaceContainerHigh)
                            .border(1.dp, borderCol, MochiTheme.shapes.medium)
                            .padding(vertical = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            BasicText("斜杠命令", style = MochiTheme.textStyles.labelSmall.copy(color = accent, fontWeight = FontWeight.SemiBold))
                            BasicText("Tab 切换 / Enter 确认", style = MochiTheme.textStyles.labelSmall.copy(color = fgMuted))
                        }
                        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(1.dp).background(borderCol))
                        slashCandidates.take(8).forEachIndexed { idx, cmd ->
                            val selected = idx == slashSelectedIdx.coerceIn(0, slashCandidates.lastIndex)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                    .clip(MochiTheme.shapes.small)
                                    .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable { confirmSlashCommand(cmd) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MochiLucideIcon(name = cmd.icon, size = 14.dp, tint = if (selected) accent else fgMuted)
                                BasicText(
                                    text = cmd.label,
                                    style = MochiTheme.textStyles.bodySmall.copy(
                                        color = if (selected) accent else fg,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                BasicText("/${cmd.id}", style = MochiTheme.textStyles.labelSmall.copy(color = fgMuted))
                            }
                        }
                    }
                }
            }
        }
        }

        // Mobile Markdown Quick Keyboard Toolbar: only shown when the soft keyboard (IME) is open
        // so when reading/scrolling without keyboard, document content renders 100% behind the bottom gesture pill!
        val imeOpen = WindowInsets.ime.asPaddingValues().calculateBottomPadding() > 0.dp
        if (isCompactMobile && viewMode != FolioViewMode.PREVIEW && imeOpen) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val quickActions: List<Pair<String, () -> Unit>> = listOf(
                    "/" to { insertAtCursor("/") },
                    "#" to {
                        val (nextMd, nextPos) = applyLineHeadingLevel(markdown, globalCursorOffset, 2)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                    },
                    "待办" to {
                        val (nextMd, nextPos) = toggleTaskPrefixAtCursor(markdown, globalCursorOffset)
                        applyMarkdownAndSelection(nextMd, TextRange(nextPos))
                    },
                    "B" to { wrapSelectionOrInsert("**", "**") },
                    "I" to { wrapSelectionOrInsert("*", "*") },
                    "U" to { wrapSelectionOrInsert("<u>", "</u>") },
                    "==" to { wrapSelectionOrInsert("==", "==") },
                    "~~" to { wrapSelectionOrInsert("~~", "~~") },
                    "$" to { wrapSelectionOrInsert("$", "$") },
                    "[[" to { wrapSelectionOrInsert("[[", "]]") },
                    "`" to { wrapSelectionOrInsert("`", "`") },
                    "()" to { wrapSelectionOrInsert("(", ")") },
                    "缩进" to {
                        val next = applyTabIndent(TextFieldValue(markdown, globalSelection), unindent = false)
                        applyMarkdownAndSelection(next.text, next.selection)
                    },
                    "表格" to { insertAtCursor("\n| A | B |\n| --- | --- |\n| 1 | 2 |\n") },
                )
                quickActions.forEach { (lbl, action) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.surfaceContainerHigh)
                            .clickable(onClick = action)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        BasicText(lbl, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = fg))
                    }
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
    zoomScale: Float,
    allNotes: List<NoteSummary>,
    backlinks: List<Pair<NoteSummary, String>>,
    onOpenNoteById: (String) -> Unit,
    onResolveEmbedGrid: (String) -> GridDocument?,
    onResolveEmbedCanvas: (String) -> ExcalidrawDocument?,
    jumpToLineRequest: Pair<Int, Long>?,
    globalSelection: TextRange,
    selectionSyncToken: Long,
    onSelectionGlobalChange: (TextRange) -> Unit,
    onCursorAnchorChange: (Offset) -> Unit,
    onBeforeTypingEdit: () -> Unit,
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

    val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = modifier.verticalScroll(scroll),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = (820f * zoomScale.coerceAtLeast(1f)).dp)
                .fillMaxWidth()
                .padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 24.dp + navBottomPad),
            verticalArrangement = Arrangement.spacedBy((10f * zoomScale).dp),
        ) {
            segments.forEachIndexed { segIdx, seg ->
                val segStartChar = lineStarts.getOrElse(seg.startLine) { 0 }
                val requester = requesterFor(segIdx)

                when (seg) {
                    is DocSegment.TextFlow -> {
                        val isEditingText = activeSegIdx == segIdx
                        if (!isEditingText && seg.raw.isNotBlank()) {
                            // 100% IDENTICAL to Reading Mode: real JLaTeXMath inline images, MochiCheckbox, links, typography!
                            val flowBlocks = remember(seg.raw) { ObsidianMarkdownParser.parseBlocks(seg.raw) }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { moveFocusToSegment(segIdx, placeAtEnd = false) },
                                verticalArrangement = Arrangement.spacedBy((10f * zoomScale).dp),
                            ) {
                                flowBlocks.forEach { block ->
                                    RenderFolioBlock(
                                        block = block,
                                        markdown = markdown,
                                        lineOffset = seg.startLine,
                                        cas = cas,
                                        isDark = isDark,
                                        contentFontFamily = contentFontFamily,
                                        zoomScale = zoomScale,
                                        allNotes = allNotes,
                                        onResolveEmbedGrid = onResolveEmbedGrid,
                                        onResolveEmbedCanvas = onResolveEmbedCanvas,
                                        onMarkdownChange = onMarkdownChange,
                                        onWikilinkClick = onWikilinkClick,
                                        fg = fg,
                                        fgMuted = fgMuted,
                                        accent = accent,
                                        codeBg = codeBg,
                                        surface = surface,
                                        borderCol = borderCol,
                                        calloutContainerBg = palette.primaryContainer,
                                    )
                                }
                            }
                        } else {
                        var tfv by remember(noteId, segIdx) { mutableStateOf(TextFieldValue(seg.raw)) }
                        var hadFocus by remember(noteId, segIdx) { mutableStateOf(false) }
                        var textLayout by remember(noteId, segIdx) { mutableStateOf<TextLayoutResult?>(null) }
                        var fieldPosInRoot by remember(noteId, segIdx) { mutableStateOf(Offset.Zero) }
                        val bringIntoView = remember(noteId, segIdx) { BringIntoViewRequester() }
                        if (tfv.text != seg.raw) {
                            val localS = (globalSelection.start - segStartChar).coerceIn(0, seg.raw.length)
                            val localE = (globalSelection.end - segStartChar).coerceIn(0, seg.raw.length)
                            tfv = TextFieldValue(seg.raw, TextRange(localS, localE))
                        }
                        LaunchedEffect(selectionSyncToken) {
                            if (activeSegIdx == segIdx && selectionSyncToken > 0L) {
                                val localS = (globalSelection.start - segStartChar).coerceIn(0, tfv.text.length)
                                val localE = (globalSelection.end - segStartChar).coerceIn(0, tfv.text.length)
                                if (tfv.selection.start != localS || tfv.selection.end != localE) {
                                    tfv = tfv.copy(selection = TextRange(localS, localE))
                                }
                            }
                        }
                        LaunchedEffect(focusHandoff) {
                            val req = focusHandoff
                            if (req != null && req.first == segIdx) {
                                val pos = if (req.second) tfv.text.length else 0
                                tfv = tfv.copy(selection = TextRange(pos))
                                onSelectionGlobalChange(TextRange(segStartChar + pos))
                                withFrameNanos { }
                                runCatching { bringIntoView.bringIntoView() }
                                runCatching { requester.requestFocus() }
                            }
                        }
                        val transformation = remember(tfv.selection, activeSegIdx == segIdx, fg, fgMuted, accent, codeBg, zoomScale) {
                            val effSel = if (activeSegIdx == segIdx) tfv.selection else null
                            LivePreviewVisualTransformation(
                                selection = effSel,
                                textColor = fg,
                                syntaxMutedColor = fgMuted.copy(alpha = 0.55f),
                                accentColor = accent,
                                codeBgColor = codeBg,
                                mathColor = mathColor,
                                zoomScale = zoomScale,
                            )
                        }
                        LaunchedEffect(tfv.selection, textLayout, fieldPosInRoot, activeSegIdx) {
                            val layout = textLayout
                            if (activeSegIdx == segIdx && layout != null && layout.layoutInput.text.isNotEmpty()) {
                                val maxT = layout.layoutInput.text.length
                                val tPos = transformation.lastOffsetMapping
                                    .originalToTransformed(tfv.selection.end.coerceIn(0, tfv.text.length))
                                    .coerceIn(0, maxT)
                                runCatching {
                                    val rect = layout.getCursorRect(tPos)
                                    onCursorAnchorChange(fieldPosInRoot + Offset(rect.left, rect.bottom))
                                }
                            }
                        }
                        BasicTextField(
                            value = tfv,
                            onValueChange = { rawNext ->
                                val next = applySmartAutoWrapIfNeeded(tfv, rawNext) ?: applySmartEnterIfNeeded(tfv.text, rawNext)
                                val changed = next.text != tfv.text
                                if (changed) onBeforeTypingEdit()
                                tfv = next
                                onSelectionGlobalChange(TextRange(segStartChar + next.selection.start, segStartChar + next.selection.end))
                                if (changed) {
                                    onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, next.text))
                                }
                            },
                            onTextLayout = { textLayout = it },
                            visualTransformation = transformation,
                            textStyle = TextStyle(fontSize = (15f * zoomScale).sp, lineHeight = (27f * zoomScale).sp, color = fg, fontFamily = contentFontFamily),
                            cursorBrush = SolidColor(accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords -> fieldPosInRoot = coords.positionInRoot() }
                                .bringIntoViewRequester(bringIntoView)
                                .focusRequester(requester)
                                .pointerInput(noteId, segIdx, seg.raw) {
                                    awaitPointerEventScope {
                                        var downPos = Offset.Zero
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val ch = ev.changes.firstOrNull() ?: continue
                                            when (ev.type) {
                                                PointerEventType.Press -> downPos = ch.position
                                                PointerEventType.Release -> {
                                                    val dist = kotlin.math.hypot(ch.position.x - downPos.x, ch.position.y - downPos.y)
                                                    val layout = textLayout
                                                    if (dist < 10f && layout != null) {
                                                        val tOff = layout.getOffsetForPosition(ch.position)
                                                        val origOff = transformation.lastOffsetMapping
                                                            .transformedToOriginal(tOff)
                                                            .coerceIn(0, tfv.text.length)
                                                        val link = findLinkAtOffset(tfv.text, origOff)
                                                        val ctrlClick = ev.keyboardModifiers.isPointerCtrlPressed
                                                        val alreadyEditingThisLink = activeSegIdx == segIdx &&
                                                            findLinkAtOffset(tfv.text, tfv.selection.start) == link
                                                        if (link != null && (ctrlClick || !alreadyEditingThisLink)) {
                                                            when (link) {
                                                                is DetectedFolioLink.WebUrl -> PlatformBridge.openUrl(link.url)
                                                                is DetectedFolioLink.Wikilink -> onWikilinkClick(link.target)
                                                            }
                                                        }
                                                    }
                                                }
                                                else -> Unit
                                            }
                                        }
                                    }
                                }
                                .onFocusChanged { f ->
                                    if (f.isFocused) {
                                        hadFocus = true
                                        activeSegIdx = segIdx
                                        onSelectionGlobalChange(TextRange(segStartChar + tfv.selection.start, segStartChar + tfv.selection.end))
                                    } else if (hadFocus && activeSegIdx == segIdx) {
                                        activeSegIdx = null
                                    }
                                }
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    if (ev.key == Key.Tab) {
                                        val next = applyTabIndent(tfv, unindent = ev.isShiftPressed)
                                        val changed = next.text != tfv.text
                                        tfv = next
                                        onSelectionGlobalChange(TextRange(segStartChar + next.selection.start, segStartChar + next.selection.end))
                                        if (changed) {
                                            onMarkdownChange(replaceLineRange(markdown, seg.startLine, seg.endLine, next.text))
                                        }
                                        return@onPreviewKeyEvent true
                                    }
                                    if (ev.isShiftPressed) return@onPreviewKeyEvent false
                                    if (ev.key == Key.Escape) {
                                        activeSegIdx = null
                                        return@onPreviewKeyEvent true
                                    }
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
                                                        onSelectionGlobalChange(TextRange(segStartChar + tfv.text.length))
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
                                                        onSelectionGlobalChange(TextRange(segStartChar + nextOrig))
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
                                                        onSelectionGlobalChange(TextRange(segStartChar))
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
                                                        onSelectionGlobalChange(TextRange(segStartChar + prevOrig))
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
                                    onSelectionGlobalChange(TextRange(segStartChar + pos))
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
                                        onSelectionGlobalChange(TextRange(segStartChar + next.selection.start, segStartChar + next.selection.end))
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
                                is DocSegment.NoteEmbed -> EmbeddedNoteCard(
                                    targetTitle = seg.targetTitle,
                                    allNotes = allNotes,
                                    onResolveEmbedGrid = onResolveEmbedGrid,
                                    onResolveEmbedCanvas = onResolveEmbedCanvas,
                                    fg = fg,
                                    fgMuted = fgMuted,
                                    accent = accent,
                                    surface = surface,
                                    codeBg = codeBg,
                                    borderCol = borderCol,
                                    onOpenNote = { onWikilinkClick(seg.targetTitle) },
                                    onEditRaw = { moveFocusToSegment(segIdx, false) },
                                )
                                is DocSegment.QuoteEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    RenderFolioBlock(
                                        block = MarkdownBlock.Quote(seg.body, seg.startLine),
                                        markdown = markdown,
                                        lineOffset = 0,
                                        cas = cas,
                                        isDark = isDark,
                                        contentFontFamily = contentFontFamily,
                                        zoomScale = zoomScale,
                                        allNotes = allNotes,
                                        onResolveEmbedGrid = onResolveEmbedGrid,
                                        onResolveEmbedCanvas = onResolveEmbedCanvas,
                                        onMarkdownChange = onMarkdownChange,
                                        onWikilinkClick = onWikilinkClick,
                                        fg = fg,
                                        fgMuted = fgMuted,
                                        accent = accent,
                                        codeBg = codeBg,
                                        surface = surface,
                                        borderCol = borderCol,
                                        calloutContainerBg = palette.primaryContainer,
                                    )
                                }
                                is DocSegment.DividerEmbed -> Box(Modifier.fillMaxWidth().clickable { moveFocusToSegment(segIdx, false) }) {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(borderCol))
                                }
                                is DocSegment.TextFlow -> Unit
                            }
                        }
                    }
                }
            }
            if (backlinks.isNotEmpty()) {
                FolioBacklinksFooter(
                    backlinks = backlinks,
                    fg = fg,
                    fgMuted = fgMuted,
                    accent = accent,
                    surface = surface,
                    borderCol = borderCol,
                    onOpenNoteById = onOpenNoteById,
                )
            }
        }
    }
}

@Composable
private fun FolioBacklinksFooter(
    backlinks: List<Pair<NoteSummary, String>>,
    fg: Color,
    fgMuted: Color,
    accent: Color,
    surface: Color,
    borderCol: Color,
    onOpenNoteById: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(surface)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MochiLucideIcon(name = if (expanded) "chevron-down" else "chevron-right", size = 14.dp, tint = fgMuted)
            MochiLucideIcon(name = "link-2", size = 14.dp, tint = accent)
            BasicText(
                text = "反向链接 (${backlinks.size})",
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg),
            )
        }
        if (expanded) {
            backlinks.forEach { (srcNote, snippet) ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenNoteById(srcNote.meta.id) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BasicText(
                        text = srcNote.meta.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = accent),
                    )
                    BasicText(
                        text = snippet,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontSize = 12.sp, color = fgMuted),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlainSourceEditor(
    tfv: TextFieldValue,
    onTfvChange: (TextFieldValue) -> Unit,
    onCursorAnchorChange: (Offset) -> Unit = {},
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
    var fieldPosInRoot by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(tfv.selection, textLayout, fieldPosInRoot) {
        val layout = textLayout
        if (layout != null && layout.layoutInput.text.isNotEmpty()) {
            val pos = tfv.selection.end.coerceIn(0, layout.layoutInput.text.length)
            runCatching {
                val rect = layout.getCursorRect(pos)
                onCursorAnchorChange(fieldPosInRoot + Offset(rect.left, rect.bottom))
            }
        }
    }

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
                modifier = Modifier
                    .widthIn(min = 640.dp)
                    .onGloballyPositioned { coords -> fieldPosInRoot = coords.positionInRoot() }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Tab) {
                            onTfvChange(applyTabIndent(tfv, unindent = ev.isShiftPressed))
                            true
                        } else false
                    },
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
    zoomScale: Float,
    panX: Float,
    onZoomPanChange: (Float, Float) -> Unit,
    allNotes: List<NoteSummary>,
    backlinks: List<Pair<NoteSummary, String>>,
    onOpenNoteById: (String) -> Unit,
    onResolveEmbedGrid: (String) -> GridDocument?,
    onResolveEmbedCanvas: (String) -> ExcalidrawDocument?,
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
    val curZoom by rememberUpdatedState(zoomScale)
    val curPanX by rememberUpdatedState(panX)
    val curOnZoomPan by rememberUpdatedState(onZoomPanChange)

    LaunchedEffect(jumpToLineRequest) {
        val targetLine = jumpToLineRequest?.first ?: return@LaunchedEffect
        val idx = blocks.indexOfFirst { it.lineIndex >= targetLine }.coerceAtLeast(0)
        if (blocks.isNotEmpty()) listState.animateScrollToItem(idx)
    }

    Box(
        modifier = modifier
            .clipToBounds()
            // Two-finger pinch-to-zoom & pan in Reading Mode (single-finger scroll remains 100% native!)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            val zDelta = event.calculateZoom()
                            val pDelta = event.calculatePan()
                            if (zDelta != 1f || pDelta != Offset.Zero) {
                                val nextZ = (curZoom * zDelta).coerceIn(0.6f, 2.5f)
                                val maxPan = ((nextZ - 1f).coerceAtLeast(0f) * 320f)
                                val nextX = if (nextZ <= 1.01f) 0f else (curPanX + pDelta.x).coerceIn(-maxPan, maxPan)
                                curOnZoomPan(nextZ, nextX)
                                if (pDelta.y != 0f) {
                                    listState.dispatchRawDelta(-pDelta.y)
                                }
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                }
            },
        contentAlignment = Alignment.TopCenter,
    ) {
        val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 24.dp + navBottomPad),
            modifier = Modifier
                .widthIn(max = (820f * zoomScale.coerceAtLeast(1f)).dp)
                .fillMaxSize()
                .graphicsLayer { translationX = panX },
            verticalArrangement = Arrangement.spacedBy((10f * zoomScale).dp),
        ) {
            itemsIndexed(blocks, key = { idx, b -> "${b.lineIndex}-$idx-${b::class.simpleName}" }) { _, block ->
                RenderFolioBlock(
                    block = block,
                    markdown = markdown,
                    lineOffset = 0,
                    cas = cas,
                    isDark = isDark,
                    contentFontFamily = contentFontFamily,
                    zoomScale = zoomScale,
                    allNotes = allNotes,
                    onResolveEmbedGrid = onResolveEmbedGrid,
                    onResolveEmbedCanvas = onResolveEmbedCanvas,
                    onMarkdownChange = onMarkdownChange,
                    onWikilinkClick = onWikilinkClick,
                    fg = fg,
                    fgMuted = fgMuted,
                    accent = accent,
                    codeBg = codeBg,
                    surface = surface,
                    borderCol = borderCol,
                    calloutContainerBg = palette.primaryContainer,
                )
            }
            if (backlinks.isNotEmpty()) {
                item(key = "folio-backlinks-footer") {
                    FolioBacklinksFooter(
                        backlinks = backlinks,
                        fg = fg,
                        fgMuted = fgMuted,
                        accent = accent,
                        surface = surface,
                        borderCol = borderCol,
                        onOpenNoteById = onOpenNoteById,
                    )
                }
            }
        }
    }
}

/**
 * Single source of truth for rendering EVERY Markdown block identically across BOTH
 * Live Preview (`流式编辑`) and Reading Mode (`阅读模式`).
 */
@Composable
private fun RenderFolioBlock(
    block: MarkdownBlock,
    markdown: String,
    lineOffset: Int,
    cas: ContentAddressedStore,
    isDark: Boolean,
    contentFontFamily: FontFamily,
    zoomScale: Float,
    allNotes: List<NoteSummary>,
    onResolveEmbedGrid: (String) -> GridDocument?,
    onResolveEmbedCanvas: (String) -> ExcalidrawDocument?,
    onMarkdownChange: (String) -> Unit,
    onWikilinkClick: (String) -> Unit,
    fg: Color,
    fgMuted: Color,
    accent: Color,
    codeBg: Color,
    surface: Color,
    borderCol: Color,
    calloutContainerBg: Color,
) {
    when (block) {
        is MarkdownBlock.Heading -> {
            val base = when (block.level) { 1 -> 26f; 2 -> 21f; 3 -> 18f; else -> 16f }
            val size = (base * zoomScale).sp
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
            val embedMatch = Regex("^!\\[\\[([^\\]]+)\\]\\]$").matchEntire(block.text.trim())
            if (embedMatch != null) {
                val title = embedMatch.groupValues[1].substringBefore("|").substringBefore("#").trim()
                EmbeddedNoteCard(
                    targetTitle = title,
                    allNotes = allNotes,
                    onResolveEmbedGrid = onResolveEmbedGrid,
                    onResolveEmbedCanvas = onResolveEmbedCanvas,
                    fg = fg,
                    fgMuted = fgMuted,
                    accent = accent,
                    surface = surface,
                    codeBg = codeBg,
                    borderCol = borderCol,
                    onOpenNote = { onWikilinkClick(title) },
                    onEditRaw = null,
                )
            } else {
                RichInlineText(
                    raw = block.text,
                    style = TextStyle(fontSize = (15f * zoomScale).sp, lineHeight = (27f * zoomScale).sp, color = fg, fontFamily = contentFontFamily),
                    accentColor = accent,
                    codeBg = codeBg,
                    fg = fg,
                    onWikilinkClick = onWikilinkClick,
                )
            }
        }
        is MarkdownBlock.TaskItem -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MochiCheckbox(
                    checked = block.checked,
                    onCheckedChange = {
                        onMarkdownChange(ObsidianMarkdownParser.toggleTaskAtLine(markdown, lineOffset + block.lineIndex))
                    },
                )
                RichInlineText(
                    raw = block.text,
                    style = TextStyle(
                        fontSize = (15f * zoomScale).sp,
                        lineHeight = (25f * zoomScale).sp,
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
                BasicText(block.ordinal?.let { "$it." } ?: "•", style = TextStyle(fontSize = (15f * zoomScale).sp, color = accent, fontWeight = FontWeight.Bold))
                RichInlineText(
                    raw = block.text,
                    style = TextStyle(fontSize = (15f * zoomScale).sp, lineHeight = (25f * zoomScale).sp, color = fg, fontFamily = contentFontFamily),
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
                    style = TextStyle(fontSize = (14f * zoomScale).sp, color = fgMuted, fontStyle = FontStyle.Italic, fontFamily = contentFontFamily),
                    accentColor = accent,
                    codeBg = codeBg,
                    fg = fgMuted,
                    onWikilinkClick = onWikilinkClick,
                )
            }
        }
        is MarkdownBlock.Callout -> FolioCalloutCard(block.kind, block.title, block.body, fg, accent, codeBg, calloutContainerBg, contentFontFamily, onWikilinkClick)
        is MarkdownBlock.CodeBlock -> FolioCodeCard(block.language, block.code, fg, fgMuted, codeBg)
        is MarkdownBlock.LatexBlock -> LatexBlockView(block.expression, fg, isDark, surface, borderCol)
        is MarkdownBlock.MermaidDiagram -> MermaidDiagramView(block.source, isDark, accent)
        is MarkdownBlock.FunctionGraph -> FunctionGraphView(block.source, isDark, accent)
        is MarkdownBlock.Table -> FolioTableCard(block.headers, block.rows, fg, accent, codeBg, borderCol, contentFontFamily, onWikilinkClick)
        is MarkdownBlock.ImageEmbed -> FolioImageEmbedView(block.alt, block.target, block.blobSha256, cas, fgMuted, surface, borderCol)
        is MarkdownBlock.Divider -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(borderCol))
    }
}

@Composable
internal fun FolioTableCard(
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
internal fun FolioCalloutCard(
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
internal fun FolioCodeCard(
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
internal fun LatexBlockView(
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
                modifier = Modifier.height((bmp.height / 2.0f).coerceIn(28f, 120f).dp),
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
internal fun FolioImageEmbedView(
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
internal fun RichInlineText(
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
            "(<https?://[^>\\s\\n]+>|\\[[^\\]\\n]+\\]\\([^)\\n]+\\)|https?://[^\\s<>()\\[\\]\"']+|<u>[^<\\n]+</u>|\\*\\*\\*[^*]+\\*\\*\\*|\\*\\*[^*]+\\*\\*|==[^=]+==|~~[^~]+~~|(?<!~)~[^~\\s\\n]+~(?!~)|\\^[^^\\s\\n]+\\^|`[^`]+`|\\[\\[[^\\]]+\\]\\]|\\$[^$\\n]+\\$|\\*[^*]+\\*)",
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
                            linkInteractionListener = { PlatformBridge.openUrl(normalizeExternalUrl(url)) },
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
                            linkInteractionListener = { PlatformBridge.openUrl(normalizeExternalUrl(url)) },
                        )
                    )
                    append(label)
                    pop()
                }
                token.startsWith("http://", true) || token.startsWith("https://", true) -> {
                    val clean = token.trimEnd('.', ',', ';', ')', ']', '。', '，')
                    val trailing = token.removePrefix(clean)
                    pushLink(
                        LinkAnnotation.Clickable(
                            tag = "url",
                            styles = TextLinkStyles(
                                style = SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                            ),
                            linkInteractionListener = { PlatformBridge.openUrl(clean) },
                        )
                    )
                    append(clean)
                    pop()
                    if (trailing.isNotEmpty()) append(trailing)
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
                    val bmp = PlatformBridge.renderLatex(expr, fontSizePx = 18f, colorArgb = argb)
                    if (bmp != null) {
                        val id = "math_${mathIdx++}"
                        val widthSp = (bmp.width * 0.52f).coerceIn(16f, 360f).sp
                        val heightSp = (bmp.height * 0.52f).coerceIn(16f, 44f).sp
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

@Composable
private fun EmbeddedNoteCard(
    targetTitle: String,
    allNotes: List<NoteSummary>,
    onResolveEmbedGrid: (String) -> GridDocument?,
    onResolveEmbedCanvas: (String) -> ExcalidrawDocument?,
    fg: Color,
    fgMuted: Color,
    accent: Color,
    surface: Color,
    codeBg: Color,
    borderCol: Color,
    onOpenNote: () -> Unit,
    onEditRaw: (() -> Unit)?,
) {
    val target = remember(targetTitle, allNotes) {
        allNotes.firstOrNull { it.meta.title.equals(targetTitle, ignoreCase = true) }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(surface)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val icon = when (target?.meta?.type) {
                    NoteType.CANVAS -> "pen-tool"
                    NoteType.GRID -> "table"
                    else -> "file-text"
                }
                MochiLucideIcon(name = icon, size = 14.dp, tint = accent)
                BasicText(
                    text = "${target?.meta?.type?.zhName ?: "笔记"}  $targetTitle",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onEditRaw != null) {
                    BasicText(
                        text = "编辑源码",
                        style = TextStyle(fontSize = 11.sp, color = fgMuted),
                        modifier = Modifier.clickable(onClick = onEditRaw),
                    )
                }
                BasicText(
                    text = "打开编辑",
                    style = TextStyle(fontSize = 11.sp, color = accent, fontWeight = FontWeight.Medium),
                    modifier = Modifier.clickable(onClick = onOpenNote),
                )
            }
        }

        when (target?.meta?.type) {
            NoteType.GRID -> {
                val grid = remember(target.meta.id) { onResolveEmbedGrid(target.meta.id) }
                if (grid != null && grid.cells.isNotEmpty()) {
                    val eval = remember(grid.cells) { FormulaEngine(grid.cells).evaluateAll() }
                    val coords = grid.cells.keys.mapNotNull { CellCoord.parseAddress(it) }
                    val maxR = (coords.maxOfOrNull { it.first } ?: 0).coerceAtMost(5)
                    val maxC = (coords.maxOfOrNull { it.second } ?: 0).coerceAtMost(5)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).border(0.5.dp, borderCol, RoundedCornerShape(6.dp))) {
                        for (r in 0..maxR) {
                            Row(Modifier.fillMaxWidth().background(if (r == 0) codeBg else Color.Transparent)) {
                                for (c in 0..maxC) {
                                    val txt = eval[CellCoord.toAddress(r, c)]?.displayString().orEmpty()
                                    Box(Modifier.weight(1f).border(0.5.dp, borderCol).padding(horizontal = 6.dp, vertical = 4.dp)) {
                                        BasicText(
                                            text = txt,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(fontSize = 12.sp, fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal, color = fg),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    BasicText("（空算表）", style = TextStyle(fontSize = 12.sp, color = fgMuted))
                }
            }
            NoteType.CANVAS -> {
                val doc = remember(target.meta.id) { onResolveEmbedCanvas(target.meta.id) }
                val activeElems = doc?.elements?.filterNot { it.isDeleted }.orEmpty()
                val pdfCount = doc?.renakoPdfPages?.size ?: 0
                if (activeElems.isNotEmpty() || pdfCount > 0) {
                    val textSnippets = activeElems.filter { it.type == "text" && !it.text.isNullOrBlank() }.take(3).mapNotNull { it.text }
                    BasicText(
                        text = "包含 ${activeElems.size} 个图形元素" + if (pdfCount > 0) "，$pdfCount 页 PDF 批注" else "",
                        style = TextStyle(fontSize = 12.sp, color = fgMuted),
                    )
                    if (textSnippets.isNotEmpty()) {
                        BasicText(
                            text = textSnippets.joinToString("  |  "),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 12.sp, color = fg),
                        )
                    }
                } else {
                    BasicText("（空绘板）", style = TextStyle(fontSize = 12.sp, color = fgMuted))
                }
            }
            else -> {
                BasicText(
                    text = target?.preview?.ifBlank { "点击「打开编辑」查看或创建笔记" } ?: "未找到笔记「$targetTitle」，点击创建",
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 12.sp, color = fgMuted),
                )
            }
        }
    }
}
