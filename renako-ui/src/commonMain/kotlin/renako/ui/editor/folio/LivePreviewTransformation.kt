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
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp

/**
 * Obsidian / CodeMirror-6-style single-document Live Preview [VisualTransformation]
 * backed by an exact character-level [OffsetMapping].
 *
 * - Runs on ONE single continuous `BasicTextField` across the entire Markdown document:
 *   NEVER splits focus, NEVER breaks arrow keys, Backspace, Enter, Select All, or IME!
 * - On the active cursor line: reveals raw Markdown syntax softly muted for effortless editing.
 * - On inactive lines: genuinely conceals syntax markers (`# `, `**`, `*`, `~~`, `==`, `` ` ``,
 *   `[label](url)`, `![alt](url)`, `[[wikilink]]`, `- [ ]`, `- [x]`, `- `, `> `, `---`, `$math$`).
 */
class LivePreviewVisualTransformation(
    private val selection: TextRange?,
    private val textColor: Color,
    private val syntaxMutedColor: Color,
    private val accentColor: Color,
    private val codeBgColor: Color,
    private val mathColor: Color,
    private val zoomScale: Float = 1f,
) : VisualTransformation {

    @Volatile
    var lastOffsetMapping: OffsetMapping = OffsetMapping.Identity
        private set

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) {
            lastOffsetMapping = OffsetMapping.Identity
            return TransformedText(text, OffsetMapping.Identity)
        }

        val n = raw.length
        val selStart = selection?.let { minOf(it.start, it.end).coerceIn(0, n) } ?: -1
        val selEnd = selection?.let { maxOf(it.start, it.end).coerceIn(0, n) } ?: -1

        val origToTrans = IntArray(n + 1)
        val transToOrigList = ArrayList<Int>(n + 1)
        val out = StringBuilder(n)
        val spans = mutableListOf<Triple<SpanStyle, Int, Int>>()

        fun emitRange(startOrig: Int, endOrig: Int, style: SpanStyle? = null) {
            val tStart = out.length
            for (i in startOrig until endOrig) {
                origToTrans[i] = out.length
                out.append(raw[i])
                transToOrigList.add(i)
            }
            val tEnd = out.length
            if (style != null && tStart < tEnd) spans.add(Triple(style, tStart, tEnd))
        }

        fun skipRange(startOrig: Int, endOrig: Int) {
            val tPos = out.length
            for (i in startOrig until endOrig) {
                origToTrans[i] = tPos
            }
        }

        fun emitReplacement(startOrig: Int, endOrig: Int, replacement: String, style: SpanStyle) {
            val tStart = out.length
            val origLen = (endOrig - startOrig).coerceAtLeast(1)
            val repLen = replacement.length.coerceAtLeast(1)
            for (i in startOrig until endOrig) {
                val frac = ((i - startOrig).toFloat() / origLen * repLen).toInt().coerceIn(0, repLen)
                origToTrans[i] = tStart + frac
            }
            for (j in replacement.indices) {
                val mappedOrig = startOrig + ((j.toFloat() / repLen) * origLen).toInt().coerceIn(0, origLen - 1)
                out.append(replacement[j])
                transToOrigList.add(mappedOrig)
            }
            val tEnd = out.length
            if (tStart < tEnd) spans.add(Triple(style, tStart, tEnd))
        }

        fun emitInlineTokens(from: Int, to: Int, isActiveLine: Boolean, baseStyle: SpanStyle? = null) {
            val sub = raw.substring(from, to)
            var cursor = 0
            val activeMarker = SpanStyle(color = syntaxMutedColor)

            for (m in INLINE_TOKEN_REGEX.findAll(sub)) {
                if (m.range.first > cursor) {
                    emitRange(from + cursor, from + m.range.first, baseStyle)
                }
                val tokStart = from + m.range.first
                val tokEnd = from + m.range.last + 1
                val token = m.value

                when {
                    // Autolink <https://...>
                    token.startsWith("<http", true) && token.endsWith(">") -> {
                        val linkStyle = SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, linkStyle)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokEnd - 1, linkStyle)
                            skipRange(tokEnd - 1, tokEnd)
                        }
                    }
                    // Image ![alt](url)
                    token.startsWith("![") && token.contains("](") && token.endsWith(")") -> {
                        val closeBracket = token.indexOf("](")
                        val alt = token.substring(2, closeBracket).ifBlank { "图片" }
                        if (isActiveLine) {
                            emitRange(tokStart, tokEnd, SpanStyle(color = accentColor, fontFamily = FontFamily.Monospace))
                        } else {
                            emitReplacement(
                                tokStart,
                                tokEnd,
                                "[图片: $alt]",
                                SpanStyle(color = accentColor, background = accentColor.copy(alpha = 0.12f), fontWeight = FontWeight.Medium),
                            )
                        }
                    }
                    // Hyperlink [label](url)
                    token.startsWith("[") && !token.startsWith("[[") && token.contains("](") && token.endsWith(")") -> {
                        val closeBracket = token.indexOf("](")
                        val linkStyle = SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokStart + closeBracket, linkStyle)
                            emitRange(tokStart + closeBracket, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokStart + closeBracket, linkStyle)
                            skipRange(tokStart + closeBracket, tokEnd)
                        }
                    }
                    // Bold + Italic ***...***
                    token.startsWith("***") && token.endsWith("***") && token.length > 6 -> {
                        val bi = SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 3, activeMarker)
                            emitRange(tokStart + 3, tokEnd - 3, bi)
                            emitRange(tokEnd - 3, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 3)
                            emitRange(tokStart + 3, tokEnd - 3, bi)
                            skipRange(tokEnd - 3, tokEnd)
                        }
                    }
                    // Bold **...**
                    token.startsWith("**") && token.endsWith("**") && token.length > 4 -> {
                        val bold = SpanStyle(fontWeight = FontWeight.Bold)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 2, activeMarker)
                            emitRange(tokStart + 2, tokEnd - 2, bold)
                            emitRange(tokEnd - 2, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 2)
                            emitRange(tokStart + 2, tokEnd - 2, bold)
                            skipRange(tokEnd - 2, tokEnd)
                        }
                    }
                    // Highlight ==...==
                    token.startsWith("==") && token.endsWith("==") && token.length > 4 -> {
                        val hl = SpanStyle(background = Color(0x55FACC15))
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 2, activeMarker)
                            emitRange(tokStart + 2, tokEnd - 2, hl)
                            emitRange(tokEnd - 2, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 2)
                            emitRange(tokStart + 2, tokEnd - 2, hl)
                            skipRange(tokEnd - 2, tokEnd)
                        }
                    }
                    // Strikethrough ~~...~~
                    token.startsWith("~~") && token.endsWith("~~") && token.length > 4 -> {
                        val strike = SpanStyle(textDecoration = TextDecoration.LineThrough, color = syntaxMutedColor)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 2, activeMarker)
                            emitRange(tokStart + 2, tokEnd - 2, strike)
                            emitRange(tokEnd - 2, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 2)
                            emitRange(tokStart + 2, tokEnd - 2, strike)
                            skipRange(tokEnd - 2, tokEnd)
                        }
                    }
                    // Inline Code `...`
                    token.startsWith("`") && token.endsWith("`") && token.length > 2 -> {
                        val code = SpanStyle(fontFamily = FontFamily.Monospace, background = codeBgColor)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, code)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokEnd - 1, code)
                            skipRange(tokEnd - 1, tokEnd)
                        }
                    }
                    // Wikilink [[...]]
                    token.startsWith("[[") && token.endsWith("]]") && token.length > 4 -> {
                        val link = SpanStyle(color = accentColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 2, activeMarker)
                            emitRange(tokStart + 2, tokEnd - 2, link)
                            emitRange(tokEnd - 2, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 2)
                            emitRange(tokStart + 2, tokEnd - 2, link)
                            skipRange(tokEnd - 2, tokEnd)
                        }
                    }
                    // Inline LaTeX $...$
                    token.startsWith("$") && token.endsWith("$") && token.length > 2 -> {
                        val mathStyle = SpanStyle(
                            color = mathColor,
                            fontFamily = FontFamily.Serif,
                            fontStyle = FontStyle.Italic,
                            background = mathColor.copy(alpha = 0.08f),
                        )
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, mathStyle)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            val pretty = prettifyInlineLatex(token.removeSurrounding("$").trim())
                            emitReplacement(tokStart, tokEnd, " $pretty ", mathStyle)
                        }
                    }
                    // Underline <u>...</u>
                    token.startsWith("<u>", true) && token.endsWith("</u>", true) && token.length > 7 -> {
                        val ul = SpanStyle(textDecoration = TextDecoration.Underline)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 3, activeMarker)
                            emitRange(tokStart + 3, tokEnd - 4, ul)
                            emitRange(tokEnd - 4, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 3)
                            emitRange(tokStart + 3, tokEnd - 4, ul)
                            skipRange(tokEnd - 4, tokEnd)
                        }
                    }
                    // Subscript ~...~ (single tilde)
                    token.startsWith("~") && !token.startsWith("~~") && token.endsWith("~") && token.length > 2 -> {
                        val subStyle = SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Subscript)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, subStyle)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokEnd - 1, subStyle)
                            skipRange(tokEnd - 1, tokEnd)
                        }
                    }
                    // Superscript ^...^
                    token.startsWith("^") && token.endsWith("^") && token.length > 2 -> {
                        val supStyle = SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Superscript)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, supStyle)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokEnd - 1, supStyle)
                            skipRange(tokEnd - 1, tokEnd)
                        }
                    }
                    // Italic *...*
                    token.startsWith("*") && token.endsWith("*") && token.length > 2 -> {
                        val italic = SpanStyle(fontStyle = FontStyle.Italic)
                        if (isActiveLine) {
                            emitRange(tokStart, tokStart + 1, activeMarker)
                            emitRange(tokStart + 1, tokEnd - 1, italic)
                            emitRange(tokEnd - 1, tokEnd, activeMarker)
                        } else {
                            skipRange(tokStart, tokStart + 1)
                            emitRange(tokStart + 1, tokEnd - 1, italic)
                            skipRange(tokEnd - 1, tokEnd)
                        }
                    }
                    // Tag #tag
                    token.startsWith("#") -> {
                        emitRange(tokStart, tokEnd, SpanStyle(color = accentColor, background = accentColor.copy(alpha = 0.10f)))
                    }
                    else -> emitRange(tokStart, tokEnd, baseStyle)
                }
                cursor = m.range.last + 1
            }
            if (cursor < sub.length) {
                emitRange(from + cursor, to, baseStyle)
            }
        }

        var inFence = false
        var lineStart = 0
        while (lineStart <= n) {
            val nl = raw.indexOf('\n', lineStart)
            val lineEnd = if (nl == -1) n else nl
            val line = raw.substring(lineStart, lineEnd)
            val trimmed = line.trim()
            val isActiveLine = selStart >= 0 && selStart <= lineEnd && selEnd >= lineStart

            if (trimmed.startsWith("```")) {
                inFence = !inFence
                emitRange(lineStart, lineEnd, SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = accentColor.copy(alpha = 0.8f), background = codeBgColor.copy(alpha = 0.5f)))
            } else if (inFence) {
                emitRange(lineStart, lineEnd, SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, color = textColor, background = codeBgColor.copy(alpha = 0.5f)))
            } else {
                val headingMatch = HEADING_REGEX.matchEntire(line)
                val taskMatch = TASK_REGEX.matchEntire(line)
                val bulletMatch = BULLET_REGEX.matchEntire(line)
                val hrMatch = HR_REGEX.matches(trimmed)

                when {
                    headingMatch != null -> {
                        val hashesLen = headingMatch.groupValues[1].length
                        val prefixLen = hashesLen + headingMatch.groupValues[2].length
                        val baseSize = when (hashesLen) { 1 -> 26f; 2 -> 21f; 3 -> 18f; else -> 16f }
                        val fontSize = (baseSize * zoomScale).sp
                        val hStyle = SpanStyle(fontSize = fontSize, fontWeight = FontWeight.Bold, color = textColor)
                        if (isActiveLine) {
                            emitRange(lineStart, lineStart + prefixLen, SpanStyle(color = syntaxMutedColor, fontSize = fontSize, fontWeight = FontWeight.Normal))
                        } else {
                            skipRange(lineStart, lineStart + prefixLen)
                        }
                        emitInlineTokens(lineStart + prefixLen, lineEnd, isActiveLine, hStyle)
                    }
                    hrMatch -> {
                        if (isActiveLine) {
                            emitRange(lineStart, lineEnd, SpanStyle(color = syntaxMutedColor, fontFamily = FontFamily.Monospace))
                        } else {
                            emitReplacement(lineStart, lineEnd, "────────────────────────────", SpanStyle(color = syntaxMutedColor.copy(alpha = 0.45f)))
                        }
                    }
                    taskMatch != null -> {
                        val indent = taskMatch.groupValues[1]
                        val checked = taskMatch.groupValues[2].equals("x", ignoreCase = true)
                        val closeBracket = line.indexOf(']')
                        val prefixEnd = (closeBracket + 2).coerceAtMost(line.length)
                        if (isActiveLine) {
                            emitRange(lineStart, lineStart + prefixEnd, SpanStyle(color = accentColor, fontFamily = FontFamily.Monospace))
                        } else {
                            val glyph = if (checked) "${indent}☑ " else "${indent}☐ "
                            emitReplacement(lineStart, lineStart + prefixEnd, glyph, SpanStyle(color = if (checked) accentColor else syntaxMutedColor, fontWeight = FontWeight.Bold))
                        }
                        val bodyStyle = if (checked) SpanStyle(color = syntaxMutedColor, textDecoration = TextDecoration.LineThrough) else null
                        emitInlineTokens(lineStart + prefixEnd, lineEnd, isActiveLine, bodyStyle)
                    }
                    bulletMatch != null -> {
                        val indent = bulletMatch.groupValues[1]
                        val prefixLen = indent.length + 2
                        if (isActiveLine) {
                            emitRange(lineStart, lineStart + prefixLen, SpanStyle(color = accentColor, fontWeight = FontWeight.Bold))
                        } else {
                            emitReplacement(lineStart, lineStart + prefixLen, "$indent• ", SpanStyle(color = accentColor, fontWeight = FontWeight.Bold))
                        }
                        emitInlineTokens(lineStart + prefixLen, lineEnd, isActiveLine, null)
                    }
                    line.trimStart().startsWith(">") -> {
                        val trimmedLead = line.indexOfFirst { it != ' ' && it != '>' }
                        val prefixLen = if (trimmedLead == -1) line.length else trimmedLead
                        if (isActiveLine) {
                            emitRange(lineStart, lineStart + prefixLen, SpanStyle(color = accentColor, fontWeight = FontWeight.Bold))
                        } else {
                            val depth = line.substring(0, prefixLen).count { it == '>' }.coerceIn(1, 4)
                            emitReplacement(lineStart, lineStart + prefixLen, "│ ".repeat(depth), SpanStyle(color = accentColor, fontWeight = FontWeight.Bold))
                        }
                        if (lineStart + prefixLen < lineEnd) {
                            emitInlineTokens(lineStart + prefixLen, lineEnd, isActiveLine, SpanStyle(fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.84f)))
                        }
                    }
                    trimmed.startsWith("|") && trimmed.endsWith("|") -> {
                        emitRange(lineStart, lineEnd, SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, color = textColor, background = codeBgColor.copy(alpha = 0.35f)))
                    }
                    trimmed.startsWith("$$") -> {
                        emitRange(lineStart, lineEnd, SpanStyle(fontFamily = FontFamily.Monospace, color = mathColor, background = mathColor.copy(alpha = 0.08f)))
                    }
                    else -> {
                        emitInlineTokens(lineStart, lineEnd, isActiveLine, null)
                    }
                }
            }

            if (nl == -1) break
            emitRange(nl, nl + 1, null)
            lineStart = nl + 1
        }

        origToTrans[n] = out.length
        transToOrigList.add(n)
        val transToOrig = transToOrigList.toIntArray()
        val transformedLen = out.length

        val annotated = buildAnnotatedString {
            append(out.toString())
            for ((style, s, e) in spans) {
                if (s < e && e <= transformedLen) addStyle(style, s, e)
            }
        }

        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                origToTrans[offset.coerceIn(0, n)].coerceIn(0, transformedLen)

            override fun transformedToOriginal(offset: Int): Int =
                transToOrig[offset.coerceIn(0, transformedLen)].coerceIn(0, n)
        }
        lastOffsetMapping = mapping

        return TransformedText(annotated, mapping)
    }

    companion object {
        private val HEADING_REGEX = Regex("^(#{1,6})(\\s+)(.*)$")
        private val TASK_REGEX = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s+(.*)$")
        private val BULLET_REGEX = Regex("^(\\s*)[-*+]\\s+(?!\\[[ xX]\\])(.*)$")
        private val HR_REGEX = Regex("^(?:-{3,}|\\*{3,}|_{3,})$")
        private val INLINE_TOKEN_REGEX = Regex(
            "(<https?://[^>\\s\\n]+>|!\\[[^\\]\\n]*\\]\\([^)\\n]+\\)|\\[[^\\]\\n]+\\]\\([^)\\n]+\\)|<u>[^<\\n]+</u>|\\*\\*\\*[^*\\n]+\\*\\*\\*|\\*\\*[^*\\n]+\\*\\*|==[^=\\n]+==|~~[^~\\n]+~~|(?<!~)~[^~\\s\\n]+~(?!~)|\\^[^^\\s\\n]+\\^|`[^`\\n]+`|\\[\\[[^\\]\\n]+\\]\\]|(?<!\\$)\\$[^$\\n]+\\$(?!\\$)|(?<!\\*)\\*[^*\\n]+\\*(?!\\*)|(?<=^|\\s)#[\\p{L}\\p{N}_/-]+)",
            RegexOption.IGNORE_CASE,
        )
    }
}
