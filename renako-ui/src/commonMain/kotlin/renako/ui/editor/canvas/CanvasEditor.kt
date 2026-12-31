package renako.ui.editor.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import renako.core.canvas.ExcalidrawDocument
import renako.core.canvas.ExcalidrawElement
import renako.core.cas.ContentAddressedStore
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private enum class ExcaliTool(val icon: String, val shortLabel: String) {
    SELECT("mouse-pointer-2", "选择"),
    PAN("hand", "抓手"),
    RECT("square", "矩形"),
    DIAMOND("diamond", "菱形"),
    ELLIPSE("circle", "椭圆"),
    ARROW("arrow-up-right", "箭头"),
    PEN("pencil", "画笔"),
    HIGHLIGHTER("highlighter", "荧光笔"),
    TEXT("type", "文字"),
    ERASER("eraser", "橡皮"),
}

private val excaliPalette = listOf(
    "#1e1e1e",
    "#1971c2",
    "#e03131",
    "#2f9e44",
    "#f08c00",
    "#9c36b5",
)

/**
 * 绘板 (Canvas) — Excalidraw.com-inspired infinite whiteboard with Rough.js-style
 * hand-drawn rendering, element selection/move, undo/redo, wheel zoom, and PDF page annotation.
 *
 * Uses pure Compose Canvas + floating lightweight pill chrome (zero Mochi widgets inside viewport).
 */
@Composable
fun CanvasEditor(
    noteId: String,
    document: ExcalidrawDocument,
    cas: ContentAddressedStore,
    onDocumentChange: (ExcalidrawDocument) -> Unit,
    onInsertPdf: () -> Unit,
    onImportExcalidraw: () -> Unit,
    onExportExcalidraw: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val shapes = MochiTheme.shapes
    val isDark = palette.isDark
    val canvasBg = palette.surfaceContainerLowest
    val panelBg = palette.surfaceContainerLow
    val panelBorder = palette.outlineVariant.copy(alpha = 0.6f)
    val fg = palette.onSurface
    val accent = palette.primary

    val textMeasurer = rememberTextMeasurer()

    var activeTool by remember { mutableStateOf(ExcaliTool.SELECT) }
    var activeColorHex by remember { mutableStateOf(if (isDark) "#f3f4f6" else "#1e1e1e") }
    var strokeWidth by remember { mutableStateOf(2.5) }
    var roughness by remember { mutableStateOf(1) } // 0 = clean, 1 = artist, 2 = cartoonist
    var panOffset by remember(noteId) { mutableStateOf(Offset.Zero) }
    var zoom by remember(noteId) { mutableStateOf(1f) }

    var selectedId by remember(noteId) { mutableStateOf<String?>(null) }
    var draftElement by remember(noteId) { mutableStateOf<ExcalidrawElement?>(null) }
    var dragStartWorld by remember(noteId) { mutableStateOf<Offset?>(null) }

    // Undo / Redo stacks scoped per noteId
    val undoStack = remember(noteId) { mutableStateListOf<ExcalidrawDocument>() }
    val redoStack = remember(noteId) { mutableStateListOf<ExcalidrawDocument>() }

    fun commitDoc(next: ExcalidrawDocument) {
        undoStack.add(document)
        if (undoStack.size > 40) undoStack.removeAt(0)
        redoStack.clear()
        onDocumentChange(next)
    }

    var pendingTextWorldPos by remember { mutableStateOf<Offset?>(null) }
    var editingTextElementId by remember { mutableStateOf<String?>(null) }
    var textDraft by remember { mutableStateOf("") }
    var textFontSize by remember { mutableStateOf(18.0) }

    // Always-current state refs for pointerInput(noteId) so gestures NEVER cancel mid-drag!
    val curTool by rememberUpdatedState(activeTool)
    val curColor by rememberUpdatedState(activeColorHex)
    val curStrokeW by rememberUpdatedState(strokeWidth)
    val curRough by rememberUpdatedState(roughness)
    val curPan by rememberUpdatedState(panOffset)
    val curZoom by rememberUpdatedState(zoom)
    val curDoc by rememberUpdatedState(document)
    val curSelectedId by rememberUpdatedState(selectedId)
    val curOnDocChange by rememberUpdatedState(onDocumentChange)

    fun openTextEditorFor(el: ExcalidrawElement) {
        editingTextElementId = el.id
        pendingTextWorldPos = Offset(el.x.toFloat(), el.y.toFloat())
        textDraft = el.text.orEmpty()
        textFontSize = el.fontSize ?: 18.0
        activeColorHex = el.strokeColor
    }

    // Async PDF page bitmap cache
    val renderedPdfCache = remember { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(document.renakoPdfPages) {
        withContext(Dispatchers.IO) {
            for (page in document.renakoPdfPages) {
                val key = "${page.pdfBlobSha256}:${page.pageIndex}"
                if (renderedPdfCache.containsKey(key)) continue
                val bytes = cas.getBytes(page.pdfBlobSha256) ?: continue
                PlatformBridge.renderPdfPage(bytes, page.pageIndex, dpi = 140f)?.let {
                    renderedPdfCache[key] = it.bitmap
                }
            }
        }
    }

    // Draggable floating toolbar offsets (resettable by double-clicking their grip handle)
    var toolBarOffset by remember(noteId) { mutableStateOf(Offset.Zero) }
    var fileBarOffset by remember(noteId) { mutableStateOf(Offset.Zero) }
    var styleBarOffset by remember(noteId) { mutableStateOf(Offset.Zero) }
    var zoomBarOffset by remember(noteId) { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(canvasBg).clipToBounds()) {
        val maxW = constraints.maxWidth.toFloat().coerceAtLeast(320f)
        val maxH = constraints.maxHeight.toFloat().coerceAtLeast(320f)
        fun clampToolBar(o: Offset): Offset = Offset(
            o.x.coerceIn(-(maxW * 0.36f), maxW * 0.36f),
            o.y.coerceIn(0f, (maxH - 76f).coerceAtLeast(0f)),
        )
        fun clampFileBar(o: Offset): Offset = Offset(
            o.x.coerceIn(-(maxW - 240f).coerceAtLeast(0f), 0f),
            o.y.coerceIn(0f, (maxH - 76f).coerceAtLeast(0f)),
        )
        fun clampStyleBar(o: Offset): Offset = Offset(
            o.x.coerceIn(0f, (maxW - 140f).coerceAtLeast(0f)),
            o.y.coerceIn(-(maxH * 0.34f), maxH * 0.34f),
        )
        fun clampZoomBar(o: Offset): Offset = Offset(
            o.x.coerceIn(0f, (maxW - 340f).coerceAtLeast(0f)),
            o.y.coerceIn(-(maxH - 76f).coerceAtLeast(0f), 0f),
        )
        // 1. Full-bleed infinite Excalidraw Canvas
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                // Scroll wheel zoom
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Scroll) {
                                val deltaY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (deltaY != 0f) {
                                    val factor = if (deltaY < 0) 1.08f else 0.92f
                                    zoom = (zoom * factor).coerceIn(0.25f, 4f)
                                }
                            }
                        }
                    }
                }
                .pointerInput(noteId) {
                    detectTapGestures(
                        onTap = { tapPx ->
                            val world = (tapPx - curPan) / curZoom
                            when (curTool) {
                                ExcaliTool.SELECT -> {
                                    selectedId = findHitElement(curDoc.elements, world)?.id
                                }
                                ExcaliTool.TEXT -> {
                                    val hitText = findHitElement(curDoc.elements, world)?.takeIf { it.type == "text" }
                                    if (hitText != null) {
                                        openTextEditorFor(hitText)
                                    } else {
                                        editingTextElementId = null
                                        pendingTextWorldPos = world
                                        textDraft = ""
                                        textFontSize = 18.0
                                    }
                                }
                                ExcaliTool.ERASER -> {
                                    findHitElement(curDoc.elements, world)?.let { hit ->
                                        commitDoc(curDoc.copy(elements = curDoc.elements.filterNot { it.id == hit.id }))
                                        if (curSelectedId == hit.id) selectedId = null
                                    }
                                }
                                else -> Unit
                            }
                        },
                        onDoubleTap = { tapPx ->
                            val world = (tapPx - curPan) / curZoom
                            val hit = findHitElement(curDoc.elements, world)
                            if (hit != null && hit.type == "text") {
                                selectedId = hit.id
                                openTextEditorFor(hit)
                            }
                        },
                    )
                }
                .pointerInput(noteId) {
                    detectDragGestures(
                        onDragStart = { startPx ->
                            val world = (startPx - curPan) / curZoom
                            dragStartWorld = world
                            if (curTool == ExcaliTool.PAN) return@detectDragGestures
                            if (curTool == ExcaliTool.SELECT) {
                                val hit = findHitElement(curDoc.elements, world)
                                selectedId = hit?.id
                                if (hit != null) {
                                    undoStack.add(curDoc)
                                    if (undoStack.size > 40) undoStack.removeAt(0)
                                    redoStack.clear()
                                }
                                return@detectDragGestures
                            }
                            val newId = "el-${UUID.randomUUID().toString().take(8)}"
                            val seed = Random.nextInt(1, 999999)
                            draftElement = when (curTool) {
                                ExcaliTool.PEN -> ExcalidrawElement(
                                    id = newId, type = "freedraw", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW, roughness = curRough,
                                    opacity = 100, seed = seed, points = listOf(listOf(0.0, 0.0)),
                                )
                                ExcaliTool.HIGHLIGHTER -> ExcalidrawElement(
                                    id = newId, type = "freedraw", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW.coerceAtLeast(14.0),
                                    roughness = 0, opacity = 40, seed = seed, points = listOf(listOf(0.0, 0.0)),
                                )
                                ExcaliTool.RECT -> ExcalidrawElement(
                                    id = newId, type = "rectangle", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW, roughness = curRough, seed = seed,
                                )
                                ExcaliTool.ELLIPSE -> ExcalidrawElement(
                                    id = newId, type = "ellipse", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW, roughness = curRough, seed = seed,
                                )
                                ExcaliTool.DIAMOND -> ExcalidrawElement(
                                    id = newId, type = "diamond", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW, roughness = curRough, seed = seed,
                                )
                                ExcaliTool.ARROW -> ExcalidrawElement(
                                    id = newId, type = "arrow", x = world.x.toDouble(), y = world.y.toDouble(),
                                    strokeColor = curColor, strokeWidth = curStrokeW, roughness = curRough, seed = seed,
                                    points = listOf(listOf(0.0, 0.0), listOf(0.0, 0.0)),
                                )
                                else -> null
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (curTool == ExcaliTool.PAN) {
                                panOffset = curPan + dragAmount
                                return@detectDragGestures
                            }
                            if (curTool == ExcaliTool.SELECT) {
                                val selId = curSelectedId ?: return@detectDragGestures
                                val dx = dragAmount.x / curZoom
                                val dy = dragAmount.y / curZoom
                                val moved = curDoc.elements.map { el ->
                                    if (el.id == selId) el.copy(x = el.x + dx, y = el.y + dy) else el
                                }
                                curOnDocChange(curDoc.copy(elements = moved))
                                return@detectDragGestures
                            }
                            val world = (change.position - curPan) / curZoom
                            if (curTool == ExcaliTool.ERASER) {
                                findHitElement(curDoc.elements, world)?.let { hit ->
                                    commitDoc(curDoc.copy(elements = curDoc.elements.filterNot { it.id == hit.id }))
                                }
                                return@detectDragGestures
                            }
                            val start = dragStartWorld ?: return@detectDragGestures
                            val current = draftElement ?: return@detectDragGestures
                            draftElement = when (current.type) {
                                "freedraw" -> current.copy(
                                    points = current.points + listOf(listOf(world.x - current.x, world.y - current.y))
                                )
                                "arrow" -> current.copy(
                                    width = world.x - start.x.toDouble(),
                                    height = world.y - start.y.toDouble(),
                                    points = listOf(listOf(0.0, 0.0), listOf(world.x - start.x.toDouble(), world.y - start.y.toDouble())),
                                )
                                else -> current.copy(
                                    x = min(start.x, world.x).toDouble(),
                                    y = min(start.y, world.y).toDouble(),
                                    width = abs(world.x - start.x).toDouble(),
                                    height = abs(world.y - start.y).toDouble(),
                                )
                            }
                        },
                        onDragEnd = {
                            draftElement?.let { finalized ->
                                commitDoc(curDoc.copy(elements = curDoc.elements + finalized))
                                selectedId = finalized.id
                            }
                            draftElement = null
                            dragStartWorld = null
                        },
                    )
                },
        ) {
            // Subtle dot grid
            val step = 24f * zoom
            if (step >= 10f) {
                val dotColor = if (isDark) Color(0xFF26262E) else Color(0xFFE2E8F0)
                var gx = panOffset.x % step
                while (gx < size.width) {
                    var gy = panOffset.y % step
                    while (gy < size.height) {
                        drawCircle(dotColor, radius = 1f, center = Offset(gx, gy))
                        gy += step
                    }
                    gx += step
                }
            }

            withTransform({
                translate(panOffset.x, panOffset.y)
                scale(zoom, zoom, pivot = Offset.Zero)
            }) {
                // Render PDF pages underneath annotations
                document.renakoPdfPages.forEach { page ->
                    val tl = Offset(page.x.toFloat(), page.y.toFloat())
                    val sz = Size(page.width.toFloat(), page.height.toFloat())
                    drawRect(Color(0x18000000), topLeft = tl + Offset(4f, 6f), size = sz)
                    drawRect(Color.White, topLeft = tl, size = sz)
                    val bmp = renderedPdfCache["${page.pdfBlobSha256}:${page.pageIndex}"]
                    if (bmp != null) {
                        drawImage(
                            image = bmp,
                            dstOffset = IntOffset(page.x.toInt(), page.y.toInt()),
                            dstSize = IntSize(page.width.toInt(), page.height.toInt()),
                        )
                    } else {
                        drawText(
                            textMeasurer = textMeasurer,
                            text = "PDF: ${page.fileName} (${page.pageIndex + 1}/${page.totalPages})",
                            topLeft = tl + Offset(20f, 20f),
                            style = TextStyle(color = Color(0xFF64748B), fontSize = 14.sp),
                        )
                    }
                    drawRect(Color(0xFFCBD5E1), topLeft = tl, size = sz, style = Stroke(width = 1.2f))
                }

                // Render Excalidraw elements with Rough.js-style wobble
                val all = buildList {
                    addAll(document.elements.filterNot { it.isDeleted })
                    draftElement?.let { add(it) }
                }
                all.forEach { el ->
                    drawExcalidrawElement(el, textMeasurer)
                    if (el.id == selectedId) {
                        val pad = 6f
                        val bx = el.x.toFloat() - pad
                        val by = el.y.toFloat() - pad
                        val bw = maxOf(el.width.toFloat(), 32f) + pad * 2
                        val bh = maxOf(el.height.toFloat(), 24f) + pad * 2
                        drawRect(
                            color = accent,
                            topLeft = Offset(bx, by),
                            size = Size(bw, bh),
                            style = Stroke(width = 1.5f / zoom, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))),
                        )
                    }
                }
            }
        }

        // 2. Draggable Top-Center Tool Palette
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(toolBarOffset.x.roundToInt(), toolBarOffset.y.roundToInt()) }
                .padding(top = 14.dp)
                .shadow(6.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(panelBg)
                .border(1.dp, panelBorder, RoundedCornerShape(10.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        toolBarOffset = clampToolBar(toolBarOffset + dragAmount)
                    }
                }
                .padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelDragGrip(
                tint = fg.copy(alpha = 0.45f),
                onDrag = { d -> toolBarOffset = clampToolBar(toolBarOffset + d) },
                onReset = { toolBarOffset = Offset.Zero },
            )
            ExcaliTool.entries.forEach { tool ->
                val active = activeTool == tool
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (active) accent.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable {
                            activeTool = tool
                            if (tool == ExcaliTool.HIGHLIGHTER) {
                                activeColorHex = "#f08c00"
                                strokeWidth = 14.0
                            } else if (tool == ExcaliTool.PEN && strokeWidth > 8.0) {
                                strokeWidth = 2.5
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MochiLucideIcon(
                        name = tool.icon,
                        size = 16.dp,
                        tint = if (active) accent else fg,
                    )
                }
            }
        }

        // 3. Draggable Top-Right PDF & Excalidraw File Actions
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(fileBarOffset.x.roundToInt(), fileBarOffset.y.roundToInt()) }
                .padding(top = 14.dp, end = 14.dp)
                .shadow(4.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(panelBg)
                .border(1.dp, panelBorder, RoundedCornerShape(10.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        fileBarOffset = clampFileBar(fileBarOffset + dragAmount)
                    }
                }
                .padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelDragGrip(
                tint = fg.copy(alpha = 0.45f),
                onDrag = { d -> fileBarOffset = clampFileBar(fileBarOffset + d) },
                onReset = { fileBarOffset = Offset.Zero },
            )
            CanvasPillButton("插入 PDF", accent, palette.onPrimary, onInsertPdf)
            CanvasPillButton("导入", panelBg, fg, onImportExcalidraw)
            CanvasPillButton("导出", panelBg, fg, onExportExcalidraw)
        }

        // 4. Draggable Left Minimal Style Inspector (Color, Stroke, Roughness)
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset { IntOffset(styleBarOffset.x.roundToInt(), styleBarOffset.y.roundToInt()) }
                .padding(start = 14.dp)
                .shadow(4.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(panelBg)
                .border(1.dp, panelBorder, RoundedCornerShape(10.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        styleBarOffset = clampStyleBar(styleBarOffset + dragAmount)
                    }
                }
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PanelDragGrip(
                    tint = fg.copy(alpha = 0.45f),
                    onDrag = { d -> styleBarOffset = clampStyleBar(styleBarOffset + d) },
                    onReset = { styleBarOffset = Offset.Zero },
                )
                BasicText("样式", style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = fg.copy(alpha = 0.7f)))
            }
            BasicText("颜色", style = TextStyle(fontSize = 11.sp, color = fg.copy(alpha = 0.65f)))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                excaliPalette.chunked(2).forEach { rowColors ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowColors.forEach { hex ->
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(parseHexColor(hex))
                                    .border(
                                        width = if (activeColorHex == hex) 2.dp else 1.dp,
                                        color = if (activeColorHex == hex) accent else panelBorder,
                                        shape = RoundedCornerShape(5.dp),
                                    )
                                    .clickable {
                                        activeColorHex = hex
                                        val selId = selectedId
                                        if (selId != null) {
                                            commitDoc(document.copy(elements = document.elements.map { el ->
                                                if (el.id == selId) el.copy(strokeColor = hex) else el
                                            }))
                                        }
                                    },
                            )
                        }
                    }
                }
            }
            BasicText("线宽", style = TextStyle(fontSize = 11.sp, color = fg.copy(alpha = 0.65f)))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(1.5 to "细", 3.0 to "中", 6.0 to "粗").forEach { (w, lbl) ->
                    CanvasPillButton(lbl, if (abs(strokeWidth - w) < 0.8) accent.copy(0.16f) else Color.Transparent, fg) {
                        strokeWidth = w
                    }
                }
            }
            BasicText("手绘感", style = TextStyle(fontSize = 11.sp, color = fg.copy(alpha = 0.65f)))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0 to "平滑", 1 to "手绘").forEach { (r, lbl) ->
                    CanvasPillButton(lbl, if (roughness == r) accent.copy(0.16f) else Color.Transparent, fg) {
                        roughness = r
                    }
                }
            }
        }

        // 5. Draggable Bottom-Left Zoom & Undo/Redo Bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset { IntOffset(zoomBarOffset.x.roundToInt(), zoomBarOffset.y.roundToInt()) }
                .padding(14.dp)
                .shadow(4.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(panelBg)
                .border(1.dp, panelBorder, RoundedCornerShape(10.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        zoomBarOffset = clampZoomBar(zoomBarOffset + dragAmount)
                    }
                }
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelDragGrip(
                tint = fg.copy(alpha = 0.45f),
                onDrag = { d -> zoomBarOffset = clampZoomBar(zoomBarOffset + d) },
                onReset = { zoomBarOffset = Offset.Zero },
            )
            CanvasPillButton("-", Color.Transparent, fg) { zoom = (zoom / 1.15f).coerceAtLeast(0.25f) }
            CanvasPillButton("${(zoom * 100).toInt()}%", Color.Transparent, fg) { zoom = 1f; panOffset = Offset.Zero }
            CanvasPillButton("+", Color.Transparent, fg) { zoom = (zoom * 1.15f).coerceAtMost(4f) }
            Spacer(Modifier.width(6.dp))
            CanvasPillButton("撤销", Color.Transparent, if (undoStack.isNotEmpty()) fg else fg.copy(alpha = 0.35f)) {
                if (undoStack.isNotEmpty()) {
                    redoStack.add(document)
                    onDocumentChange(undoStack.removeAt(undoStack.lastIndex))
                }
            }
            CanvasPillButton("重做", Color.Transparent, if (redoStack.isNotEmpty()) fg else fg.copy(alpha = 0.35f)) {
                if (redoStack.isNotEmpty()) {
                    undoStack.add(document)
                    onDocumentChange(redoStack.removeAt(redoStack.lastIndex))
                }
            }
            if (selectedId != null) {
                val selEl = document.elements.firstOrNull { it.id == selectedId }
                if (selEl != null && selEl.type == "text") {
                    CanvasPillButton("编辑文字", accent.copy(alpha = 0.14f), accent) {
                        openTextEditorFor(selEl)
                    }
                }
                CanvasPillButton("删除选中", Color(0x20E03131), Color(0xFFE03131)) {
                    val target = selectedId
                    selectedId = null
                    commitDoc(document.copy(elements = document.elements.filterNot { it.id == target }))
                }
            }
        }
    }

    MochiDialog(
        visible = pendingTextWorldPos != null,
        onDismissRequest = {
            pendingTextWorldPos = null
            editingTextElementId = null
        },
        title = if (editingTextElementId != null) "编辑文字批注" else "添加文字批注",
        actions = persistentListOf(
            MochiDialogAction(
                label = "取消",
                role = MochiDialogActionRole.Cancel,
                onClick = {
                    pendingTextWorldPos = null
                    editingTextElementId = null
                },
            ),
            MochiDialogAction(
                label = if (editingTextElementId != null) "保存" else "添加",
                role = MochiDialogActionRole.Primary,
                onClick = {
                    val pos = pendingTextWorldPos
                    val editId = editingTextElementId
                    if (pos != null && textDraft.isNotBlank()) {
                        val measured = textMeasurer.measure(textDraft, TextStyle(fontSize = textFontSize.sp))
                        val w = maxOf(measured.size.width.toDouble() + 12.0, 48.0)
                        val h = maxOf(measured.size.height.toDouble() + 8.0, textFontSize + 10.0)
                        if (editId != null) {
                            commitDoc(
                                document.copy(
                                    elements = document.elements.map { el ->
                                        if (el.id == editId) {
                                            el.copy(text = textDraft, fontSize = textFontSize, width = w, height = h, strokeColor = activeColorHex)
                                        } else el
                                    }
                                )
                            )
                        } else {
                            val el = ExcalidrawElement(
                                id = "txt-${UUID.randomUUID().toString().take(8)}",
                                type = "text",
                                x = pos.x.toDouble(),
                                y = pos.y.toDouble(),
                                width = w,
                                height = h,
                                strokeColor = activeColorHex,
                                text = textDraft,
                                fontSize = textFontSize,
                            )
                            commitDoc(document.copy(elements = document.elements + el))
                            selectedId = el.id
                        }
                    }
                    pendingTextWorldPos = null
                    editingTextElementId = null
                },
            ),
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MochiDialogTextField(
                value = textDraft,
                onValueChange = { textDraft = it },
                placeholder = "输入画板或 PDF 批注文字…",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("字号", style = TextStyle(fontSize = 12.sp, color = fg.copy(alpha = 0.7f)))
                listOf(14.0 to "小", 18.0 to "中", 24.0 to "大", 32.0 to "特大").forEach { (sz, lbl) ->
                    CanvasPillButton(lbl, if (abs(textFontSize - sz) < 0.5) accent.copy(0.18f) else Color.Transparent, fg) {
                        textFontSize = sz
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelDragGrip(
    tint: Color,
    onDrag: (Offset) -> Unit,
    onReset: () -> Unit,
) {
    val curDrag by rememberUpdatedState(onDrag)
    val curReset by rememberUpdatedState(onReset)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { curReset() })
            }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    curDrag(dragAmount)
                }
            }
            .padding(horizontal = 3.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        MochiLucideIcon(name = "grip-vertical", size = 14.dp, tint = tint)
    }
}

@Composable
private fun CanvasPillButton(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        BasicText(label, style = TextStyle(fontSize = 12.sp, color = fg, fontWeight = FontWeight.Medium))
    }
}

private fun DrawScope.drawExcalidrawElement(
    el: ExcalidrawElement,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
) {
    val alpha = (el.opacity.coerceIn(0, 100) / 100f)
    val strokeColor = parseHexColor(el.strokeColor).copy(alpha = alpha)
    val bgColor = if (el.backgroundColor == "transparent") null else parseHexColor(el.backgroundColor).copy(alpha = alpha)
    val sw = el.strokeWidth.toFloat().coerceAtLeast(1f)
    val jitter = if (el.roughness > 0) 2.2f * el.roughness else 0f
    val rng = Random(el.seed)

    fun j(): Float = if (jitter == 0f) 0f else (rng.nextFloat() - 0.5f) * jitter

    when (el.type) {
        "rectangle" -> {
            val x = el.x.toFloat(); val y = el.y.toFloat()
            val w = el.width.toFloat(); val h = el.height.toFloat()
            bgColor?.let { drawRect(it, topLeft = Offset(x, y), size = Size(w, h)) }
            if (jitter == 0f) {
                drawRect(strokeColor, topLeft = Offset(x, y), size = Size(w, h), style = Stroke(sw))
            } else {
                repeat(2) {
                    val path = Path().apply {
                        moveTo(x + j(), y + j())
                        lineTo(x + w + j(), y + j())
                        lineTo(x + w + j(), y + h + j())
                        lineTo(x + j(), y + h + j())
                        close()
                    }
                    drawPath(path, strokeColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
        "ellipse" -> {
            val tl = Offset(el.x.toFloat(), el.y.toFloat())
            val sz = Size(el.width.toFloat(), el.height.toFloat())
            bgColor?.let { drawOval(it, topLeft = tl, size = sz) }
            if (jitter == 0f) {
                drawOval(strokeColor, topLeft = tl, size = sz, style = Stroke(sw))
            } else {
                repeat(2) {
                    drawOval(
                        strokeColor,
                        topLeft = Offset(tl.x + j(), tl.y + j()),
                        size = Size((sz.width + j()).coerceAtLeast(1f), (sz.height + j()).coerceAtLeast(1f)),
                        style = Stroke(sw),
                    )
                }
            }
        }
        "diamond" -> {
            val cx = el.x.toFloat() + el.width.toFloat() / 2f
            val cy = el.y.toFloat() + el.height.toFloat() / 2f
            val path = Path().apply {
                moveTo(cx + j(), el.y.toFloat() + j())
                lineTo(el.x.toFloat() + el.width.toFloat() + j(), cy + j())
                lineTo(cx + j(), el.y.toFloat() + el.height.toFloat() + j())
                lineTo(el.x.toFloat() + j(), cy + j())
                close()
            }
            bgColor?.let { drawPath(path, it) }
            drawPath(path, strokeColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        "freedraw", "line" -> {
            if (el.points.size >= 2) {
                val path = Path().apply {
                    val first = el.points.first()
                    moveTo((el.x + first[0]).toFloat(), (el.y + first[1]).toFloat())
                    for (pt in el.points.drop(1)) {
                        lineTo((el.x + pt[0]).toFloat(), (el.y + pt[1]).toFloat())
                    }
                }
                drawPath(path, strokeColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        "arrow" -> {
            if (el.points.size >= 2) {
                val p0 = el.points.first()
                val p1 = el.points.last()
                val start = Offset((el.x + p0[0]).toFloat(), (el.y + p0[1]).toFloat())
                val end = Offset((el.x + p1[0]).toFloat(), (el.y + p1[1]).toFloat())
                drawLine(strokeColor, start, end, strokeWidth = sw, cap = StrokeCap.Round)
                val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
                val headLen = 14.0
                val left = Offset((end.x - headLen * cos(angle - PI / 6)).toFloat(), (end.y - headLen * sin(angle - PI / 6)).toFloat())
                val right = Offset((end.x - headLen * cos(angle + PI / 6)).toFloat(), (end.y - headLen * sin(angle + PI / 6)).toFloat())
                drawLine(strokeColor, end, left, strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(strokeColor, end, right, strokeWidth = sw, cap = StrokeCap.Round)
            }
        }
        "text" -> {
            val content = el.text.orEmpty()
            if (content.isNotEmpty()) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = content,
                    topLeft = Offset(el.x.toFloat(), el.y.toFloat()),
                    style = TextStyle(color = strokeColor, fontSize = (el.fontSize ?: 18.0).sp),
                )
            }
        }
    }
}

private fun findHitElement(elements: List<ExcalidrawElement>, world: Offset): ExcalidrawElement? {
    return elements.lastOrNull { el ->
        if (el.isDeleted) return@lastOrNull false
        val margin = 14.0
        val (minX, maxX, minY, maxY) = if (el.points.isNotEmpty()) {
            var x0 = el.x; var x1 = el.x; var y0 = el.y; var y1 = el.y
            for (pt in el.points) {
                if (pt.size >= 2) {
                    val px = el.x + pt[0]
                    val py = el.y + pt[1]
                    if (px < x0) x0 = px
                    if (px > x1) x1 = px
                    if (py < y0) y0 = py
                    if (py > y1) y1 = py
                }
            }
            listOf(x0 - margin, x1 + margin, y0 - margin, y1 + margin)
        } else {
            listOf(
                el.x - margin,
                el.x + maxOf(el.width, 40.0) + margin,
                el.y - margin,
                el.y + maxOf(el.height, 28.0) + margin,
            )
        }
        world.x in minX..maxX && world.y in minY..maxY
    }
}

private fun parseHexColor(hex: String): Color {
    val clean = hex.removePrefix("#")
    val value = clean.toLongOrNull(16) ?: return Color(0xFF1E1E1E)
    return when (clean.length) {
        6 -> Color((0xFF000000L or value).toInt())
        8 -> Color(value.toInt())
        else -> Color(0xFF1E1E1E)
    }
}
