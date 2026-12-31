package renako.ui.editor.folio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import renako.core.cas.ContentAddressedStore
import renako.core.folio.MarkdownBlock
import renako.core.folio.ObsidianMarkdownParser
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.lightColorScheme

/**
 * Print-ready non-scrollable light-theme Compose layout of a Folio note (used by high-DPI PDF export).
 * Renders 100% of Markdown features identically to Reading Mode: CJK text, bold/italic/underline/sub/sup,
 * hyperlinks, inline & block LaTeX, GFM tables, Callouts, code blocks, Mermaid, Function Graphs, and images.
 */
@Composable
internal fun FolioPrintDocument(
    title: String,
    markdown: String,
    cas: ContentAddressedStore,
    contentFontFamily: FontFamily = FontFamily.Default,
    onMeasuredHeightPx: (Int) -> Unit = {},
) {
    val fg = Color(0xFF111827)
    val fgMuted = Color(0xFF4B5563)
    val accent = Color(0xFF4F46E5)
    val codeBg = Color(0xFFF3F4F6)
    val surface = Color(0xFFF9FAFB)
    val borderCol = Color(0xFFD1D5DB)
    val calloutBg = Color(0xFFEEF2FF)
    val blocks = remember(markdown) { ObsidianMarkdownParser.parseBlocks(markdown) }

    MochiTheme(colors = lightColorScheme(accent)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .onSizeChanged { sz -> onMeasuredHeightPx(sz.height) }
                .padding(horizontal = 36.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (title.isNotBlank()) {
                BasicText(
                    text = title,
                    style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = fg, lineHeight = 32.sp, fontFamily = contentFontFamily),
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(borderCol))
            }

            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val size = when (block.level) { 1 -> 22.sp; 2 -> 18.sp; 3 -> 15.5.sp; else -> 14.sp }
                        RichInlineText(
                            raw = block.text,
                            style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold, color = fg, lineHeight = size * 1.4f, fontFamily = contentFontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = {},
                        )
                    }
                    is MarkdownBlock.Paragraph -> {
                        RichInlineText(
                            raw = block.text,
                            style = TextStyle(fontSize = 13.5.sp, lineHeight = 23.sp, color = fg, fontFamily = contentFontFamily),
                            accentColor = accent,
                            codeBg = codeBg,
                            fg = fg,
                            onWikilinkClick = {},
                        )
                    }
                    is MarkdownBlock.TaskItem -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicText(
                                text = if (block.checked) "☑" else "☐",
                                style = TextStyle(fontSize = 14.sp, color = if (block.checked) accent else fgMuted, fontWeight = FontWeight.Bold),
                            )
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    lineHeight = 22.sp,
                                    color = if (block.checked) fgMuted else fg,
                                    textDecoration = if (block.checked) TextDecoration.LineThrough else TextDecoration.None,
                                    fontFamily = contentFontFamily,
                                ),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = if (block.checked) fgMuted else fg,
                                onWikilinkClick = {},
                            )
                        }
                    }
                    is MarkdownBlock.BulletItem -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            BasicText(block.ordinal?.let { "$it." } ?: "•", style = TextStyle(fontSize = 13.5.sp, color = accent, fontWeight = FontWeight.Bold))
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(fontSize = 13.5.sp, lineHeight = 22.sp, color = fg, fontFamily = contentFontFamily),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = fg,
                                onWikilinkClick = {},
                            )
                        }
                    }
                    is MarkdownBlock.Quote -> {
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(surface).padding(10.dp)) {
                            Box(Modifier.width(3.dp).height(18.dp).background(accent))
                            Spacer(Modifier.width(8.dp))
                            RichInlineText(
                                raw = block.text,
                                style = TextStyle(fontSize = 13.sp, lineHeight = 21.sp, color = fgMuted, fontStyle = FontStyle.Italic, fontFamily = contentFontFamily),
                                accentColor = accent,
                                codeBg = codeBg,
                                fg = fgMuted,
                                onWikilinkClick = {},
                            )
                        }
                    }
                    is MarkdownBlock.Callout -> FolioCalloutCard(block.kind, block.title, block.body, fg, accent, codeBg, calloutBg, contentFontFamily, {})
                    is MarkdownBlock.CodeBlock -> FolioCodeCard(block.language, block.code, fg, fgMuted, codeBg)
                    is MarkdownBlock.LatexBlock -> LatexBlockView(block.expression, fg, false, surface, borderCol)
                    is MarkdownBlock.MermaidDiagram -> MermaidDiagramView(block.source, false, accent)
                    is MarkdownBlock.FunctionGraph -> FunctionGraphView(block.source, false, accent)
                    is MarkdownBlock.Table -> FolioTableCard(block.headers, block.rows, fg, accent, codeBg, borderCol, contentFontFamily, {})
                    is MarkdownBlock.ImageEmbed -> FolioImageEmbedView(block.alt, block.target, block.blobSha256, cas, fgMuted, surface, borderCol)
                    is MarkdownBlock.Divider -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(borderCol))
                }
            }
        }
    }
}
