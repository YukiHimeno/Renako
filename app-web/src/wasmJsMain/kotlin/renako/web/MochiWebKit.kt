package renako.web

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

data class MochiWebColors(
    val background: Color,
    val surfaceContainerLowest: Color,
    val surfaceContainerLow: Color,
    val primary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val outlineVariant: Color,
)

fun mochiWebLightColors(): MochiWebColors = MochiWebColors(
    background = Color(0xFFFCF8FE),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF9F5FB),
    primary = Color(0xFF5B5A8B),
    primaryContainer = Color(0xFFBBB9F1),
    onPrimaryContainer = Color(0xFF363564),
    onSurface = Color(0xFF32313B),
    onSurfaceVariant = Color(0xFF555459),
    outlineVariant = Color(0xFFB3B0BC),
)

fun mochiWebDarkColors(): MochiWebColors = MochiWebColors(
    background = Color(0xFF131317),
    surfaceContainerLowest = Color(0xFF0E0E12),
    surfaceContainerLow = Color(0xFF1C1B20),
    primary = Color(0xFFC5C2EE),
    primaryContainer = Color(0xFF504F74),
    onPrimaryContainer = Color(0xFFE3E0FF),
    onSurface = Color(0xFFE7E4F0),
    onSurfaceVariant = Color(0xFFA29FA5),
    outlineVariant = Color(0xFF484750),
)

/**
 * Monochrome Lucide-style vector icon renderer in pure Compose Canvas
 * for Kotlin/Wasm compatibility with Mochi Design.
 */
@Composable
fun MochiWebIcon(
    name: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = (w * 0.085f).coerceAtLeast(1.4f), cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (name) {
            "umbrella" -> {
                // Monet Blue dome curved-handle umbrella
                val dome = Path().apply {
                    moveTo(w * 0.14f, h * 0.56f)
                    cubicTo(w * 0.14f, h * 0.22f, w * 0.86f, h * 0.22f, w * 0.86f, h * 0.56f)
                    close()
                }
                drawPath(dome, tint, style = stroke)
                drawLine(tint, Offset(w * 0.5f, h * 0.16f), Offset(w * 0.5f, h * 0.26f), stroke.width, StrokeCap.Round)
                val handle = Path().apply {
                    moveTo(w * 0.5f, h * 0.56f)
                    lineTo(w * 0.5f, h * 0.78f)
                    cubicTo(w * 0.5f, h * 0.90f, w * 0.30f, h * 0.90f, w * 0.30f, h * 0.78f)
                }
                drawPath(handle, tint, style = stroke)
            }
            "panel-left" -> {
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.68f), CornerRadius(w * 0.12f), style = stroke)
                drawLine(tint, Offset(w * 0.38f, h * 0.16f), Offset(w * 0.38f, h * 0.84f), stroke.width)
            }
            "panel-right" -> {
                drawRoundRect(tint, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.68f), CornerRadius(w * 0.12f), style = stroke)
                drawLine(tint, Offset(w * 0.62f, h * 0.16f), Offset(w * 0.62f, h * 0.84f), stroke.width)
            }
            "file-text", "file-plus" -> {
                drawRoundRect(tint, Offset(w * 0.2f, h * 0.12f), Size(w * 0.6f, h * 0.76f), CornerRadius(w * 0.1f), style = stroke)
                if (name == "file-plus") {
                    drawLine(tint, Offset(w * 0.5f, h * 0.36f), Offset(w * 0.5f, h * 0.64f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.36f, h * 0.5f), Offset(w * 0.64f, h * 0.5f), stroke.width, StrokeCap.Round)
                } else {
                    drawLine(tint, Offset(w * 0.34f, h * 0.4f), Offset(w * 0.66f, h * 0.4f), stroke.width, StrokeCap.Round)
                    drawLine(tint, Offset(w * 0.34f, h * 0.58f), Offset(w * 0.66f, h * 0.58f), stroke.width, StrokeCap.Round)
                }
            }
            "pen-tool" -> {
                drawLine(tint, Offset(w * 0.2f, h * 0.8f), Offset(w * 0.76f, h * 0.24f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.2f), Offset(w * 0.8f, h * 0.38f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.2f, h * 0.8f), Offset(w * 0.34f, h * 0.76f), stroke.width, StrokeCap.Round)
            }
            "table" -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.16f), Size(w * 0.72f, h * 0.68f), CornerRadius(w * 0.1f), style = stroke)
                drawLine(tint, Offset(w * 0.14f, h * 0.42f), Offset(w * 0.86f, h * 0.42f), stroke.width)
                drawLine(tint, Offset(w * 0.46f, h * 0.16f), Offset(w * 0.46f, h * 0.84f), stroke.width)
            }
            "search" -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.65f, h * 0.65f), Offset(w * 0.84f, h * 0.84f), stroke.width, StrokeCap.Round)
            }
            "sun" -> {
                drawCircle(tint, radius = w * 0.2f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(tint, Offset(w * 0.5f, h * 0.12f), Offset(w * 0.5f, h * 0.22f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.5f, h * 0.78f), Offset(w * 0.5f, h * 0.88f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.12f, h * 0.5f), Offset(w * 0.22f, h * 0.5f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.78f, h * 0.5f), Offset(w * 0.88f, h * 0.5f), stroke.width, StrokeCap.Round)
            }
            "moon" -> {
                val p = Path().apply {
                    moveTo(w * 0.62f, h * 0.18f)
                    cubicTo(w * 0.22f, h * 0.24f, w * 0.22f, h * 0.82f, w * 0.72f, h * 0.80f)
                    cubicTo(w * 0.48f, h * 0.72f, w * 0.46f, h * 0.36f, w * 0.62f, h * 0.18f)
                }
                drawPath(p, tint, style = stroke)
            }
            "x" -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), stroke.width, StrokeCap.Round)
            }
            "square" -> {
                drawRoundRect(tint, Offset(w * 0.18f, h * 0.18f), Size(w * 0.64f, h * 0.64f), CornerRadius(w * 0.12f), style = stroke)
            }
            "check-square" -> {
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), CornerRadius(w * 0.12f), style = stroke)
                val check = Path().apply {
                    moveTo(w * 0.32f, h * 0.52f)
                    lineTo(w * 0.45f, h * 0.66f)
                    lineTo(w * 0.70f, h * 0.36f)
                }
                drawPath(check, tint, style = stroke)
            }
            "circle" -> {
                drawCircle(tint, radius = w * 0.32f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
            }
            "eraser" -> {
                drawRoundRect(tint, Offset(w * 0.16f, h * 0.34f), Size(w * 0.68f, h * 0.38f), CornerRadius(w * 0.1f), style = stroke)
                drawLine(tint, Offset(w * 0.44f, h * 0.34f), Offset(w * 0.44f, h * 0.72f), stroke.width)
            }
            "undo-2" -> {
                val p = Path().apply {
                    moveTo(w * 0.38f, h * 0.26f)
                    lineTo(w * 0.20f, h * 0.44f)
                    lineTo(w * 0.38f, h * 0.62f)
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(w * 0.22f, h * 0.44f), Offset(w * 0.76f, h * 0.44f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.44f), Offset(w * 0.76f, h * 0.74f), stroke.width, StrokeCap.Round)
            }
            "trash-2" -> {
                drawLine(tint, Offset(w * 0.2f, h * 0.28f), Offset(w * 0.8f, h * 0.28f), stroke.width, StrokeCap.Round)
                drawRoundRect(tint, Offset(w * 0.26f, h * 0.28f), Size(w * 0.48f, h * 0.54f), CornerRadius(w * 0.08f), style = stroke)
            }
            else -> {
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
            }
        }
    }
}
