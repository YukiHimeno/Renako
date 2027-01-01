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

        // 1. Streamline exponential smoothing (responsive for crisp CJK & fast curves)
        val streamline = 0.26f
        val rawSmoothed = ArrayList<Triple<Float, Float, Float>>(rawPts.size)
        var prevX = ox + rawPts[0][0].toFloat()
        var prevY = oy + rawPts[0][1].toFloat()
        var prevP = if (hasRealPressure) el.pressures[0].toFloat().coerceIn(0.08f, 1f) else 0.5f

        rawSmoothed.add(Triple(prevX, prevY, prevP))

        for (i in 1 until rawPts.size) {
            val tx = ox + rawPts[i][0].toFloat()
            val ty = oy + rawPts[i][1].toFloat()
            val isLast = i == rawPts.lastIndex
            val sx = if (isLast) tx else prevX + (tx - prevX) * (1f - streamline)
            val sy = if (isLast) ty else prevY + (ty - prevY) * (1f - streamline)
            val dx = sx - prevX
            val dy = sy - prevY
            val dist = hypot(dx, dy)
            if (dist < 0.18f && !isLast) continue

            val targetP = if (hasRealPressure) {
                el.pressures[i].toFloat().coerceIn(0.08f, 1f)
            } else {
                // Velocity-simulated fountain pen pressure: faster -> thinner, slower -> richer
                val sp = min(1f, dist / (baseSize * 2.2f).coerceAtLeast(6f))
                val rp = min(1f, 1f - sp)
                (prevP + (rp - prevP) * 0.28f).coerceIn(0.18f, 0.92f)
            }
            val smoothP = prevP + (targetP - prevP) * 0.45f
            rawSmoothed.add(Triple(sx, sy, smoothP))
            prevX = sx
            prevY = sy
            prevP = smoothP
        }

        // 1b. Catmull-Rom spline upsampling so fast curves have zero polygonal flat segments
        val upsampled = upsampleCatmullRom(rawSmoothed, maxStep = (baseSize * 0.45f).coerceIn(1.1f, 3.2f))

        val smoothed = ArrayList<StrokePt>(upsampled.size)
        var totalLen = 0f
        smoothed.add(StrokePt(upsampled[0].first, upsampled[0].second, upsampled[0].third, 0f, 0f, 0f, 0f))
        for (i in 1 until upsampled.size) {
            val cur = upsampled[i]
            val prev = smoothed.last()
            val dx = cur.first - prev.x
            val dy = cur.second - prev.y
            val dist = hypot(dx, dy)
            if (dist < 0.12f && i != upsampled.lastIndex) continue
            val ux = if (dist > 0.0001f) dx / dist else prev.vx
            val uy = if (dist > 0.0001f) dy / dist else prev.vy
            totalLen += dist
            smoothed.add(StrokePt(cur.first, cur.second, cur.third, ux, uy, dist, totalLen))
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
        val capSteps = 8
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

    private fun upsampleCatmullRom(
        pts: List<Triple<Float, Float, Float>>,
        maxStep: Float,
    ): List<Triple<Float, Float, Float>> {
        if (pts.size < 3) return pts
        val out = ArrayList<Triple<Float, Float, Float>>(pts.size * 2)
        out.add(pts.first())
        for (i in 0 until pts.lastIndex) {
            val p0 = pts[(i - 1).coerceAtLeast(0)]
            val p1 = pts[i]
            val p2 = pts[i + 1]
            val p3 = pts[(i + 2).coerceAtMost(pts.lastIndex)]
            val segLen = hypot(p2.first - p1.first, p2.second - p1.second)
            val steps = (segLen / maxStep).toInt().coerceIn(1, 12)
            for (s in 1..steps) {
                val t = s.toFloat() / steps
                val t2 = t * t
                val t3 = t2 * t
                val x = 0.5f * (
                    (2f * p1.first) +
                        (-p0.first + p2.first) * t +
                        (2f * p0.first - 5f * p1.first + 4f * p2.first - p3.first) * t2 +
                        (-p0.first + 3f * p1.first - 3f * p2.first + p3.first) * t3
                    )
                val y = 0.5f * (
                    (2f * p1.second) +
                        (-p0.second + p2.second) * t +
                        (2f * p0.second - 5f * p1.second + 4f * p2.second - p3.second) * t2 +
                        (-p0.second + 3f * p1.second - 3f * p2.second + p3.second) * t3
                    )
                val p = p1.third + (p2.third - p1.third) * t
                out.add(Triple(x, y, p))
            }
        }
        return out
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
     * Pixel / partial eraser: splits `freedraw` strokes along the circular eraser brush
     * so only the touched portion of ink is removed, leaving clean sub-strokes on either side.
     */
    fun pixelEraseElements(
        elements: List<ExcalidrawElement>,
        eraserWorld: Offset,
        eraserRadius: Float,
    ): List<ExcalidrawElement>? {
        val rSq = eraserRadius * eraserRadius
        var changed = false
        val result = ArrayList<ExcalidrawElement>(elements.size)

        for (el in elements) {
            if (el.isDeleted || el.type != "freedraw" || el.points.isEmpty()) {
                result.add(el)
                continue
            }
            val bounds = computeElementBounds(el)
            if (eraserWorld.x + eraserRadius < bounds.left ||
                eraserWorld.x - eraserRadius > bounds.right ||
                eraserWorld.y + eraserRadius < bounds.top ||
                eraserWorld.y - eraserRadius > bounds.bottom
            ) {
                result.add(el)
                continue
            }

            val ox = el.x.toFloat()
            val oy = el.y.toFloat()
            val hasPressures = el.pressures.size == el.points.size
            val pieces = mutableListOf<Pair<MutableList<List<Double>>, MutableList<Double>>>()
            var curPts = mutableListOf<List<Double>>()
            var curPressures = mutableListOf<Double>()
            var hitThisEl = false

            for (i in el.points.indices) {
                val pt = el.points[i]
                val wx = ox + pt[0].toFloat()
                val wy = oy + pt[1].toFloat()
                val dx = wx - eraserWorld.x
                val dy = wy - eraserWorld.y
                var inside = (dx * dx + dy * dy) <= rSq

                // Also check segment intersection from previous kept point so fast strokes don't skip
                if (!inside && curPts.isNotEmpty()) {
                    val prev = curPts.last()
                    val px = ox + prev[0].toFloat()
                    val py = oy + prev[1].toFloat()
                    inside = pointToSegmentDistSq(eraserWorld.x, eraserWorld.y, px, py, wx, wy) <= rSq
                }

                if (inside) {
                    hitThisEl = true
                    if (curPts.size >= 2) {
                        pieces.add(curPts to curPressures)
                    }
                    curPts = mutableListOf()
                    curPressures = mutableListOf()
                } else {
                    curPts.add(pt)
                    if (hasPressures) curPressures.add(el.pressures[i])
                }
            }
            if (curPts.size >= 2) {
                pieces.add(curPts to curPressures)
            }

            if (!hitThisEl) {
                result.add(el)
            } else {
                changed = true
                pieces.forEachIndexed { idx, (pList, prList) ->
                    val newId = if (idx == 0) el.id else "${el.id}_s${System.nanoTime() and 0xFFFF}_$idx"
                    val piece = el.copy(
                        id = newId,
                        points = pList,
                        pressures = if (hasPressures) prList else emptyList(),
                    )
                    val b = computeElementBounds(piece)
                    result.add(piece.copy(width = b.width.toDouble(), height = b.height.toDouble()))
                }
            }
        }
        return if (changed) result else null
    }

    private fun pointToSegmentDistSq(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-6f) {
            val dx = px - ax; val dy = py - ay
            return dx * dx + dy * dy
        }
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + t * abx
        val cy = ay + t * aby
        val dx = px - cx; val dy = py - cy
        return dx * dx + dy * dy
    }

    /**
     * Rich Shape Pen auto-recognition:
     * Recognizes straight lines (with H/V snap), arrows, circles/ellipses, squares/rectangles,
     * diamonds, triangles, pentagons/hexagons, and clean multi-segment polylines (L/V/Z).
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
        val diag = hypot(w, h).coerceAtLeast(1f)
        val chord = hypot(last.x - first.x, last.y - first.y)

        // 1. Straight line check (with gentle horizontal / vertical snap within 5 degrees)
        if (chord > 36f && perimeter < chord * 1.16f) {
            val ux = (last.x - first.x) / chord
            val uy = (last.y - first.y) / chord
            var maxDev = 0f
            for (p in pts) {
                val dev = kotlin.math.abs((p.x - first.x) * (-uy) + (p.y - first.y) * ux)
                if (dev > maxDev) maxDev = dev
            }
            if (maxDev < min(14f, chord * 0.085f)) {
                var endX = last.x
                var endY = last.y
                if (kotlin.math.abs(endY - first.y) < chord * 0.085f) endY = first.y
                else if (kotlin.math.abs(endX - first.x) < chord * 0.085f) endX = first.x
                return el.copy(
                    type = "line",
                    x = first.x.toDouble(),
                    y = first.y.toDouble(),
                    width = (endX - first.x).toDouble(),
                    height = (endY - first.y).toDouble(),
                    points = listOf(listOf(0.0, 0.0), listOf((endX - first.x).toDouble(), (endY - first.y).toDouble())),
                    pressures = emptyList(),
                )
            }
        }

        // 2. Single-stroke Arrow check (long straight shaft + sharp reverse flick at tip)
        if (pts.size >= 10 && diag > 50f) {
            var tipIdx = 0
            var maxDistFromStart = 0f
            for (i in 1 until pts.size) {
                val d = hypot(pts[i].x - first.x, pts[i].y - first.y)
                if (d > maxDistFromStart) {
                    maxDistFromStart = d
                    tipIdx = i
                }
            }
            if (tipIdx in (pts.size / 2) until (pts.size - 2) && maxDistFromStart > 45f) {
                val tip = pts[tipIdx]
                val tailLen = hypot(last.x - tip.x, last.y - tip.y)
                val shaftPts = pts.subList(0, tipIdx + 1)
                val shaftUx = (tip.x - first.x) / maxDistFromStart
                val shaftUy = (tip.y - first.y) / maxDistFromStart
                var shaftMaxDev = 0f
                for (p in shaftPts) {
                    val dev = kotlin.math.abs((p.x - first.x) * (-shaftUy) + (p.y - first.y) * shaftUx)
                    if (dev > shaftMaxDev) shaftMaxDev = dev
                }
                // Tail turns backward toward start (dot product < -0.25) and is short relative to shaft
                val tailDot = if (tailLen > 1f) ((last.x - tip.x) * shaftUx + (last.y - tip.y) * shaftUy) / tailLen else 0f
                if (shaftMaxDev < min(15f, maxDistFromStart * 0.10f) &&
                    tailLen in 8f..(maxDistFromStart * 0.45f) &&
                    tailDot < -0.25f
                ) {
                    return el.copy(
                        type = "arrow",
                        x = first.x.toDouble(),
                        y = first.y.toDouble(),
                        width = (tip.x - first.x).toDouble(),
                        height = (tip.y - first.y).toDouble(),
                        points = listOf(listOf(0.0, 0.0), listOf((tip.x - first.x).toDouble(), (tip.y - first.y).toDouble())),
                        pressures = emptyList(),
                    )
                }
            }
        }

        // 3. Closed shape check (Circle/Ellipse, Square/Rectangle, Diamond, Triangle, Pentagon, Hexagon)
        val isClosed = w > 24f && h > 24f && chord < max(46f, perimeter * 0.22f)
        if (isClosed) {
            val cx = (minX + maxX) * 0.5f
            val cy = (minY + maxY) * 0.5f
            val rx = (w * 0.5f).coerceAtLeast(1f)
            val ry = (h * 0.5f).coerceAtLeast(1f)

            // Simplify closed contour with Douglas-Peucker
            val simplified = douglasPeucker(pts, epsilon = (diag * 0.068f).coerceIn(7f, 22f))
            val corners = if (simplified.size > 2 && hypot(simplified.last().x - simplified.first().x, simplified.last().y - simplified.first().y) < diag * 0.18f) {
                simplified.dropLast(1)
            } else simplified

            // 3a. Triangle (3 corners)
            if (corners.size == 3) {
                val poly = corners + corners.first()
                return buildCleanPolygonLine(el, poly)
            }

            // 3b. Evaluate Ellipse, Rectangle, and Diamond fit errors
            var ellipseErrSum = 0f
            var rectErrSum = 0f
            var diamondErrSum = 0f
            for (p in pts) {
                val nx = (p.x - cx) / rx
                val ny = (p.y - cy) / ry
                ellipseErrSum += kotlin.math.abs(sqrt(nx * nx + ny * ny) - 1f)
                diamondErrSum += kotlin.math.abs((kotlin.math.abs(nx) + kotlin.math.abs(ny)) - 1f)
                val dEdge = min(
                    min(kotlin.math.abs(p.x - minX), kotlin.math.abs(p.x - maxX)),
                    min(kotlin.math.abs(p.y - minY), kotlin.math.abs(p.y - maxY)),
                )
                rectErrSum += dEdge / diag
            }
            val avgEllipseErr = ellipseErrSum / pts.size
            val avgDiamondErr = diamondErrSum / pts.size
            val avgRectErr = rectErrSum / pts.size

            // Diamond wins when L1 norm |nx|+|ny|≈1 is clearly better than both circle & rectangle
            if (avgDiamondErr < 0.17f && avgDiamondErr < avgEllipseErr * 0.85f && avgDiamondErr < avgRectErr * 2.2f) {
                return el.copy(
                    type = "diamond",
                    x = minX.toDouble(),
                    y = minY.toDouble(),
                    width = w.toDouble(),
                    height = h.toDouble(),
                    points = emptyList(),
                    pressures = emptyList(),
                )
            }

            // Circle / Ellipse (snap near-circle to exact circle)
            if (avgEllipseErr < 0.22f && avgEllipseErr <= avgRectErr * 2.3f) {
                val aspect = w / h
                val (fx, fy, fw, fh) = if (aspect in 0.82f..1.22f) {
                    val side = (w + h) * 0.5f
                    listOf(cx - side * 0.5f, cy - side * 0.5f, side, side)
                } else {
                    listOf(minX, minY, w, h)
                }
                return el.copy(
                    type = "ellipse",
                    x = fx.toDouble(),
                    y = fy.toDouble(),
                    width = fw.toDouble(),
                    height = fh.toDouble(),
                    points = emptyList(),
                    pressures = emptyList(),
                )
            }

            // Square / Rectangle (snap near-square to exact square)
            if (avgRectErr < 0.10f) {
                val aspect = w / h
                val (fx, fy, fw, fh) = if (aspect in 0.82f..1.22f) {
                    val side = (w + h) * 0.5f
                    listOf(cx - side * 0.5f, cy - side * 0.5f, side, side)
                } else {
                    listOf(minX, minY, w, h)
                }
                return el.copy(
                    type = "rectangle",
                    x = fx.toDouble(),
                    y = fy.toDouble(),
                    width = fw.toDouble(),
                    height = fh.toDouble(),
                    points = emptyList(),
                    pressures = emptyList(),
                )
            }

            // 3c. Pentagon (5 corners) or Hexagon (6 corners)
            if (corners.size in 5..6) {
                val poly = corners + corners.first()
                return buildCleanPolygonLine(el, poly)
            }
        }

        // 4. Open multi-segment polyline check (L-shape, V-shape, Z-shape, 2-4 crisp straight segments)
        if (!isClosed && diag > 48f) {
            val simplified = douglasPeucker(pts, epsilon = (diag * 0.055f).coerceIn(6f, 18f))
            if (simplified.size in 3..5) {
                var polyLen = 0f
                for (i in 1 until simplified.size) {
                    polyLen += hypot(simplified[i].x - simplified[i - 1].x, simplified[i].y - simplified[i - 1].y)
                }
                // Only snap if the hand-drawn stroke closely follows those straight segments
                if (polyLen > 30f && perimeter < polyLen * 1.18f) {
                    return buildCleanPolygonLine(el, simplified)
                }
            }
        }

        return null
    }

    private fun buildCleanPolygonLine(el: ExcalidrawElement, vertices: List<Offset>): ExcalidrawElement {
        val origin = vertices.first()
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        vertices.forEach { v ->
            if (v.x < minX) minX = v.x; if (v.y < minY) minY = v.y
            if (v.x > maxX) maxX = v.x; if (v.y > maxY) maxY = v.y
        }
        return el.copy(
            type = "line",
            x = origin.x.toDouble(),
            y = origin.y.toDouble(),
            width = (maxX - minX).toDouble(),
            height = (maxY - minY).toDouble(),
            points = vertices.map { listOf((it.x - origin.x).toDouble(), (it.y - origin.y).toDouble()) },
            pressures = emptyList(),
        )
    }

    private fun douglasPeucker(pts: List<Offset>, epsilon: Float): List<Offset> {
        if (pts.size <= 2) return pts
        val first = pts.first()
        val last = pts.last()
        var maxDistSq = 0f
        var index = 0
        for (i in 1 until pts.lastIndex) {
            val dSq = pointToSegmentDistSq(pts[i].x, pts[i].y, first.x, first.y, last.x, last.y)
            if (dSq > maxDistSq) {
                maxDistSq = dSq
                index = i
            }
        }
        return if (maxDistSq > epsilon * epsilon) {
            val left = douglasPeucker(pts.subList(0, index + 1), epsilon)
            val right = douglasPeucker(pts.subList(index, pts.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(first, last)
        }
    }
}
