package renako.ui.editor.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private sealed class ParsedMermaid {
    data class Flowchart(
        val horizontal: Boolean,
        val nodes: List<FlowNode>,
        val edges: List<FlowEdge>,
    ) : ParsedMermaid()

    data class Sequence(
        val participants: List<String>,
        val messages: List<SeqMessage>,
    ) : ParsedMermaid()

    data class Pie(
        val title: String,
        val slices: List<Pair<String, Float>>,
    ) : ParsedMermaid()

    data class Fallback(val source: String) : ParsedMermaid()
}

private enum class NodeShape { RECT, ROUND, DIAMOND, CIRCLE }
private data class FlowNode(val id: String, val label: String, val shape: NodeShape)
private data class FlowEdge(val from: String, val to: String, val label: String = "", val dashed: Boolean = false)
private data class SeqMessage(val from: String, val to: String, val text: String, val dashed: Boolean)

private fun parseMermaid(source: String): ParsedMermaid {
    val lines = source.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("%%") }
    if (lines.isEmpty()) return ParsedMermaid.Fallback(source)
    val header = lines.first()

    if (header.startsWith("flowchart", true) || header.startsWith("graph", true)) {
        val horizontal = header.contains("LR", true) || header.contains("RL", true)
        val nodeMap = linkedMapOf<String, FlowNode>()
        val edges = mutableListOf<FlowEdge>()

        fun registerNode(token: String): String {
            val t = token.trim()
            val diamond = Regex("^([A-Za-z0-9_]+)\\{(.+)\\}$").matchEntire(t)
            if (diamond != null) {
                val (id, lbl) = diamond.destructured
                nodeMap[id] = FlowNode(id, lbl.trim('"'), NodeShape.DIAMOND)
                return id
            }
            val circle = Regex("^([A-Za-z0-9_]+)\\(\\((.+)\\)\\)$").matchEntire(t)
            if (circle != null) {
                val (id, lbl) = circle.destructured
                nodeMap[id] = FlowNode(id, lbl.trim('"'), NodeShape.CIRCLE)
                return id
            }
            val round = Regex("^([A-Za-z0-9_]+)\\((.+)\\)$").matchEntire(t)
            if (round != null) {
                val (id, lbl) = round.destructured
                nodeMap[id] = FlowNode(id, lbl.trim('"'), NodeShape.ROUND)
                return id
            }
            val rect = Regex("^([A-Za-z0-9_]+)\\[(.+)\\]$").matchEntire(t)
            if (rect != null) {
                val (id, lbl) = rect.destructured
                nodeMap[id] = FlowNode(id, lbl.trim('"'), NodeShape.RECT)
                return id
            }
            val id = t.takeWhile { it.isLetterOrDigit() || it == '_' }.ifEmpty { t }
            nodeMap.putIfAbsent(id, FlowNode(id, id, NodeShape.RECT))
            return id
        }

        val edgeRegex = Regex("^(.+?)\\s*(-->|-.->|==>)(?:\\|([^|]+)\\|)?\\s*(.+)$")
        for (line in lines.drop(1)) {
            val m = edgeRegex.matchEntire(line)
            if (m != null) {
                val fromId = registerNode(m.groupValues[1])
                val arrow = m.groupValues[2]
                val label = m.groupValues[3].trim()
                val toId = registerNode(m.groupValues[4])
                edges.add(FlowEdge(fromId, toId, label, dashed = arrow.contains(".")))
            } else {
                registerNode(line)
            }
        }
        if (nodeMap.isNotEmpty()) {
            return ParsedMermaid.Flowchart(horizontal, nodeMap.values.toList(), edges)
        }
    }

    if (header.startsWith("sequenceDiagram", true)) {
        val participants = linkedSetOf<String>()
        val messages = mutableListOf<SeqMessage>()
        val msgRegex = Regex("^([A-Za-z0-9_\\u4e00-\\u9fa5]+)\\s*(-->>|->>|-->|->)\\s*([A-Za-z0-9_\\u4e00-\\u9fa5]+)\\s*:\\s*(.*)$")
        for (line in lines.drop(1)) {
            if (line.startsWith("participant ", true)) {
                participants.add(line.removePrefix("participant ").trim())
                continue
            }
            msgRegex.matchEntire(line)?.let { m ->
                val from = m.groupValues[1]
                val arrow = m.groupValues[2]
                val to = m.groupValues[3]
                val text = m.groupValues[4]
                participants.add(from)
                participants.add(to)
                messages.add(SeqMessage(from, to, text, dashed = arrow.startsWith("--")))
            }
        }
        if (participants.isNotEmpty()) {
            return ParsedMermaid.Sequence(participants.toList(), messages)
        }
    }

    if (header.startsWith("pie", true)) {
        val title = header.substringAfter("title", "").trim()
        val slices = mutableListOf<Pair<String, Float>>()
        val sliceRegex = Regex("^\"([^\"]+)\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        for (line in lines.drop(1)) {
            sliceRegex.matchEntire(line)?.let { m ->
                slices.add(m.groupValues[1] to (m.groupValues[2].toFloatOrNull() ?: 0f))
            }
        }
        if (slices.isNotEmpty()) {
            return ParsedMermaid.Pie(title, slices)
        }
    }

    return ParsedMermaid.Fallback(source)
}

private fun computeFlowchartLayers(nodes: List<FlowNode>, edges: List<FlowEdge>): List<List<FlowNode>> {
    if (nodes.isEmpty()) return emptyList()
    val inDegree = nodes.associate { it.id to 0 }.toMutableMap()
    val adj = mutableMapOf<String, MutableList<String>>()
    for (e in edges) {
        adj.getOrPut(e.from) { mutableListOf() }.add(e.to)
        inDegree[e.to] = (inDegree[e.to] ?: 0) + 1
    }
    val depth = mutableMapOf<String, Int>()
    val queue = ArrayDeque<String>()
    nodes.filter { (inDegree[it.id] ?: 0) == 0 }.forEach {
        depth[it.id] = 0
        queue.add(it.id)
    }
    if (queue.isEmpty()) {
        depth[nodes.first().id] = 0
        queue.add(nodes.first().id)
    }
    while (queue.isNotEmpty()) {
        val cur = queue.removeFirst()
        val d = depth[cur] ?: 0
        for (nxt in adj[cur].orEmpty()) {
            val nd = d + 1
            if (nd > (depth[nxt] ?: -1) && nd < nodes.size) {
                depth[nxt] = nd
                queue.add(nxt)
            }
        }
    }
    val maxD = depth.values.maxOrNull() ?: 0
    nodes.forEach { if (!depth.containsKey(it.id)) depth[it.id] = maxD }
    val grouped = nodes.groupBy { depth[it.id] ?: 0 }
    return (0..(grouped.keys.maxOrNull() ?: 0)).mapNotNull { grouped[it] }
}

/**
 * Pure native Compose Canvas renderer for Mermaid diagrams (Flowchart, Sequence, Pie).
 * Dynamically measures every node's text width/height (including CJK & Diamond shapes)
 * and scrolls horizontally when needed so text NEVER clips or overflows its box.
 */
@Composable
fun MermaidDiagramView(
    source: String,
    isDark: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val parsed = remember(source) { parseMermaid(source) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val bg = if (isDark) Color(0xFF1A1C23) else Color(0xFFF8FAFC)
    val nodeBg = if (isDark) Color(0xFF262A36) else Color(0xFFFFFFFF)
    val fg = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
    val border = if (isDark) Color(0xFF3B4252) else Color(0xFFCBD5E1)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        BasicText(
            text = "Mermaid",
            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = accent),
        )
        when (parsed) {
            is ParsedMermaid.Flowchart -> {
                val layers = remember(parsed) { computeFlowchartLayers(parsed.nodes, parsed.edges) }
                val labelStyle = TextStyle(fontSize = 13.sp, color = fg, fontWeight = FontWeight.Medium)
                val edgeStyle = TextStyle(fontSize = 11.sp, color = fg)

                // Measure every node's actual text size so boxes ALWAYS fit their text comfortably
                val measuredMap = parsed.nodes.associate { node ->
                    val tm = measurer.measure(node.label, labelStyle)
                    val tw = tm.size.width.toFloat()
                    val th = tm.size.height.toFloat()
                    val boxSize = when (node.shape) {
                        NodeShape.DIAMOND -> Size(maxOf(110f, tw * 1.55f + 46f), maxOf(60f, th * 1.8f + 26f))
                        NodeShape.CIRCLE -> Size(maxOf(86f, tw + 42f), maxOf(50f, th + 28f))
                        else -> Size(maxOf(96f, tw + 36f), maxOf(44f, th + 22f))
                    }
                    node.id to (tm to boxSize)
                }

                val pad = 24f
                val gapX = 52f
                val gapY = 44f

                val (totalWidthPx, totalHeightPx, centers) = if (parsed.horizontal) {
                    val colWidths = layers.map { layer ->
                        layer.maxOfOrNull { measuredMap[it.id]?.second?.width ?: 110f } ?: 110f
                    }
                    val totalW = pad * 2f + colWidths.sum() + gapX * (layers.size - 1).coerceAtLeast(0)
                    val maxColH = layers.maxOfOrNull { layer ->
                        layer.sumOf { (measuredMap[it.id]?.second?.height ?: 44f).toDouble() }.toFloat() +
                            gapY * (layer.size - 1).coerceAtLeast(0)
                    } ?: 80f
                    val totalH = (pad * 2f + maxColH).coerceAtLeast(130f)

                    val map = mutableMapOf<String, Offset>()
                    var curX = pad
                    layers.forEachIndexed { colIdx, layer ->
                        val cw = colWidths[colIdx]
                        val cx = curX + cw / 2f
                        val colTotalH = layer.sumOf { (measuredMap[it.id]?.second?.height ?: 44f).toDouble() }.toFloat() +
                            gapY * (layer.size - 1).coerceAtLeast(0)
                        var curY = (totalH - colTotalH) / 2f
                        layer.forEach { node ->
                            val nh = measuredMap[node.id]?.second?.height ?: 44f
                            map[node.id] = Offset(cx, curY + nh / 2f)
                            curY += nh + gapY
                        }
                        curX += cw + gapX
                    }
                    Triple(totalW, totalH, map)
                } else {
                    val rowHeights = layers.map { layer ->
                        layer.maxOfOrNull { measuredMap[it.id]?.second?.height ?: 44f } ?: 44f
                    }
                    val totalH = (pad * 2f + rowHeights.sum() + gapY * (layers.size - 1).coerceAtLeast(0)).coerceAtLeast(150f)
                    val maxRowW = layers.maxOfOrNull { layer ->
                        layer.sumOf { (measuredMap[it.id]?.second?.width ?: 110f).toDouble() }.toFloat() +
                            gapX * (layer.size - 1).coerceAtLeast(0)
                    } ?: 240f
                    val totalW = (pad * 2f + maxRowW).coerceAtLeast(320f)

                    val map = mutableMapOf<String, Offset>()
                    var curY = pad
                    layers.forEachIndexed { rowIdx, layer ->
                        val rh = rowHeights[rowIdx]
                        val cy = curY + rh / 2f
                        val rowTotalW = layer.sumOf { (measuredMap[it.id]?.second?.width ?: 110f).toDouble() }.toFloat() +
                            gapX * (layer.size - 1).coerceAtLeast(0)
                        var curX = (totalW - rowTotalW) / 2f
                        layer.forEach { node ->
                            val nw = measuredMap[node.id]?.second?.width ?: 110f
                            map[node.id] = Offset(curX + nw / 2f, cy)
                            curX += nw + gapX
                        }
                        curY += rh + gapY
                    }
                    Triple(totalW, totalH, map)
                }

                val canvasW = with(density) { totalWidthPx.toDp() }
                val canvasH = with(density) { totalHeightPx.toDp() }

                Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    Canvas(modifier = Modifier.width(canvasW).height(canvasH)) {
                        // Draw edges using each node's actual width/height
                        parsed.edges.forEach { edge ->
                            val c1 = centers[edge.from] ?: return@forEach
                            val c2 = centers[edge.to] ?: return@forEach
                            val s1 = measuredMap[edge.from]?.second ?: Size(100f, 44f)
                            val s2 = measuredMap[edge.to]?.second ?: Size(100f, 44f)
                            val start = if (parsed.horizontal) Offset(c1.x + s1.width / 2f, c1.y) else Offset(c1.x, c1.y + s1.height / 2f)
                            val end = if (parsed.horizontal) Offset(c2.x - s2.width / 2f, c2.y) else Offset(c2.x, c2.y - s2.height / 2f)
                            val effect = if (edge.dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 4f)) else null
                            drawLine(accent, start, end, strokeWidth = 2f, cap = StrokeCap.Round, pathEffect = effect)
                            val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
                            val head = 9.0
                            drawLine(accent, end, Offset((end.x - head * cos(angle - PI / 6)).toFloat(), (end.y - head * sin(angle - PI / 6)).toFloat()), 2f)
                            drawLine(accent, end, Offset((end.x - head * cos(angle + PI / 6)).toFloat(), (end.y - head * sin(angle + PI / 6)).toFloat()), 2f)
                            if (edge.label.isNotEmpty()) {
                                val em = measurer.measure(edge.label, edgeStyle)
                                val mid = Offset((start.x + end.x) / 2f - em.size.width / 2f, (start.y + end.y) / 2f - em.size.height - 4f)
                                drawText(em, topLeft = mid)
                            }
                        }

                        // Draw nodes
                        parsed.nodes.forEach { node ->
                            val c = centers[node.id] ?: return@forEach
                            val (measured, box) = measuredMap[node.id] ?: return@forEach
                            val tl = Offset(c.x - box.width / 2f, c.y - box.height / 2f)
                            when (node.shape) {
                                NodeShape.RECT -> {
                                    drawRect(nodeBg, tl, box)
                                    drawRect(accent, tl, box, style = Stroke(1.8f))
                                }
                                NodeShape.ROUND -> {
                                    drawRoundRect(nodeBg, tl, box, CornerRadius(14f, 14f))
                                    drawRoundRect(accent, tl, box, CornerRadius(14f, 14f), style = Stroke(1.8f))
                                }
                                NodeShape.CIRCLE -> {
                                    drawOval(nodeBg, tl, box)
                                    drawOval(accent, tl, box, style = Stroke(1.8f))
                                }
                                NodeShape.DIAMOND -> {
                                    val path = Path().apply {
                                        moveTo(c.x, c.y - box.height / 2f)
                                        lineTo(c.x + box.width / 2f, c.y)
                                        lineTo(c.x, c.y + box.height / 2f)
                                        lineTo(c.x - box.width / 2f, c.y)
                                        close()
                                    }
                                    drawPath(path, nodeBg)
                                    drawPath(path, accent, style = Stroke(1.8f))
                                }
                            }
                            drawText(
                                measured,
                                topLeft = Offset(c.x - measured.size.width / 2f, c.y - measured.size.height / 2f),
                            )
                        }
                    }
                }
            }
            is ParsedMermaid.Sequence -> {
                val nameStyle = TextStyle(fontSize = 12.sp, color = fg, fontWeight = FontWeight.Medium)
                val boxWidths = parsed.participants.map { name ->
                    maxOf(108f, measurer.measure(name, nameStyle).size.width + 32f)
                }
                val colGap = 48f
                val totalW = 32f + boxWidths.sum() + colGap * (boxWidths.size - 1).coerceAtLeast(0)
                val h = (96 + parsed.messages.size * 46).coerceIn(150, 460).dp
                val wDp = with(density) { totalW.coerceAtLeast(360f).toDp() }
                Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    Canvas(modifier = Modifier.width(wDp).height(h)) {
                        val xs = mutableListOf<Float>()
                        var cx = 16f
                        boxWidths.forEach { bw ->
                            xs.add(cx + bw / 2f)
                            cx += bw + colGap
                        }
                        parsed.participants.forEachIndexed { i, name ->
                            val x = xs[i]
                            val bw = boxWidths[i]
                            drawRoundRect(nodeBg, Offset(x - bw / 2f, 10f), Size(bw, 32f), CornerRadius(8f, 8f))
                            drawRoundRect(accent, Offset(x - bw / 2f, 10f), Size(bw, 32f), CornerRadius(8f, 8f), style = Stroke(1.5f))
                            val m = measurer.measure(name, nameStyle)
                            drawText(m, topLeft = Offset(x - m.size.width / 2f, 26f - m.size.height / 2f))
                            drawLine(
                                border,
                                Offset(x, 42f),
                                Offset(x, size.height - 10f),
                                strokeWidth = 1.5f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                            )
                        }
                        parsed.messages.forEachIndexed { idx, msg ->
                            val y = 70f + idx * 44f
                            val x1 = xs[parsed.participants.indexOf(msg.from).coerceAtLeast(0)]
                            val x2 = xs[parsed.participants.indexOf(msg.to).coerceAtLeast(0)]
                            val effect = if (msg.dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 4f)) else null
                            drawLine(accent, Offset(x1, y), Offset(x2, y), 2f, pathEffect = effect)
                            val dir = if (x2 >= x1) 1f else -1f
                            drawLine(accent, Offset(x2, y), Offset(x2 - 8f * dir, y - 5f), 2f)
                            drawLine(accent, Offset(x2, y), Offset(x2 - 8f * dir, y + 5f), 2f)
                            val tm = measurer.measure(msg.text, TextStyle(fontSize = 11.sp, color = fg))
                            drawText(tm, topLeft = Offset((x1 + x2) / 2f - tm.size.width / 2f, y - tm.size.height - 3f))
                        }
                    }
                }
            }
            is ParsedMermaid.Pie -> {
                val pieColors = listOf(Color(0xFF4F46E5), Color(0xFF0EA5E9), Color(0xFF10B981), Color(0xFFF59E0B), Color(0xFFEF4444), Color(0xFF8B5CF6))
                Canvas(modifier = Modifier.fillMaxWidth().height(180.dp)) {
                    val total = parsed.slices.sumOf { it.second.toDouble() }.toFloat().coerceAtLeast(1f)
                    val diameter = minOf(size.height - 24f, 140f)
                    val topLeft = Offset(24f, (size.height - diameter) / 2f)
                    var startAngle = -90f
                    parsed.slices.forEachIndexed { idx, (label, value) ->
                        val sweep = value / total * 360f
                        val c = pieColors[idx % pieColors.size]
                        drawArc(c, startAngle, sweep, useCenter = true, topLeft = topLeft, size = Size(diameter, diameter))
                        startAngle += sweep
                        val ly = 24f + idx * 24f
                        drawRect(c, Offset(topLeft.x + diameter + 28f, ly), Size(12f, 12f))
                        drawText(measurer, "$label (${value.toInt()})", Offset(topLeft.x + diameter + 48f, ly - 2f), TextStyle(fontSize = 12.sp, color = fg))
                    }
                }
            }
            is ParsedMermaid.Fallback -> {
                BasicText(parsed.source, style = TextStyle(fontSize = 12.sp, color = fg))
            }
        }
    }
}
