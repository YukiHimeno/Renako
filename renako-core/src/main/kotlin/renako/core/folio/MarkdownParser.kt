package renako.core.folio

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import renako.core.model.BlobRef

/**
 * CommonMark + GFM AST block model for 笺纸 (Folio), inspired by kongweiguang/Gmark.
 */
sealed class MarkdownBlock {
    abstract val lineIndex: Int

    data class Heading(val level: Int, val text: String, override val lineIndex: Int) : MarkdownBlock()
    data class Paragraph(val text: String, override val lineIndex: Int) : MarkdownBlock()
    data class TaskItem(val checked: Boolean, val text: String, override val lineIndex: Int) : MarkdownBlock()
    data class BulletItem(val text: String, val ordinal: Int? = null, override val lineIndex: Int) : MarkdownBlock()
    data class Quote(val text: String, override val lineIndex: Int) : MarkdownBlock()
    data class Callout(val kind: String, val title: String, val body: String, override val lineIndex: Int) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String, override val lineIndex: Int) : MarkdownBlock()
    data class MermaidDiagram(val source: String, override val lineIndex: Int) : MarkdownBlock()
    data class FunctionGraph(val source: String, override val lineIndex: Int) : MarkdownBlock()
    data class LatexBlock(val expression: String, override val lineIndex: Int) : MarkdownBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>, override val lineIndex: Int) : MarkdownBlock()
    data class ImageEmbed(val alt: String, val target: String, val blobSha256: String?, override val lineIndex: Int) : MarkdownBlock()
    data class Divider(override val lineIndex: Int) : MarkdownBlock()
}

data class HeadingTocItem(
    val level: Int,
    val text: String,
    val lineIndex: Int,
)

data class FolioMetadataExtract(
    val wikilinks: List<String>,
    val tags: List<String>,
    val referencedBlobs: List<String>,
    val toc: List<HeadingTocItem>,
)

object ObsidianMarkdownParser {
    private val parser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
            )
        )
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .build()

    private val taskRegex = Regex("^\\s*[-*]\\s+\\[([ xX])\\]\\s+(.*)$")
    private val calloutHeaderRegex = Regex("^\\[!([a-zA-Z]+)\\]\\s*(.*)$")
    private val wikilinkRegex = Regex("\\[\\[([^\\]|#]+)(?:#[^\\]|]+)?(?:\\|[^\\]]+)?\\]\\]")
    private val tagRegex = Regex("(?<=^|\\s)#([\\p{L}\\p{N}_/-]+)")
    private val blobUriRegex = Regex("renako-blob://([a-fA-F0-9]{64})")

    fun parseBlocks(markdown: String): List<MarkdownBlock> {
        if (markdown.isBlank()) return emptyList()
        val rawLines = markdown.lines()
        val document = parser.parse(markdown)
        val blocks = mutableListOf<MarkdownBlock>()

        var child: Node? = document.firstChild
        while (child != null) {
            val lineIdx = child.sourceSpans.firstOrNull()?.lineIndex ?: 0
            when (child) {
                is Heading -> {
                    blocks.add(MarkdownBlock.Heading(child.level, extractRawOrText(child, rawLines), lineIdx))
                }
                is FencedCodeBlock -> {
                    val lang = child.info.orEmpty().trim()
                    val code = child.literal.trimEnd('\n')
                    if (lang.equals("mermaid", ignoreCase = true)) {
                        blocks.add(MarkdownBlock.MermaidDiagram(code, lineIdx))
                    } else if (lang.equals("graph", ignoreCase = true) || lang.equals("functionplot", ignoreCase = true) || lang.equals("plot", ignoreCase = true)) {
                        blocks.add(MarkdownBlock.FunctionGraph(code, lineIdx))
                    } else if (lang.equals("math", ignoreCase = true) || lang.equals("latex", ignoreCase = true)) {
                        blocks.add(MarkdownBlock.LatexBlock(code, lineIdx))
                    } else {
                        blocks.add(MarkdownBlock.CodeBlock(lang, code, lineIdx))
                    }
                }
                is IndentedCodeBlock -> {
                    blocks.add(MarkdownBlock.CodeBlock("", child.literal.trimEnd('\n'), lineIdx))
                }
                is ThematicBreak -> {
                    blocks.add(MarkdownBlock.Divider(lineIdx))
                }
                is TableBlock -> {
                    blocks.add(parseTable(child, lineIdx))
                }
                is BlockQuote -> {
                    val innerText = extractQuoteLines(child, rawLines)
                    val firstLine = innerText.firstOrNull().orEmpty().trim()
                    val calloutMatch = calloutHeaderRegex.matchEntire(firstLine)
                    if (calloutMatch != null) {
                        val kind = calloutMatch.groupValues[1].lowercase()
                        val title = calloutMatch.groupValues[2].ifBlank { kind.replaceFirstChar { it.uppercase() } }
                        val body = innerText.drop(1).joinToString("\n")
                        blocks.add(MarkdownBlock.Callout(kind, title, body, lineIdx))
                    } else {
                        blocks.add(MarkdownBlock.Quote(innerText.joinToString("\n"), lineIdx))
                    }
                }
                is BulletList -> {
                    var item = child.firstChild
                    while (item is ListItem) {
                        val itemLine = item.sourceSpans.firstOrNull()?.lineIndex ?: lineIdx
                        val marker = findTaskMarker(item)
                        val text = rawLines.getOrNull(itemLine)
                            ?.replaceFirst(Regex("^\\s*[-*+]\\s+(\\[[ xX]\\]\\s+)?"), "")
                            ?: collectPlainText(item)
                        if (marker != null) {
                            blocks.add(MarkdownBlock.TaskItem(marker.isChecked, text, itemLine))
                        } else {
                            blocks.add(MarkdownBlock.BulletItem(text, ordinal = null, lineIndex = itemLine))
                        }
                        item = item.next
                    }
                }
                is OrderedList -> {
                    var idx = child.markerStartNumber ?: 1
                    var item = child.firstChild
                    while (item is ListItem) {
                        val itemLine = item.sourceSpans.firstOrNull()?.lineIndex ?: lineIdx
                        val text = rawLines.getOrNull(itemLine)
                            ?.replaceFirst(Regex("^\\s*\\d+[.)]\\s+"), "")
                            ?: collectPlainText(item)
                        blocks.add(MarkdownBlock.BulletItem(text, ordinal = idx++, lineIndex = itemLine))
                        item = item.next
                    }
                }
                is Paragraph -> {
                    val singleImage = child.firstChild as? Image
                    if (singleImage != null && singleImage.next == null) {
                        val alt = collectPlainText(singleImage)
                        val dest = singleImage.destination.orEmpty().trim()
                        blocks.add(MarkdownBlock.ImageEmbed(alt, dest, BlobRef.parseSha256(dest), lineIdx))
                    } else {
                        val startLine = child.sourceSpans.firstOrNull()?.lineIndex ?: lineIdx
                        val endLine = child.sourceSpans.lastOrNull()?.lineIndex ?: startLine
                        val rawText = if (startLine in rawLines.indices && endLine in rawLines.indices) {
                            rawLines.subList(startLine, endLine + 1).joinToString("\n")
                        } else {
                            collectPlainText(child)
                        }
                        val trimmed = rawText.trim()
                        if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4) {
                            val expr = trimmed.removePrefix("$$").removeSuffix("$$").trim()
                            blocks.add(MarkdownBlock.LatexBlock(expr, startLine))
                        } else {
                            blocks.add(MarkdownBlock.Paragraph(rawText, startLine))
                        }
                    }
                }
            }
            child = child.next
        }
        return blocks
    }

    private fun parseTable(table: TableBlock, lineIdx: Int): MarkdownBlock.Table {
        val headers = mutableListOf<String>()
        val rows = mutableListOf<List<String>>()
        var section = table.firstChild
        while (section != null) {
            when (section) {
                is TableHead -> {
                    var row = section.firstChild
                    while (row is TableRow) {
                        var cell = row.firstChild
                        while (cell is TableCell) {
                            headers.add(collectPlainText(cell).trim())
                            cell = cell.next
                        }
                        row = row.next
                    }
                }
                is TableBody -> {
                    var row = section.firstChild
                    while (row is TableRow) {
                        val cells = mutableListOf<String>()
                        var cell = row.firstChild
                        while (cell is TableCell) {
                            cells.add(collectPlainText(cell).trim())
                            cell = cell.next
                        }
                        rows.add(cells)
                        row = row.next
                    }
                }
            }
            section = section.next
        }
        return MarkdownBlock.Table(headers, rows, lineIdx)
    }

    private fun findTaskMarker(item: ListItem): TaskListItemMarker? {
        var found: TaskListItemMarker? = null
        item.accept(object : AbstractVisitor() {
            override fun visit(customNode: org.commonmark.node.CustomNode) {
                if (customNode is TaskListItemMarker && found == null) {
                    found = customNode
                }
                super.visit(customNode)
            }
        })
        return found
    }

    private fun extractRawOrText(heading: Heading, rawLines: List<String>): String {
        val lineIdx = heading.sourceSpans.firstOrNull()?.lineIndex
        if (lineIdx != null && lineIdx in rawLines.indices) {
            return rawLines[lineIdx].replaceFirst(Regex("^#{1,6}\\s+"), "").trim()
        }
        return collectPlainText(heading)
    }

    private fun extractQuoteLines(quote: BlockQuote, rawLines: List<String>): List<String> {
        val spans = quote.sourceSpans
        if (spans.isNotEmpty()) {
            val start = spans.first().lineIndex
            val end = spans.last().lineIndex
            if (start in rawLines.indices && end in rawLines.indices) {
                return rawLines.subList(start, end + 1).map { it.replaceFirst(Regex("^\\s*>\\s?"), "") }
            }
        }
        return collectPlainText(quote).lines()
    }

    private fun collectPlainText(node: Node): String {
        val sb = StringBuilder()
        node.accept(object : AbstractVisitor() {
            override fun visit(text: Text) { sb.append(text.literal) }
            override fun visit(code: Code) { sb.append('`').append(code.literal).append('`') }
            override fun visit(softLineBreak: SoftLineBreak) { sb.append('\n') }
            override fun visit(hardLineBreak: HardLineBreak) { sb.append('\n') }
        })
        return sb.toString()
    }

    fun toggleTaskAtLine(markdown: String, lineIndex: Int): String {
        val lines = markdown.lines().toMutableList()
        if (lineIndex !in lines.indices) return markdown
        val line = lines[lineIndex]
        val match = taskRegex.matchEntire(line) ?: return markdown
        val isChecked = match.groupValues[1].equals("x", ignoreCase = true)
        lines[lineIndex] = if (isChecked) {
            line.replaceFirst(Regex("\\[[xX]\\]"), "[ ]")
        } else {
            line.replaceFirst("[ ]", "[x]")
        }
        return lines.joinToString("\n")
    }

    fun extractMetadata(markdown: String): FolioMetadataExtract {
        val wikilinks = wikilinkRegex.findAll(markdown).map { it.groupValues[1].trim() }.distinct().toList()
        val tags = tagRegex.findAll(markdown).map { it.groupValues[1].trim() }.distinct().toList()
        val blobs = blobUriRegex.findAll(markdown).map { it.groupValues[1].lowercase() }.distinct().toList()
        val toc = parseBlocks(markdown)
            .filterIsInstance<MarkdownBlock.Heading>()
            .map { HeadingTocItem(it.level, it.text, it.lineIndex) }
        return FolioMetadataExtract(wikilinks, tags, blobs, toc)
    }

    fun previewText(markdown: String, maxChars: Int = 120): String {
        return markdown
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") && !it.startsWith("![") }
            .joinToString(" ") {
                it.replace(Regex("^#{1,6}\\s+"), "")
                    .replace(Regex("^[-*]\\s+\\[[ xX]\\]\\s+"), "")
                    .replace(Regex("^>\\s*"), "")
            }
            .take(maxChars)
    }
}
