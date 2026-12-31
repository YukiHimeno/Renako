package renako.ui.editor.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import renako.core.folio.FunctionGraphParser
import renako.core.folio.GraphBounds
import renako.core.folio.GraphElement
import renako.core.folio.MathExpressionEvaluator
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiSlider
import ui.feice.mochi.basic.MochiTooltip
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private val GraphPalette = listOf(
    Color(0xFF4F46E5),
    Color(0xFF0EA5E9),
    Color(0xFF10B981),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF8B5CF6),
)

private fun parseHexColorOrNull(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    val argb = when (clean.length) {
        6 -> clean.toLongOrNull(16)?.let { 0xFF000000L or it }
        8 -> clean.toLongOrNull(16)
        else -> null
    } ?: return null
    return Color(argb)
}

private fun niceTickStep(span: Double, targetTicks: Int = 8): Double {
    val raw = (span / targetTicks.coerceAtLeast(2)).coerceAtLeast(1e-6)
    val mag = 10.0.pow(floor(log10(raw)))
    val norm = raw / mag
    val nice = when {
        norm < 1.5 -> 1.0
        norm < 3.5 -> 2.0
        norm < 7.5 -> 5.0
        else -> 10.0
    }
    return nice * mag
}

private fun formatTick(value: Double): String {
    if (abs(value) < 1e-9) return "0"
    val rounded = kotlin.math.round(value * 100.0) / 100.0
    return if (abs(rounded - rounded.toLong()) < 1e-6) {
        rounded.toLong().toString()
    } else {
        rounded.toString()
    }
}

/**
 * Interactive mathematical function plotter inspired by `DylanHojnoski/obsidian-graphs`.
 * Supports `graph` / `functionplot` fenced blocks, pan/zoom, live MochiSlider parameters,
 * points, lines, segments, circles, and multi-function curves.
 */
@Composable
fun FunctionGraphView(
    source: String,
    isDark: Boolean,
    accent: Color,
    onEditClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val parsed = remember(source) { FunctionGraphParser.parse(source) }
    val measurer = rememberTextMeasurer()
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles

    var bounds by remember(source) { mutableStateOf(parsed.bounds) }
    val sliderDefs = remember(parsed) { parsed.elements.filterIsInstance<GraphElement.SliderDef>() }
    val sliderValues = remember(source) {
        mutableStateMapOf<String, Double>().apply {
            sliderDefs.forEach { s ->
                put(s.id, s.initial)
                put(s.name, s.initial)
            }
        }
    }

    val canvasBg = if (isDark) Color(0xFF14171F) else Color(0xFFFFFFFF)
    val gridColor = if (isDark) Color(0xFF282E3D) else Color(0xFFE2E8F0)
    val axisColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)
    val labelColor = if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
    val borderCol = colors.outlineVariant.copy(alpha = 0.6f)

    fun zoom(factor: Double) {
        val cx = (bounds.xMin + bounds.xMax) / 2.0
        val cy = (bounds.yMin + bounds.yMax) / 2.0
        val halfW = (bounds.width / 2.0) * factor
        val halfH = (bounds.height / 2.0) * factor
        bounds = GraphBounds(cx - halfW, cy + halfH, cx + halfW, cy - halfH)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, borderCol, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header + Mochi controls (supports LaTeX in graph title!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MochiLucideIcon(name = "trending-up", size = 14.dp, tint = accent)
            Box(modifier = Modifier.weight(1f)) {
                GraphLatexOrText(
                    raw = parsed.title.ifBlank { "函数图像" },
                    color = colors.onSurface,
                    style = textStyles.labelMedium.copy(color = colors.onSurface, fontWeight = FontWeight.SemiBold),
                    fontSizePx = 19f,
                )
            }
            MochiTooltip("放大") { GraphMiniBtn("zoom-in", colors.onSurfaceVariant, borderCol) { zoom(0.75) } }
            MochiTooltip("缩小") { GraphMiniBtn("zoom-out", colors.onSurfaceVariant, borderCol) { zoom(1.33) } }
            MochiTooltip("重置视野") { GraphMiniBtn("rotate-ccw", colors.onSurfaceVariant, borderCol) { bounds = parsed.bounds } }
            if (onEditClick != null) {
                MochiTooltip("编辑源码") { GraphMiniBtn("code", colors.onSurfaceVariant, borderCol, onEditClick) }
            }
        }

        // Interactive Graph Viewport
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(canvasBg)
                .border(1.dp, borderCol, RoundedCornerShape(8.dp))
                .pointerInput(source) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        val dxWorld = -pan.x.toDouble() / size.width.coerceAtLeast(1) * bounds.width
                        val dyWorld = pan.y.toDouble() / size.height.coerceAtLeast(1) * bounds.height
                        val z = if (zoomChange != 1f && zoomChange > 0.01f) 1.0 / zoomChange else 1.0
                        val cx = (bounds.xMin + bounds.xMax) / 2.0 + dxWorld
                        val cy = (bounds.yMin + bounds.yMax) / 2.0 + dyWorld
                        val halfW = (bounds.width / 2.0) * z
                        val halfH = (bounds.height / 2.0) * z
                        bounds = GraphBounds(cx - halfW, cy + halfH, cx + halfW, cy - halfH)
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            fun toScreenX(wx: Double): Float = ((wx - bounds.xMin) / bounds.width * w).toFloat()
            fun toScreenY(wy: Double): Float = ((bounds.yMax - wy) / bounds.height * h).toFloat()

            clipRect {
                // 1. Grid lines & tick labels
                val xStep = niceTickStep(bounds.width, 8)
                val yStep = niceTickStep(bounds.height, 6)
                val tickStyle = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = labelColor)

                val axisY = toScreenY(0.0).coerceIn(14f, h - 18f)
                val axisX = toScreenX(0.0).coerceIn(24f, w - 18f)

                if (parsed.showGrid) {
                    var gx = ceil(bounds.xMin / xStep) * xStep
                    while (gx <= bounds.xMax) {
                        val sx = toScreenX(gx)
                        drawLine(gridColor, Offset(sx, 0f), Offset(sx, h), strokeWidth = 1f)
                        if (abs(gx) > xStep * 0.25) {
                            val lbl = measurer.measure(formatTick(gx), tickStyle)
                            drawText(lbl, topLeft = Offset((sx - lbl.size.width / 2f).coerceIn(2f, w - lbl.size.width - 2f), (axisY + 4f).coerceAtMost(h - lbl.size.height - 2f)))
                        }
                        gx += xStep
                    }
                    var gy = ceil(bounds.yMin / yStep) * yStep
                    while (gy <= bounds.yMax) {
                        val sy = toScreenY(gy)
                        drawLine(gridColor, Offset(0f, sy), Offset(w, sy), strokeWidth = 1f)
                        if (abs(gy) > yStep * 0.25) {
                            val lbl = measurer.measure(formatTick(gy), tickStyle)
                            drawText(lbl, topLeft = Offset((axisX + 4f).coerceAtMost(w - lbl.size.width - 2f), (sy - lbl.size.height / 2f).coerceIn(2f, h - lbl.size.height - 2f)))
                        }
                        gy += yStep
                    }
                }

                // 2. X and Y Axes
                val zeroY = toScreenY(0.0)
                if (zeroY in 0f..h) {
                    drawLine(axisColor, Offset(0f, zeroY), Offset(w, zeroY), strokeWidth = 1.6f)
                }
                val zeroX = toScreenX(0.0)
                if (zeroX in 0f..w) {
                    drawLine(axisColor, Offset(zeroX, 0f), Offset(zeroX, h), strokeWidth = 1.6f)
                }

                // Axis labels
                val xLbl = measurer.measure(parsed.xLabel, tickStyle.copy(fontWeight = FontWeight.SemiBold))
                drawText(xLbl, topLeft = Offset(w - xLbl.size.width - 8f, (axisY - xLbl.size.height - 4f).coerceIn(4f, h - xLbl.size.height - 4f)))
                val yLbl = measurer.measure(parsed.yLabel, tickStyle.copy(fontWeight = FontWeight.SemiBold))
                drawText(yLbl, topLeft = Offset((axisX + 6f).coerceIn(4f, w - yLbl.size.width - 4f), 6f))

                // 3. Elements
                val vars = sliderValues.toMap()
                var colorIdx = 0
                for (el in parsed.elements) {
                    when (el) {
                        is GraphElement.FunctionCurve -> {
                            val curveColor = parseHexColorOrNull(el.colorHex)
                                ?: if (colorIdx == 0) accent else GraphPalette[colorIdx % GraphPalette.size]
                            colorIdx++

                            val samples = (w / 1.5f).toInt().coerceIn(240, 900)
                            val path = Path()
                            var drawing = false
                            var prevSy = 0f

                            val dMin = el.domainMin
                            val dMax = el.domainMax
                            for (i in 0..samples) {
                                val wx = bounds.xMin + bounds.width * i / samples
                                if (dMin != null && wx < dMin) { drawing = false; continue }
                                if (dMax != null && wx > dMax) { drawing = false; continue }
                                val wy = MathExpressionEvaluator.evaluate(el.expression, wx, vars)
                                if (!wy.isFinite()) {
                                    drawing = false
                                    continue
                                }
                                val sx = toScreenX(wx)
                                val sy = toScreenY(wy)
                                // Detect vertical asymptotes (like tan(x) or 1/x)
                                val hugeJump = drawing && abs(sy - prevSy) > h * 0.9f
                                if (!drawing || hugeJump) {
                                    if (sy in -h * 2f..h * 3f) {
                                        path.moveTo(sx, sy)
                                        drawing = true
                                    } else {
                                        drawing = false
                                    }
                                } else {
                                    path.lineTo(sx, sy)
                                }
                                prevSy = sy
                            }
                            drawPath(
                                path = path,
                                color = curveColor,
                                style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )
                        }
                        is GraphElement.LineDef -> {
                            val lineColor = parseHexColorOrNull(el.colorHex) ?: GraphPalette[colorIdx++ % GraphPalette.size]
                            val p1 = Offset(toScreenX(el.x1), toScreenY(el.y1))
                            val p2 = Offset(toScreenX(el.x2), toScreenY(el.y2))
                            if (el.segmentOnly) {
                                drawLine(lineColor, p1, p2, strokeWidth = 2.2f, cap = StrokeCap.Round)
                            } else {
                                val dx = el.x2 - el.x1
                                val dy = el.y2 - el.y1
                                if (abs(dx) < 1e-9) {
                                    val sx = toScreenX(el.x1)
                                    drawLine(lineColor, Offset(sx, 0f), Offset(sx, h), strokeWidth = 2.2f)
                                } else {
                                    val slope = dy / dx
                                    val yLeft = el.y1 + slope * (bounds.xMin - el.x1)
                                    val yRight = el.y1 + slope * (bounds.xMax - el.x1)
                                    drawLine(
                                        lineColor,
                                        Offset(toScreenX(bounds.xMin), toScreenY(yLeft)),
                                        Offset(toScreenX(bounds.xMax), toScreenY(yRight)),
                                        strokeWidth = 2.2f,
                                    )
                                }
                            }
                        }
                        is GraphElement.CircleDef -> {
                            val cColor = parseHexColorOrNull(el.colorHex) ?: GraphPalette[colorIdx++ % GraphPalette.size]
                            val rx = (el.radius / bounds.width * w).toFloat()
                            val ry = (el.radius / bounds.height * h).toFloat()
                            val cx = toScreenX(el.cx)
                            val cy = toScreenY(el.cy)
                            drawOval(
                                color = cColor,
                                topLeft = Offset(cx - rx, cy - ry),
                                size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
                                style = Stroke(width = 2.2f),
                            )
                        }
                        is GraphElement.PointDef -> {
                            val pColor = parseHexColorOrNull(el.colorHex) ?: accent
                            val px = toScreenX(el.x)
                            val py = toScreenY(el.y)
                            drawCircle(pColor, radius = 5f, center = Offset(px, py))
                            if (el.label.isNotBlank()) {
                                val m = measurer.measure(el.label, tickStyle.copy(color = pColor, fontWeight = FontWeight.Bold))
                                drawText(m, topLeft = Offset(px + 8f, py - m.size.height / 2f))
                            }
                        }
                        is GraphElement.SliderDef -> Unit
                    }
                }
            }
        }

        // Interactive MochiSliders for obsidian-graphs slider elements
        if (sliderDefs.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                sliderDefs.forEach { slider ->
                    val currentVal = (sliderValues[slider.id] ?: slider.initial).toFloat()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = "${slider.name} = ${formatTick(currentVal.toDouble())}",
                            style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurface),
                            modifier = Modifier.width(76.dp),
                        )
                        MochiSlider(
                            value = currentVal,
                            onValueChange = { v ->
                                sliderValues[slider.id] = v.toDouble()
                                sliderValues[slider.name] = v.toDouble()
                            },
                            valueRange = slider.min.toFloat()..slider.max.toFloat(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Legend for plotted functions (renders LaTeX labels crisply via JLaTeXMath!)
        val curves = remember(parsed) { parsed.elements.filterIsInstance<GraphElement.FunctionCurve>() }
        if (curves.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                curves.forEachIndexed { idx, c ->
                    val col = parseHexColorOrNull(c.colorHex) ?: if (idx == 0) accent else GraphPalette[idx % GraphPalette.size]
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(col))
                        GraphLatexOrText(
                            raw = c.label,
                            color = colors.onSurfaceVariant,
                            style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant),
                            fontSizePx = 16f,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GraphLatexOrText(
    raw: String,
    color: Color,
    style: TextStyle,
    fontSizePx: Float,
) {
    val isLatex = remember(raw) {
        raw.contains("\\") || (raw.startsWith("$") && raw.endsWith("$")) || raw.contains("^")
    }
    if (!isLatex) {
        BasicText(text = raw, style = style)
        return
    }
    val expr = remember(raw) { raw.trim().removeSurrounding("$$").removeSurrounding("$").trim() }
    val argb = color.toArgb()
    var bmp by remember(expr, argb) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(expr, argb) {
        bmp = withContext(Dispatchers.Default) {
            PlatformBridge.renderLatex(expr, fontSizePx = fontSizePx, colorArgb = argb)
        }
    }
    val img = bmp
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = expr,
            contentScale = ContentScale.Fit,
            modifier = Modifier.height((img.height / 1.45f).coerceIn(14f, 34f).dp),
        )
    } else {
        BasicText(text = raw, style = style)
    }
}

@Composable
private fun GraphMiniBtn(icon: String, tint: Color, border: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(6.dp))
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MochiLucideIcon(name = icon, size = 13.dp, tint = tint)
    }
}
