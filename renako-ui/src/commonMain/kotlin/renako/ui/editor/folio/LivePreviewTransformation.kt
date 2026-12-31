package renako.ui.editor.folio

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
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
 * Cursor-stable Live Preview VisualTransformation using `OffsetMapping.Identity`.
 *
 * Because string length never mutates when the caret moves between lines, cursor positioning
 * and Chinese IME stay 100% rock-solid (zero cursor jumping!), while Markdown syntax markers
 * gently fade on inactive lines and reveal on the active line.
 */
class LivePreviewVisualTransformation(
    private val selection: TextRange,
    private val textColor: Color,
    private val syntaxMutedColor: Color,
    private val accentColor: Color,
    private val codeBgColor: Color,
    private val mathColor: Color,
) : VisualTransformation {

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val n = raw.length
        val selStart = minOf(selection.start, selection.end).coerceIn(0, n)
        val selEnd = maxOf(selection.start, selection.end).coerceIn(0, n)

        val styled = buildAnnotatedString {
            append(raw)

            var lineStart = 0
            while (lineStart <= n) {
                val nl = raw.indexOf('\n', lineStart)
                val lineEnd = if (nl == -1) n else nl
                val line = raw.substring(lineStart, lineEnd)
                val isActiveLine = selStart <= lineEnd && selEnd >= lineStart
                val markerColor = if (isActiveLine) syntaxMutedColor else syntaxMutedColor.copy(alpha = 0.25f)
                val markerStyle = SpanStyle(color = markerColor, fontSize = if (isActiveLine) 13.sp else 10.sp)

                // Headings
                val headingMatch = HEADING_REGEX.matchEntire(line)
                if (headingMatch != null) {
                    val hashesLen = headingMatch.groupValues[1].length
                    val prefixLen = hashesLen + headingMatch.groupValues[2].length
                    val fontSize = when (hashesLen) {
                        1 -> 26.sp
                        2 -> 21.sp
                        3 -> 18.sp
                        else -> 16.sp
                    }
                    addStyle(markerStyle, lineStart, lineStart + prefixLen)
                    addStyle(SpanStyle(fontSize = fontSize, fontWeight = FontWeight.Bold, color = textColor), lineStart + prefixLen, lineEnd)
                } else if (line.startsWith("> ")) {
                    addStyle(SpanStyle(color = accentColor.copy(alpha = if (isActiveLine) 0.9f else 0.45f), fontWeight = FontWeight.Bold), lineStart, lineStart + 2)
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.78f)), lineStart + 2, lineEnd)
                } else {
                    val taskMatch = TASK_REGEX.matchEntire(line)
                    if (taskMatch != null && taskMatch.groupValues[1].equals("x", ignoreCase = true)) {
                        val contentStart = lineStart + line.indexOf(']') + 1
                        if (contentStart < lineEnd) {
                            addStyle(SpanStyle(color = syntaxMutedColor, textDecoration = TextDecoration.LineThrough), contentStart, lineEnd)
                        }
                    }
                }

                // Inline styles
                applyPair(line, lineStart, BOLD_REGEX, markerStyle, SpanStyle(fontWeight = FontWeight.Bold))
                applyPair(line, lineStart, ITALIC_REGEX, markerStyle, SpanStyle(fontStyle = FontStyle.Italic))
                applyPair(line, lineStart, STRIKE_REGEX, markerStyle, SpanStyle(textDecoration = TextDecoration.LineThrough, color = syntaxMutedColor))
                applyPair(line, lineStart, CODE_REGEX, markerStyle, SpanStyle(fontFamily = FontFamily.Monospace, background = codeBgColor))
                applyPair(
                    line,
                    lineStart,
                    WIKILINK_REGEX,
                    markerStyle,
                    SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline),
                )
                applyPair(
                    line,
                    lineStart,
                    INLINE_MATH_REGEX,
                    markerStyle,
                    SpanStyle(color = mathColor, fontFamily = FontFamily.Monospace, background = mathColor.copy(alpha = 0.10f)),
                )

                TAG_REGEX.findAll(line).forEach { m ->
                    addStyle(
                        SpanStyle(color = accentColor, background = accentColor.copy(alpha = 0.10f)),
                        lineStart + m.range.first,
                        lineStart + m.range.last + 1,
                    )
                }

                if (nl == -1) break
                lineStart = nl + 1
            }
        }

        return TransformedText(styled, OffsetMapping.Identity)
    }

    private fun AnnotatedString.Builder.applyPair(
        line: String,
        lineStart: Int,
        regex: Regex,
        markerStyle: SpanStyle,
        bodyStyle: SpanStyle,
    ) {
        regex.findAll(line).forEach { m ->
            val open = m.groups[1]?.range ?: return@forEach
            val body = m.groups[2]?.range ?: return@forEach
            val close = m.groups[3]?.range ?: return@forEach
            addStyle(markerStyle, lineStart + open.first, lineStart + open.last + 1)
            addStyle(bodyStyle, lineStart + body.first, lineStart + body.last + 1)
            addStyle(markerStyle, lineStart + close.first, lineStart + close.last + 1)
        }
    }

    companion object {
        private val HEADING_REGEX = Regex("^(#{1,6})(\\s+)(.*)$")
        private val TASK_REGEX = Regex("^\\s*[-*]\\s+\\[([ xX])\\]\\s+(.*)$")
        private val BOLD_REGEX = Regex("(\\*\\*)([^*\\n]+)(\\*\\*)")
        private val ITALIC_REGEX = Regex("(?<!\\*)(\\*)([^*\\n]+)(\\*)(?!\\*)")
        private val STRIKE_REGEX = Regex("(~~)([^~\\n]+)(~~)")
        private val CODE_REGEX = Regex("(`)([^`\\n]+)(`)")
        private val WIKILINK_REGEX = Regex("(\\[\\[)([^\\]\\n]+)(\\]\\])")
        private val INLINE_MATH_REGEX = Regex("(?<!\\$)(\\$)([^$\\n]+)(\\$)(?!\\$)")
        private val TAG_REGEX = Regex("(?<=^|\\s)(#[\\p{L}\\p{N}_/-]+)")
    }
}
