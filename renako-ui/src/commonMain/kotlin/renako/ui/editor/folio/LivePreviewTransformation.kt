package renako.ui.editor.folio

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp

/**
 * Describes a rich visual block (Table, Callout, Code, LaTeX, Mermaid, Function Graph, CAS Image)
 * located at [startChar]..[endChar] (inclusive of lines [startLine]..[endLine]) inside the
 * single continuous Markdown document.
 */
data class LiveBlockSlot(
    val startLine: Int,
    val endLine: Int,
    val startChar: Int,
    val endChar: Int,
    val reservedHeightSp: Float,
)

/**
 * Single-document, cursor-steered Live Preview VisualTransformation using `OffsetMapping.Identity`.
 *
 * - Arrow keys & IME move seamlessly across the ENTIRE document with ZERO separate edit boxes.
 * - Whenever the cursor is OUTSIDE a [LiveBlockSlot], those lines reserve exact vertical space
 *   (`ParagraphStyle(lineHeight = ...)`) and become transparent so the identical Reading-Mode
 *   Composable renders directly in place.
 * - The instant the cursor enters that block (by arrow key or click), raw Markdown source reveals
 *   automatically; the instant the cursor leaves, rendered preview returns automatically.
 * - Inline Markdown (`**`, `*`, `~~`, `` ` ``, `[[wikilink]]`, `$inline math$`, `#tag`, `- [ ]`)
 *   also conceals markers on inactive lines and matches Reading Mode typography.
 */
class LivePreviewVisualTransformation(
    private val selection: TextRange,
    private val textColor: Color,
    private val syntaxMutedColor: Color,
    private val accentColor: Color,
    private val codeBgColor: Color,
    private val mathColor: Color,
    private val richBlocks: List<LiveBlockSlot> = emptyList(),
) : VisualTransformation {

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val n = raw.length
        val selStart = minOf(selection.start, selection.end).coerceIn(0, n)
        val selEnd = maxOf(selection.start, selection.end).coerceIn(0, n)

        // Build map of lineIndex -> (slot, isInactive)
        val inactiveLineSlot = mutableMapOf<Int, LiveBlockSlot>()
        val activeRichLines = mutableSetOf<Int>()
        for (slot in richBlocks) {
            val isActive = selStart <= slot.endChar && selEnd >= slot.startChar
            if (isActive) {
                for (ln in slot.startLine..slot.endLine) activeRichLines.add(ln)
            } else {
                for (ln in slot.startLine..slot.endLine) inactiveLineSlot[ln] = slot
            }
        }

        val styled = buildAnnotatedString {
            append(raw)

            var lineStart = 0
            var lineIdx = 0
            while (lineStart <= n) {
                val nl = raw.indexOf('\n', lineStart)
                val lineEnd = if (nl == -1) n else nl
                val paraEnd = if (nl == -1) n else nl + 1

                val inactiveSlot = inactiveLineSlot[lineIdx]
                if (inactiveSlot != null) {
                    val count = (inactiveSlot.endLine - inactiveSlot.startLine + 1).coerceAtLeast(1)
                    val perLineSp = (inactiveSlot.reservedHeightSp / count).coerceAtLeast(14f)
                    if (lineStart < paraEnd) {
                        addStyle(ParagraphStyle(lineHeight = perLineSp.sp), lineStart, paraEnd)
                    }
                    if (lineStart < lineEnd) {
                        addStyle(SpanStyle(color = Color.Transparent, fontSize = 1.sp), lineStart, lineEnd)
                    }
                } else if (lineIdx in activeRichLines) {
                    if (lineStart < paraEnd) {
                        addStyle(ParagraphStyle(lineHeight = 23.sp), lineStart, paraEnd)
                    }
                    if (lineStart < lineEnd) {
                        addStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.5.sp,
                                color = textColor,
                                background = codeBgColor.copy(alpha = 0.55f),
                            ),
                            lineStart,
                            lineEnd,
                        )
                    }
                } else {
                    val line = raw.substring(lineStart, lineEnd)
                    val isActiveLine = selStart <= lineEnd && selEnd >= lineStart
                    val hiddenMarker = SpanStyle(color = Color.Transparent, fontSize = 0.01.sp)
                    val visibleMarker = SpanStyle(color = syntaxMutedColor, fontSize = 13.sp)
                    val markerStyle = if (isActiveLine) visibleMarker else hiddenMarker

                    // Headings (match Reading Mode sizes exactly: H1=28, H2=22, H3=18, H4+=16)
                    val headingMatch = HEADING_REGEX.matchEntire(line)
                    if (headingMatch != null) {
                        val hashesLen = headingMatch.groupValues[1].length
                        val prefixLen = hashesLen + headingMatch.groupValues[2].length
                        val fontSize = when (hashesLen) {
                            1 -> 28.sp
                            2 -> 22.sp
                            3 -> 18.sp
                            else -> 16.sp
                        }
                        if (lineStart < paraEnd) {
                            addStyle(ParagraphStyle(lineHeight = fontSize * 1.4f), lineStart, paraEnd)
                        }
                        addStyle(markerStyle, lineStart, lineStart + prefixLen)
                        addStyle(
                            SpanStyle(fontSize = fontSize, fontWeight = FontWeight.Bold, color = textColor),
                            lineStart + prefixLen,
                            lineEnd,
                        )
                    } else if (line.startsWith("> ")) {
                        addStyle(
                            SpanStyle(color = accentColor.copy(alpha = if (isActiveLine) 0.9f else 0.6f), fontWeight = FontWeight.Bold),
                            lineStart,
                            lineStart + 2,
                        )
                        addStyle(SpanStyle(fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.78f)), lineStart + 2, lineEnd)
                    } else {
                        val taskMatch = TASK_REGEX.matchEntire(line)
                        if (taskMatch != null) {
                            val checked = taskMatch.groupValues[2].equals("x", ignoreCase = true)
                            val closeBracket = line.indexOf(']')
                            val prefixEnd = (closeBracket + 2).coerceAtMost(line.length)
                            if (!isActiveLine) {
                                // Reserve ~28dp horizontal space for the overlaid MochiCheckbox
                                addStyle(SpanStyle(color = Color.Transparent, fontSize = 14.sp, fontFamily = FontFamily.Monospace), lineStart, lineStart + prefixEnd)
                            } else {
                                addStyle(SpanStyle(color = accentColor, fontFamily = FontFamily.Monospace), lineStart, lineStart + prefixEnd)
                            }
                            if (checked && lineStart + prefixEnd < lineEnd) {
                                addStyle(
                                    SpanStyle(color = syntaxMutedColor, textDecoration = TextDecoration.LineThrough),
                                    lineStart + prefixEnd,
                                    lineEnd,
                                )
                            }
                        }
                    }

                    // Inline formatting (hide syntax markers when cursor is outside token)
                    applyInlinePair(line, lineStart, selStart, selEnd, BOLD_REGEX, visibleMarker, hiddenMarker, SpanStyle(fontWeight = FontWeight.Bold))
                    applyInlinePair(line, lineStart, selStart, selEnd, ITALIC_REGEX, visibleMarker, hiddenMarker, SpanStyle(fontStyle = FontStyle.Italic))
                    applyInlinePair(line, lineStart, selStart, selEnd, STRIKE_REGEX, visibleMarker, hiddenMarker, SpanStyle(textDecoration = TextDecoration.LineThrough, color = syntaxMutedColor))
                    applyInlinePair(line, lineStart, selStart, selEnd, CODE_REGEX, visibleMarker, hiddenMarker, SpanStyle(fontFamily = FontFamily.Monospace, background = codeBgColor))
                    applyInlinePair(
                        line, lineStart, selStart, selEnd, WIKILINK_REGEX, visibleMarker, hiddenMarker,
                        SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline),
                    )
                    applyInlinePair(
                        line, lineStart, selStart, selEnd, INLINE_MATH_REGEX, visibleMarker, hiddenMarker,
                        SpanStyle(color = mathColor, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, background = mathColor.copy(alpha = 0.08f)),
                    )

                    TAG_REGEX.findAll(line).forEach { m ->
                        addStyle(
                            SpanStyle(color = accentColor, background = accentColor.copy(alpha = 0.10f)),
                            lineStart + m.range.first,
                            lineStart + m.range.last + 1,
                        )
                    }
                }

                if (nl == -1) break
                lineStart = nl + 1
                lineIdx++
            }
        }

        return TransformedText(styled, OffsetMapping.Identity)
    }

    private fun AnnotatedString.Builder.applyInlinePair(
        line: String,
        lineStart: Int,
        selStart: Int,
        selEnd: Int,
        regex: Regex,
        visibleMarker: SpanStyle,
        hiddenMarker: SpanStyle,
        bodyStyle: SpanStyle,
    ) {
        regex.findAll(line).forEach { m ->
            val tokenStart = lineStart + m.range.first
            val tokenEnd = lineStart + m.range.last + 1
            val cursorInside = selStart <= tokenEnd && selEnd >= tokenStart
            val mStyle = if (cursorInside) visibleMarker else hiddenMarker
            val open = m.groups[1]?.range ?: return@forEach
            val body = m.groups[2]?.range ?: return@forEach
            val close = m.groups[3]?.range ?: return@forEach
            addStyle(mStyle, lineStart + open.first, lineStart + open.last + 1)
            addStyle(bodyStyle, lineStart + body.first, lineStart + body.last + 1)
            addStyle(mStyle, lineStart + close.first, lineStart + close.last + 1)
        }
    }

    companion object {
        private val HEADING_REGEX = Regex("^(#{1,6})(\\s+)(.*)$")
        private val TASK_REGEX = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s+(.*)$")
        private val BOLD_REGEX = Regex("(\\*\\*)([^*\\n]+)(\\*\\*)")
        private val ITALIC_REGEX = Regex("(?<!\\*)(\\*)([^*\\n]+)(\\*)(?!\\*)")
        private val STRIKE_REGEX = Regex("(~~)([^~\\n]+)(~~)")
        private val CODE_REGEX = Regex("(`)([^`\\n]+)(`)")
        private val WIKILINK_REGEX = Regex("(\\[\\[)([^\\]\\n]+)(\\]\\])")
        private val INLINE_MATH_REGEX = Regex("(?<!\\$)(\\$)([^$\\n]+)(\\$)(?!\\$)")
        private val TAG_REGEX = Regex("(?<=^|\\s)(#[\\p{L}\\p{N}_/-]+)")
    }
}
