package renako.ui.editor.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import renako.core.canvas.ExcalidrawElement
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HandNote / perfect-freehand inspired variable-width ink stroke engine.
 *
 * Produces fluid, calligraphy-like ink strokes with:
 * - Exponential streamline smoothing (removes pixel jitter without lag)
 * - Real stylus pressure support (Android S-Pen / Apple Pencil / Wacom)
 * - Velocity-simulated fountain-pen thinning when drawing with finger/mouse
 * - Natural tapered start & pointed flick exit ("笔锋")
 * - Quadratic-Bezier-smoothed closed polygon outline for crisp rendering at any zoom
 */
internal object InkStrokeEngine {

    private data class StrokePt(
        val x: Float,
        val y: Float,
        val pressure: Float,
        val vx: Float,
        val vy: Float,
        val dist: Float,
        val runningLength: Float,
    )

    fun isHighlighter(el: ExcalidrawElement): Boolean = el.type == "freedraw" && el.opacity < 60

    /**
     * Builds a smooth filled polygon [Path] representing a variable-width ink stroke.
     */
    fun buildVariableWidthInkPath(el: ExcalidrawElement): Path {
        val rawPts = el.points
        if (rawPts.isEmpty()) return Path()

        val ox = el.x.toFloat()
        val oy = el.y.toFloat()
        val baseSize = (el.strokeWidth.toFloat() * 1.45f).coerceIn(1.8f, 36f)

        // Single dot tap -> draw crisp circle
        if (rawPts.size == 1) {
            val cx = ox + rawPts[0][0].toFloat()
            val cy = oy + rawPts[0][1].toFloat()
            val r = (baseSize * 0.48f).coerceAtLeast(1.2f)
            return Path().apply { addOval(Rect(cx - r, cy - r, cx + r, cy + r)) }
        }

        // Check if real varying stylus pressure was recorded
        val hasRealPressure = el.pressures.size == rawPts.size && run {
            var minP = Double.MAX_VALUE
            var maxP = Double.MIN_VALUE
            for (p in el.pressures) {
                if (p < minP) minP = p
                if (p > maxP) maxP = p
            }
            (maxP - minP) > 0.04 && maxP > 0.05
        }

        // 1. Streamline exponential smoothing (removes stair-stepping)
        val streamline = 0.52f
        val smoothed = ArrayList<StrokePt>(rawPts.size)
        var prevX = ox + rawPts[0][0].toFloat()
        var prevY = oy + rawPts[0][1].toFloat()
        var prevP = if (hasRealPressure) el.pressures[0].toFloat().coerceIn(0.08f, 1f) else 0.5f
        var totalLen = 0f

        smoothed.add(StrokePt(prevX, prevY, prevP, 0f, 0f, 0f, 0f))

        for (i in 1 until rawPts.size) {
            val tx = ox + rawPts[i][0].toFloat()
            val ty = oy + rawPts[i][1].toFloat()
            val isLast = i == rawPts.lastIndex
            val sx = if (isLast) tx else prevX + (tx - prevX) * (1f - streamline)
            val sy = if (isLast) ty else prevY + (ty - prevY) * (1f - streamline)
            val dx = sx - prevX
            val dy = sy - prevY
            val dist = hypot(dx, dy)
            if (dist < 0.35f && !isLast) continue

            val ux = if (dist > 0.0001f) dx / dist else 0f
            val uy = if (dist > 0.0001f) dy / dist else 0f
            totalLen += dist

            val targetP = if (hasRealPressure) {
                el.pressures[i].toFloat().coerceIn(0.08f, 1f)
            } else {
                // Velocity-simulated fountain pen pressure: faster -> thinner, slower -> richer
                val sp = min(1f, dist / (baseSize * 2.2f).coerceAtLeast(6f))
                val rp = min(1f, 1f - sp)
                (prevP + (rp - prevP) * 0.28f).coerceIn(0.18f, 0.92f)
            }
            val smoothP = prevP + (targetP - prevP) * 0.45f
            smoothed.add(StrokePt(sx, sy, smoothP, ux, uy, dist, totalLen))
            prevX = sx
            prevY = sy
            prevP = smoothP
        }

        if (smoothed.size < 2 || totalLen < 0.5f) {
            val cx = smoothed.first().x
            val cy = smoothed.first().y
            val r = (baseSize * 0.48f).coerceAtLeast(1.2f)
            return Path().apply { addOval(Rect(cx - r, cy - r, cx + r, cy + r)) }
        }

        // Propagate first segment direction back to point 0
        smoothed[0] = smoothed[0].copy(vx = smoothed[1].vx, vy = smoothed[1].vy)

        // 2. Compute left & right contour points with natural start/end tapering ("笔锋")
        val thinning = 0.58f
        val taperStart = min(baseSize * 2.8f, totalLen * 0.22f)
        val taperEnd = min(baseSize * 4.2f, totalLen * 0.34f)
        val minRadius = (baseSize * 0.12f).coerceAtLeast(0.45f)

        val leftPts = ArrayList<Offset>(smoothed.size)
        val rightPts = ArrayList<Offset>(smoothed.size)

        var prevRadius = baseSize * 0.5f
        for (i in smoothed.indices) {
            val pt = smoothed[i]
            // Pressure-driven radius
            val pressureFactor = 0.5f - thinning * (0.5f - pt.pressure)
            var radius = (baseSize * 0.5f * pressureFactor).coerceAtLeast(minRadius)

            // Smooth start taper
            if (taperStart > 0.01f && pt.runningLength < taperStart) {
                val t = (pt.runningLength / taperStart).coerceIn(0f, 1f)
                val ease = t * (2f - t) // ease-out quad
                radius *= (0.35f + 0.65f * ease)
            }
            // Smooth pointed flick end taper
            val distFromEnd = totalLen - pt.runningLength
            if (taperEnd > 0.01f && distFromEnd < taperEnd) {
                val t = (distFromEnd / taperEnd).coerceIn(0f, 1f)
                val ease = t * t * (3f - 2f * t) // smoothstep to pointed tip
                radius *= (0.14f + 0.86f * ease)
            }

            // Smooth radius transitions to avoid bulges
            radius = if (i == 0) radius else prevRadius + (radius - prevRadius) * 0.55f
            prevRadius = radius

            // Average tangent with next point for silky corners
            val tx: Float
            val ty: Float
            if (i < smoothed.lastIndex) {
                val nx = pt.vx + smoothed[i + 1].vx
                val ny = pt.vy + smoothed[i + 1].vy
                val nLen = hypot(nx, ny)
                if (nLen > 0.001f) {
                    tx = nx / nLen
                    ty = ny / nLen
                } else {
                    tx = pt.vx
                    ty = pt.vy
                }
            } else {
                tx = pt.vx
                ty = pt.vy
            }

            // Perpendicular normal (-ty, tx)
            val oxN = -ty * radius
            val oyN = tx * radius
            leftPts.add(Offset(pt.x + oxN, pt.y + oyN))
            rightPts.add(Offset(pt.x - oxN, pt.y - oyN))
        }

        // 3. Build rounded start cap + pointed end cap + quadratic Bezier smoothed outline
        val outline = ArrayList<Offset>(leftPts.size * 2 + 12)

        // Start cap (semicircle around point 0 from right[0] -> left[0])
        val p0 = smoothed.first()
        val startAngle = kotlin.math.atan2((rightPts[0].y - p0.y).toDouble(), (rightPts[0].x - p0.x).toDouble())
        val startR = hypot(rightPts[0].x - p0.x, rightPts[0].y - p0.y)
        val capSteps = 5
        for (s in 1 until capSteps) {
            val a = startAngle - PI * s / capSteps
            outline.add(Offset(p0.x + (cos(a) * startR).toFloat(), p0.y + (sin(a) * startR).toFloat()))
        }

        outline.addAll(leftPts)

        // Pointed flick tip at final point
        val pLast = smoothed.last()
        val tipExtend = (prevRadius * 1.15f).coerceAtMost(baseSize * 0.65f)
        outline.add(Offset(pLast.x + pLast.vx * tipExtend, pLast.y + pLast.vy * tipExtend))

        for (i in rightPts.lastIndex downTo 0) {
            outline.add(rightPts[i])
        }

        return buildQuadraticClosedPath(outline)
    }

    /**
     * Builds a smooth quadratic-Bezier centerline [Path] for translucent highlighters.
     * Auto-straightens strokes that are already nearly straight (HandNote highlighter feel!).
     */
    fun buildHighlighterPath(el: ExcalidrawElement): Path {
        val rawPts = el.points
        if (rawPts.size < 2) return Path()
        val ox = el.x.toFloat()
        val oy = el.y.toFloat()

        val first = Offset(ox + rawPts.first()[0].toFloat(), oy + rawPts.first()[1].toFloat())
        val last = Offset(ox + rawPts.last()[0].toFloat(), oy + rawPts.last()[1].toFloat())
        val chord = hypot(last.x - first.x, last.y - first.y)

        // Auto-straighten highlighter if stroke is long enough and max perpendicular deviation is small
        if (chord > 40f && rawPts.size >= 5) {
            val ux = (last.x - first.x) / chord
            val uy = (last.y - first.y) / chord
            var maxDev = 0f
            for (pt in rawPts) {
                val px = ox + pt[0].toFloat() - first.x
                val py = oy + pt[1].toFloat() - first.y
                val perp = kotlin.math.abs(px * (-uy) + py * ux)
                if (perp > maxDev) maxDev = perp
            }
            if (maxDev < min(14f, chord * 0.08f)) {
                return Path().apply {
                    moveTo(first.x, first.y)
                    lineTo(last.x, last.y)
                }
            }
        }

        return Path().apply {
            moveTo(first.x, first.y)
            var prev = first
            for (i in 1 until rawPts.size) {
                val cur = Offset(ox + rawPts[i][0].toFloat(), oy + rawPts[i][1].toFloat())
                val mid = Offset((prev.x + cur.x) * 0.5f, (prev.y + cur.y) * 0.5f)
                quadraticTo(prev.x, prev.y, mid.x, mid.y)
                prev = cur
            }
            lineTo(last.x, last.y)
        }
    }

    /**
     * Computes accurate world-space bounding box for any element (including freedraw & arrow).
     */
    fun computeElementBounds(el: ExcalidrawElement): Rect {
        if ((el.type == "freedraw" || el.type == "line" || el.type == "arrow") && el.points.isNotEmpty()) {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            val ox = el.x.toFloat()
            val oy = el.y.toFloat()
            for (pt in el.points) {
                val px = ox + pt[0].toFloat()
                val py = oy + pt[1].toFloat()
                if (px < minX) minX = px
                if (py < minY) minY = py
                if (px > maxX) maxX = px
                if (py > maxY) maxY = py
            }
            val pad = max(el.strokeWidth.toFloat(), 6f)
            return Rect(minX - pad, minY - pad, maxX + pad, maxY + pad)
        }
        val x = el.x.toFloat()
        val y = el.y.toFloat()
        val w = max(el.width.toFloat(), 24f)
        val h = max(el.height.toFloat(), 24f)
        return Rect(x, y, x + w, y + h)
    }

    private fun buildQuadraticClosedPath(pts: List<Offset>): Path {
        val path = Path()
        if (pts.size < 3) return path
        val firstMid = Offset((pts.last().x + pts[0].x) * 0.5f, (pts.last().y + pts[0].y) * 0.5f)
        path.moveTo(firstMid.x, firstMid.y)
        for (i in pts.indices) {
            val cur = pts[i]
            val next = pts[(i + 1) % pts.size]
            val mid = Offset((cur.x + next.x) * 0.5f, (cur.y + next.y) * 0.5f)
            path.quadraticTo(cur.x, cur.y, mid.x, mid.y)
        }
        path.close()
        return path
    }

    /**
     * HandNote-style Shape Pen auto-recognition:
     * Snaps a freehand stroke into a clean `line`, `ellipse`, or `rectangle` if it closely matches one.
     */
    fun recognizeAutoShape(el: ExcalidrawElement): ExcalidrawElement? {
        if (el.type != "freedraw" || el.points.size < 6 || isHighlighter(el)) return null
        val ox = el.x.toFloat()
        val oy = el.y.toFloat()
        val pts = el.points.map { Offset(ox + it[0].toFloat(), oy + it[1].toFloat()) }
        val first = pts.first()
        val last = pts.last()

        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var perimeter = 0f
        for (i in pts.indices) {
            val p = pts[i]
            if (p.x < minX) minX = p.x; if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x; if (p.y > maxY) maxY = p.y
            if (i > 0) perimeter += hypot(p.x - pts[i - 1].x, p.y - pts[i - 1].y)
        }
        val w = maxX - minX
        val h = maxY - minY
        val chord = hypot(last.x - first.x, last.y - first.y)

        // 1. Straight line check
        if (chord > 40f && perimeter < chord * 1.16f) {
            val ux = (last.x - first.x) / chord
            val uy = (last.y - first.y) / chord
            var maxDev = 0f
            for (p in pts) {
                val dev = kotlin.math.abs((p.x - first.x) * (-uy) + (p.y - first.y) * ux)
                if (dev > maxDev) maxDev = dev
            }
            if (maxDev < min(14f, chord * 0.085f)) {
                return el.copy(
                    type = "line",
                    x = first.x.toDouble(),
                    y = first.y.toDouble(),
                    width = (last.x - first.x).toDouble(),
                    height = (last.y - first.y).toDouble(),
                    points = listOf(listOf(0.0, 0.0), listOf((last.x - first.x).toDouble(), (last.y - first.y).toDouble())),
                    pressures = emptyList(),
                )
            }
        }

        // 2. Closed shape check (ellipse vs rectangle)
        if (w > 26f && h > 26f && chord < max(42f, perimeter * 0.18f)) {
            val cx = (minX + maxX) * 0.5f
            val cy = (minY + maxY) * 0.5f
            val rx = (w * 0.5f).coerceAtLeast(1f)
            val ry = (h * 0.5f).coerceAtLeast(1f)

            var ellipseErrSum = 0f
            var rectErrSum = 0f
            val diag = hypot(w, h).coerceAtLeast(1f)
            for (p in pts) {
                val nx = (p.x - cx) / rx
                val ny = (p.y - cy) / ry
                ellipseErrSum += kotlin.math.abs(sqrt(nx * nx + ny * ny) - 1f)

                val dEdge = min(min(kotlin.math.abs(p.x - minX), kotlin.math.abs(p.x - maxX)), min(kotlin.math.abs(p.y - minY), kotlin.math.abs(p.y - maxY)))
                rectErrSum += dEdge / diag
            }
            val avgEllipseErr = ellipseErrSum / pts.size
            val avgRectErr = rectErrSum / pts.size

            if (avgEllipseErr < 0.22f && avgEllipseErr <= avgRectErr * 2.4f) {
                return el.copy(
                    type = "ellipse",
                    x = minX.toDouble(),
                    y = minY.toDouble(),
                    width = w.toDouble(),
                    height = h.toDouble(),
                    points = emptyList(),
                    pressures = emptyList(),
                )
            }
            if (avgRectErr < 0.095f) {
                return el.copy(
                    type = "rectangle",
                    x = minX.toDouble(),
                    y = minY.toDouble(),
                    width = w.toDouble(),
                    height = h.toDouble(),
                    points = emptyList(),
                    pressures = emptyList(),
                )
            }
        }
        return null
    }
}
