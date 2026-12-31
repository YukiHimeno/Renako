package renako.ui.editor.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import renako.core.grid.CellCoord
import renako.core.grid.CellStyle
import renako.core.grid.CellValue
import renako.core.grid.FormulaEngine
import renako.core.grid.GridAutoFill
import renako.core.grid.GridDataSource
import renako.core.grid.GridDataSourceKind
import renako.core.grid.GridDocument
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.MochiTooltip
import ui.feice.mochi.chart.MochiBarChart
import ui.feice.mochi.chart.MochiChartPoint
import ui.feice.mochi.chart.MochiLineChart
import ui.feice.mochi.chart.MochiSectorChart
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.theme.MochiTheme

private val FormulaRefPalette = listOf(
    Color(0xFF2563EB), // Blue
    Color(0xFF0D9488), // Teal
    Color(0xFFD97706), // Amber
    Color(0xFF9333EA), // Purple
    Color(0xFFE11D48), // Rose
    Color(0xFF16A34A), // Green
)

/**
 * 算表 (Grid) — Inspired by storytold/gridcraft.
 *
 * Features:
 * - Data Sources (CSV file import + live HTTP JSON/CSV URL sources with one-click refresh)
 * - Formula Reference Precedent Highlighting (highlights referenced cells & ranges directly on the grid + trace bar)
 * - Click-to-insert cell reference while typing a formula (`=SUM(` + click cell)
 * - Virtualized vertical rows via LazyColumn + keyboard navigation
 */
@Composable
fun GridEditor(
    noteId: String,
    document: GridDocument,
    onCellChange: (address: String, rawValue: String) -> Unit,
    onUpdateDocument: (GridDocument) -> Unit = {},
    onResize: (rows: Int, cols: Int) -> Unit,
    onImportCsv: () -> Unit,
    onAddUrlDataSource: (name: String, url: String) -> Unit,
    onRefreshDataSource: (GridDataSource) -> Unit,
    onRemoveDataSource: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val bg = palette.surfaceContainerLowest
    val headerBg = palette.surfaceContainerLow
    val fg = palette.onSurface
    val fgMuted = palette.onSurfaceVariant
    val accent = palette.primary
    val gridLine = palette.outlineVariant.copy(alpha = 0.6f)

    var selectedRow by remember(noteId) { mutableStateOf(0) }
    var selectedCol by remember(noteId) { mutableStateOf(0) }
    var selEndRow by remember(noteId) { mutableStateOf(0) }
    var selEndCol by remember(noteId) { mutableStateOf(0) }
    val minSelRow = minOf(selectedRow, selEndRow)
    val maxSelRow = maxOf(selectedRow, selEndRow)
    val minSelCol = minOf(selectedCol, selEndCol)
    val maxSelCol = maxOf(selectedCol, selEndCol)
    val isMultiSelection = minSelRow != maxSelRow || minSelCol != maxSelCol

    val selectedAddress = CellCoord.toAddress(selectedRow, selectedCol)
    val selectionLabel = if (isMultiSelection) {
        "${CellCoord.toAddress(minSelRow, minSelCol)}:${CellCoord.toAddress(maxSelRow, maxSelCol)}"
    } else selectedAddress

    val formulaFocus = remember { FocusRequester() }
    var showDataSourceDialog by remember(noteId) { mutableStateOf(false) }
    var showChartDialog by remember(noteId) { mutableStateOf(false) }

    var formulaInput by remember(noteId) { mutableStateOf(document.cells[selectedAddress].orEmpty()) }
    LaunchedEffect(noteId, selectedAddress, document.cells) {
        formulaInput = document.cells[selectedAddress].orEmpty()
    }

    val evaluated = remember(document.cells) {
        FormulaEngine(document.cells).evaluateAll()
    }

    // Parse formula precedents for live colored grid highlighting & formula source trace bar
    val precedents = remember(formulaInput) {
        FormulaEngine.extractPrecedents(formulaInput)
    }
    val cellHighlightColorMap = remember(precedents) {
        val map = mutableMapOf<String, Color>()
        precedents.forEach { ref ->
            val col = FormulaRefPalette[ref.colorIndex % FormulaRefPalette.size]
            ref.cells.forEach { addr -> map.putIfAbsent(addr, col) }
        }
        map
    }

    val hScroll = rememberScrollState()
    val lazyListState = rememberLazyListState()
    val density = LocalDensity.current
    val curFormulaInput by rememberUpdatedState(formulaInput)
    val curSelectedAddress by rememberUpdatedState(selectedAddress)
    val curDoc by rememberUpdatedState(document)

    // Undo / Redo stacks
    val undoStack = remember(noteId) { mutableStateListOf<GridDocument>() }
    val redoStack = remember(noteId) { mutableStateListOf<GridDocument>() }
    fun commitGridDoc(next: GridDocument) {
        undoStack.add(curDoc)
        if (undoStack.size > 40) undoStack.removeAt(0)
        redoStack.clear()
        onUpdateDocument(next)
    }

    fun colWidthDp(col: Int): Float = (document.columnWidths[col] ?: 120f).coerceIn(56f, 360f)

    fun selectSingle(r: Int, c: Int) {
        val rr = r.coerceIn(0, document.rowCount - 1)
        val cc = c.coerceIn(0, document.colCount - 1)
        selectedRow = rr
        selectedCol = cc
        selEndRow = rr
        selEndCol = cc
    }

    fun applyStyleToSelection(transform: (CellStyle) -> CellStyle) {
        val nextStyles = curDoc.cellStyles.toMutableMap()
        for (r in minSelRow..maxSelRow) {
            for (c in minSelCol..maxSelCol) {
                val addr = CellCoord.toAddress(r, c)
                nextStyles[addr] = transform(nextStyles[addr] ?: CellStyle())
            }
        }
        commitGridDoc(curDoc.copy(cellStyles = nextStyles))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val mod = ev.isCtrlPressed || ev.isMetaPressed
                if (mod) {
                    when (ev.key) {
                        Key.C -> {
                            val tsv = (minSelRow..maxSelRow).joinToString("\n") { r ->
                                (minSelCol..maxSelCol).joinToString("\t") { c ->
                                    val addr = CellCoord.toAddress(r, c)
                                    evaluated[addr]?.displayString() ?: document.cells[addr].orEmpty()
                                }
                            }
                            PlatformBridge.copyTextToClipboard(tsv)
                            return@onPreviewKeyEvent true
                        }
                        Key.V -> {
                            val raw = PlatformBridge.readTextFromClipboard() ?: return@onPreviewKeyEvent false
                            val lines = raw.replace("\r\n", "\n").trimEnd('\n').split("\n")
                            if (lines.size == 1 && !lines[0].contains('\t')) return@onPreviewKeyEvent false
                            val nextCells = curDoc.cells.toMutableMap()
                            var maxR = selectedRow
                            var maxC = selectedCol
                            lines.forEachIndexed { rOff, line ->
                                line.split("\t").forEachIndexed { cOff, cellText ->
                                    val rr = selectedRow + rOff
                                    val cc = selectedCol + cOff
                                    if (rr < curDoc.rowCount && cc < curDoc.colCount) {
                                        val addr = CellCoord.toAddress(rr, cc)
                                        if (cellText.isEmpty()) nextCells.remove(addr) else nextCells[addr] = cellText
                                        if (rr > maxR) maxR = rr
                                        if (cc > maxC) maxC = cc
                                    }
                                }
                            }
                            commitGridDoc(curDoc.copy(cells = nextCells))
                            selEndRow = maxR; selEndCol = maxC
                            return@onPreviewKeyEvent true
                        }
                        Key.Z -> {
                            if (undoStack.isNotEmpty()) {
                                redoStack.add(curDoc)
                                onUpdateDocument(undoStack.removeAt(undoStack.lastIndex))
                            }
                            return@onPreviewKeyEvent true
                        }
                        Key.Y -> {
                            if (redoStack.isNotEmpty()) {
                                undoStack.add(curDoc)
                                onUpdateDocument(redoStack.removeAt(redoStack.lastIndex))
                            }
                            return@onPreviewKeyEvent true
                        }
                        else -> Unit
                    }
                }
                when (ev.key) {
                    Key.DirectionDown, Key.Enter -> {
                        if (ev.isShiftPressed && ev.key == Key.DirectionDown) {
                            selEndRow = (selEndRow + 1).coerceAtMost(document.rowCount - 1)
                        } else {
                            selectSingle(selectedRow + 1, selectedCol)
                        }
                        true
                    }
                    Key.DirectionUp -> {
                        if (ev.isShiftPressed) {
                            selEndRow = (selEndRow - 1).coerceAtLeast(0)
                        } else {
                            selectSingle(selectedRow - 1, selectedCol)
                        }
                        true
                    }
                    Key.DirectionRight if ev.isShiftPressed -> {
                        selEndCol = (selEndCol + 1).coerceAtMost(document.colCount - 1)
                        true
                    }
                    Key.DirectionLeft if ev.isShiftPressed -> {
                        selEndCol = (selEndCol - 1).coerceAtLeast(0)
                        true
                    }
                    Key.Tab -> {
                        selectSingle(selectedRow, selectedCol + 1)
                        true
                    }
                    Key.Delete -> {
                        val nextCells = curDoc.cells.toMutableMap()
                        for (r in minSelRow..maxSelRow) {
                            for (c in minSelCol..maxSelCol) {
                                nextCells.remove(CellCoord.toAddress(r, c))
                            }
                        }
                        commitGridDoc(curDoc.copy(cells = nextCells))
                        formulaInput = ""
                        true
                    }
                    else -> false
                }
            },
    ) {
        // 1. GridCraft-style Formula & Data Source Toolbar (Mochi components)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(min = 60.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.surfaceContainerHigh)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = selectionLabel,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = fg),
                )
            }

            BasicText("fx", style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(bg)
                    .border(1.dp, gridLine, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                BasicTextField(
                    value = formulaInput,
                    onValueChange = { next ->
                        formulaInput = next
                        onCellChange(selectedAddress, next)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = fg),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth().focusRequester(formulaFocus),
                )
            }

            MochiButton(onClick = { showChartDialog = true }, style = MochiButtonStyle.Tonal) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MochiLucideIcon(name = "bar-chart-2", size = 13.dp, tint = palette.onSecondaryContainer)
                    BasicText("图表", style = textStyles.labelMedium.copy(color = palette.onSecondaryContainer))
                }
            }
            MochiButton(onClick = { showDataSourceDialog = true }, style = MochiButtonStyle.Tonal) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MochiLucideIcon(name = "database", size = 13.dp, tint = palette.onSecondaryContainer)
                    BasicText("数据源", style = textStyles.labelMedium.copy(color = palette.onSecondaryContainer))
                }
            }
            MochiTooltip("+10 行") {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.dp, gridLine, RoundedCornerShape(6.dp))
                        .clickable { onResize(document.rowCount + 10, document.colCount) },
                    contentAlignment = Alignment.Center,
                ) {
                    MochiLucideIcon(name = "list-plus", size = 14.dp, tint = fgMuted, contentDescription = "+10 行")
                }
            }
            MochiTooltip("+2 列") {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.dp, gridLine, RoundedCornerShape(6.dp))
                        .clickable { onResize(document.rowCount, document.colCount + 2) },
                    contentAlignment = Alignment.Center,
                ) {
                    MochiLucideIcon(name = "columns-2", size = 14.dp, tint = fgMuted, contentDescription = "+2 列")
                }
            }
        }

        // 1b. Compact Cell Formatting & Undo/Redo Strip
        val anchorStyle = document.cellStyles[selectedAddress] ?: CellStyle()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(enabled = undoStack.isNotEmpty()) {
                        redoStack.add(curDoc)
                        onUpdateDocument(undoStack.removeAt(undoStack.lastIndex))
                    }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            ) {
                BasicText("撤销", style = TextStyle(fontSize = 11.sp, color = if (undoStack.isNotEmpty()) fg else fgMuted.copy(0.4f)))
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(enabled = redoStack.isNotEmpty()) {
                        undoStack.add(curDoc)
                        onUpdateDocument(redoStack.removeAt(redoStack.lastIndex))
                    }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            ) {
                BasicText("重做", style = TextStyle(fontSize = 11.sp, color = if (redoStack.isNotEmpty()) fg else fgMuted.copy(0.4f)))
            }
            Box(Modifier.width(1.dp).height(14.dp).background(gridLine))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (anchorStyle.bold) accent.copy(0.16f) else Color.Transparent)
                    .clickable { applyStyleToSelection { it.copy(bold = !anchorStyle.bold) } }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                BasicText("B", style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (anchorStyle.bold) accent else fg))
            }
            listOf("LEFT" to "左", "CENTER" to "中", "RIGHT" to "右").forEach { (al, lbl) ->
                val active = anchorStyle.align == al
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (active) accent.copy(0.16f) else Color.Transparent)
                        .clickable { applyStyleToSelection { it.copy(align = if (active) "AUTO" else al) } }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    BasicText(lbl, style = TextStyle(fontSize = 11.sp, color = if (active) accent else fgMuted))
                }
            }
            Box(Modifier.width(1.dp).height(14.dp).background(gridLine))
            listOf<String?>(null, "#FEF3C7", "#DCFCE7", "#DBEAFE", "#FCE7F3").forEach { hex ->
                val swatch = if (hex == null) bg else Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt())
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(swatch)
                        .border(if (anchorStyle.bgHex == hex) 1.5.dp else 0.8.dp, if (anchorStyle.bgHex == hex) accent else gridLine, RoundedCornerShape(4.dp))
                        .clickable { applyStyleToSelection { it.copy(bgHex = hex) } },
                )
            }
        }

        // 2. Formula Precedent Source Trace Bar (shows colored data origins for active formula!)
        if (precedents.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceContainerLow)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiLucideIcon(name = "git-merge", size = 13.dp, tint = accent)
                BasicText("公式数据来源：", style = textStyles.labelSmall.copy(color = fgMuted))
                precedents.forEach { ref ->
                    val col = FormulaRefPalette[ref.colorIndex % FormulaRefPalette.size]
                    val previewVal = if (ref.cells.size == 1) {
                        val v = evaluated[ref.cells.first()]?.displayString().orEmpty().ifEmpty { "空" }
                        "${ref.token} = $v"
                    } else {
                        "${ref.token} (${ref.cells.size} 格)"
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(col.copy(alpha = 0.12f))
                            .border(1.dp, col.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                            .clickable {
                                val first = CellCoord.parseAddress(ref.cells.first())
                                if (first != null) {
                                    selectedRow = first.first
                                    selectedCol = first.second
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(col))
                        BasicText(previewVal, style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = col, fontWeight = FontWeight.Medium))
                    }
                }
            }
        }

        // 3. Connected Data Sources Strip (GridCraft-style)
        if (document.dataSources.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceContainer)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText("已接入数据源：", style = textStyles.labelSmall.copy(color = fgMuted))
                document.dataSources.forEach { ds ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(bg)
                            .border(1.dp, gridLine, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MochiLucideIcon(
                            name = if (ds.kind == GridDataSourceKind.HTTP_URL) "globe" else "file-spreadsheet",
                            size = 12.dp,
                            tint = accent,
                        )
                        BasicText(ds.name, style = textStyles.labelSmall.copy(color = fg))
                        if (ds.kind == GridDataSourceKind.HTTP_URL) {
                            Box(Modifier.clickable { onRefreshDataSource(ds) }.padding(2.dp)) {
                                MochiLucideIcon(name = "refresh-cw", size = 11.dp, tint = accent)
                            }
                        }
                        Box(Modifier.clickable { onRemoveDataSource(ds.id) }.padding(2.dp)) {
                            MochiLucideIcon(name = "x", size = 11.dp, tint = fgMuted)
                        }
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))

        // 4. Sticky Column Header (click to select whole column!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .horizontalScroll(hScroll),
        ) {
            Box(
                modifier = Modifier
                    .width(44.dp)
                    .height(28.dp)
                    .border(0.5.dp, gridLine)
                    .clickable {
                        selectedRow = 0; selectedCol = 0
                        selEndRow = document.rowCount - 1; selEndCol = document.colCount - 1
                    },
                contentAlignment = Alignment.Center,
            ) {
                BasicText("", style = TextStyle(fontSize = 11.sp, color = fgMuted))
            }
            for (c in 0 until document.colCount) {
                val activeCol = c in minSelCol..maxSelCol
                val cw = colWidthDp(c)
                Box(
                    modifier = Modifier
                        .width(cw.dp)
                        .height(28.dp)
                        .background(if (activeCol) accent.copy(alpha = 0.14f) else headerBg)
                        .border(0.5.dp, gridLine)
                        .clickable {
                            selectedRow = 0; selectedCol = c
                            selEndRow = document.rowCount - 1; selEndCol = c
                        },
                ) {
                    BasicText(
                        text = CellCoord.colIndexToName(c),
                        modifier = Modifier.align(Alignment.Center),
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = if (activeCol) FontWeight.Bold else FontWeight.Medium,
                            color = if (activeCol) accent else fgMuted,
                        ),
                    )
                    // Column width drag handle on right border
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(7.dp)
                            .height(28.dp)
                            .pointerInput(noteId, c) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val deltaDp = dragAmount.x / density.density
                                    val curW = curDoc.columnWidths[c] ?: 120f
                                    val nextW = (curW + deltaDp).coerceIn(56f, 360f)
                                    onUpdateDocument(curDoc.copy(columnWidths = curDoc.columnWidths + (c to nextW)))
                                }
                            },
                    )
                }
            }
        }

        // 5. Virtualized Spreadsheet Rows with Drag Multi-Cell Range Selection (A1:C4)
        val rowHeaderPx = with(density) { 44.dp.toPx() }
        val cellHeightPx = with(density) { 30.dp.toPx() }
        val borderPx = with(density) { 2.dp.toPx() }
        val colLeftPx = remember(document.colCount, document.columnWidths, density) {
            FloatArray(document.colCount + 1).also { arr ->
                var acc = 0f
                for (c in 0 until document.colCount) {
                    arr[c] = acc
                    acc += with(density) { colWidthDp(c).dp.toPx() }
                }
                arr[document.colCount] = acc
            }
        }

        fun pointToCell(pos: Offset): Pair<Int, Int>? {
            val xInCells = pos.x + hScroll.value - rowHeaderPx
            if (xInCells < 0f) return null
            var col = document.colCount - 1
            for (c in 0 until document.colCount) {
                if (xInCells < colLeftPx[c + 1]) {
                    col = c
                    break
                }
            }
            val firstIdx = lazyListState.firstVisibleItemIndex
            val firstOff = lazyListState.firstVisibleItemScrollOffset
            val row = (firstIdx + ((pos.y + firstOff) / cellHeightPx).toInt()).coerceIn(0, document.rowCount - 1)
            return row to col
        }

        var dragFormulaPrefix by remember(noteId) { mutableStateOf<String?>(null) }
        var isFilling by remember(noteId) { mutableStateOf(false) }
        var fillTargetRow by remember(noteId) { mutableStateOf(0) }
        var fillTargetCol by remember(noteId) { mutableStateOf(0) }
        val curMinSelRow by rememberUpdatedState(minSelRow)
        val curMaxSelRow by rememberUpdatedState(maxSelRow)
        val curMinSelCol by rememberUpdatedState(minSelCol)
        val curMaxSelCol by rememberUpdatedState(maxSelCol)
        val curDocCells by rememberUpdatedState(document.cells)

        fun isNearFillHandle(pos: Offset): Boolean {
            val firstIdx = lazyListState.firstVisibleItemIndex
            val firstOff = lazyListState.firstVisibleItemScrollOffset
            val handleX = rowHeaderPx - hScroll.value + colLeftPx[(curMaxSelCol + 1).coerceAtMost(document.colCount)]
            val handleY = (curMaxSelRow - firstIdx + 1) * cellHeightPx - firstOff
            return kotlin.math.hypot(pos.x - handleX, pos.y - handleY) <= 18f
        }

        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(noteId, document.rowCount, document.colCount) {
                    detectDragGestures(
                        onDragStart = { startPos ->
                            if (isNearFillHandle(startPos)) {
                                isFilling = true
                                fillTargetRow = curMaxSelRow
                                fillTargetCol = curMaxSelCol
                                dragFormulaPrefix = null
                                return@detectDragGestures
                            }
                            isFilling = false
                            val cell = pointToCell(startPos) ?: return@detectDragGestures
                            val trimmed = curFormulaInput.trimEnd()
                            val expectingRef = trimmed.startsWith("=") &&
                                (trimmed.lastOrNull() in setOf('=', '(', ',', '+', '-', '*', '/', '^', ':'))
                            if (expectingRef) {
                                dragFormulaPrefix = curFormulaInput
                            } else {
                                dragFormulaPrefix = null
                            }
                            selectedRow = cell.first
                            selectedCol = cell.second
                            selEndRow = cell.first
                            selEndCol = cell.second
                        },
                        onDrag = { change, _ ->
                            val cell = pointToCell(change.position) ?: return@detectDragGestures
                            change.consume()
                            if (isFilling) {
                                fillTargetRow = cell.first
                                fillTargetCol = cell.second
                            } else {
                                selEndRow = cell.first
                                selEndCol = cell.second
                            }
                        },
                        onDragEnd = {
                            if (isFilling) {
                                isFilling = false
                                val sR0 = curMinSelRow; val sR1 = curMaxSelRow
                                val sC0 = curMinSelCol; val sC1 = curMaxSelCol
                                val dRow = kotlin.math.max(kotlin.math.max(0, fillTargetRow - sR1), kotlin.math.max(0, sR0 - fillTargetRow))
                                val dCol = kotlin.math.max(kotlin.math.max(0, fillTargetCol - sC1), kotlin.math.max(0, sC0 - fillTargetCol))
                                val (tR0, tR1, tC0, tC1) = if (dRow >= dCol) {
                                    listOf(minOf(sR0, fillTargetRow), maxOf(sR1, fillTargetRow), sC0, sC1)
                                } else {
                                    listOf(sR0, sR1, minOf(sC0, fillTargetCol), maxOf(sC1, fillTargetCol))
                                }
                                val filled = GridAutoFill.computeAutoFill(curDocCells, sR0, sR1, sC0, sC1, tR0, tR1, tC0, tC1)
                                filled.forEach { (addr, rawVal) -> onCellChange(addr, rawVal) }
                                selectedRow = tR0; selectedCol = tC0
                                selEndRow = tR1; selEndCol = tC1
                                return@detectDragGestures
                            }
                            val prefix = dragFormulaPrefix
                            dragFormulaPrefix = null
                            if (prefix != null) {
                                val r0 = minOf(selectedRow, selEndRow)
                                val r1 = maxOf(selectedRow, selEndRow)
                                val c0 = minOf(selectedCol, selEndCol)
                                val c1 = maxOf(selectedCol, selEndCol)
                                val token = if (r0 == r1 && c0 == c1) {
                                    CellCoord.toAddress(r0, c0)
                                } else {
                                    "${CellCoord.toAddress(r0, c0)}:${CellCoord.toAddress(r1, c1)}"
                                }
                                val next = prefix + token
                                formulaInput = next
                                onCellChange(curSelectedAddress, next)
                                formulaFocus.requestFocus()
                            }
                        },
                    )
                },
        ) {
            items(document.rowCount, key = { it }) { r ->
                Row(modifier = Modifier.horizontalScroll(hScroll)) {
                    val activeRow = r in minSelRow..maxSelRow
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(30.dp)
                            .background(if (activeRow) accent.copy(alpha = 0.14f) else headerBg)
                            .border(0.5.dp, gridLine)
                            .clickable {
                                selectedRow = r; selectedCol = 0
                                selEndRow = r; selEndCol = document.colCount - 1
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = (r + 1).toString(),
                            style = TextStyle(
                                fontSize = 11.sp,
                                fontWeight = if (activeRow) FontWeight.Bold else FontWeight.Normal,
                                color = if (activeRow) accent else fgMuted,
                            ),
                        )
                    }

                    for (c in 0 until document.colCount) {
                        val addr = CellCoord.toAddress(r, c)
                        val isAnchor = r == selectedRow && c == selectedCol
                        val inRange = r in minSelRow..maxSelRow && c in minSelCol..maxSelCol
                        val inFillPreview = isFilling && run {
                            val dR = kotlin.math.max(kotlin.math.max(0, fillTargetRow - maxSelRow), kotlin.math.max(0, minSelRow - fillTargetRow))
                            val dC = kotlin.math.max(kotlin.math.max(0, fillTargetCol - maxSelCol), kotlin.math.max(0, minSelCol - fillTargetCol))
                            if (dR >= dC) r in minOf(minSelRow, fillTargetRow)..maxOf(maxSelRow, fillTargetRow) && c in minSelCol..maxSelCol
                            else r in minSelRow..maxSelRow && c in minOf(minSelCol, fillTargetCol)..maxOf(maxSelCol, fillTargetCol)
                        } && !inRange
                        val isFillCorner = r == maxSelRow && c == maxSelCol
                        val refHighlight = cellHighlightColorMap[addr]
                        val cellVal = evaluated[addr] ?: CellValue.Empty
                        val isFormula = document.cells[addr]?.startsWith("=") == true
                        val isError = cellVal is CellValue.ErrorVal
                        val isNumber = cellVal is CellValue.NumberVal
                        val cStyle = document.cellStyles[addr]
                        val customBg = cStyle?.bgHex?.let { hex ->
                            runCatching { Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()).copy(alpha = if (palette.isDark) 0.25f else 0.72f) }.getOrNull()
                        }
                        val cellAlign = when (cStyle?.align) {
                            "LEFT" -> Alignment.CenterStart
                            "CENTER" -> Alignment.Center
                            "RIGHT" -> Alignment.CenterEnd
                            else -> if (isNumber) Alignment.CenterEnd else Alignment.CenterStart
                        }

                        Box(
                            modifier = Modifier
                                .width(colWidthDp(c).dp)
                                .height(30.dp)
                                .background(
                                    when {
                                        isAnchor -> accent.copy(alpha = 0.16f)
                                        inRange -> accent.copy(alpha = 0.10f)
                                        inFillPreview -> accent.copy(alpha = 0.07f)
                                        refHighlight != null -> refHighlight.copy(alpha = 0.14f)
                                        isError -> palette.errorContainer.copy(alpha = 0.45f)
                                        customBg != null -> customBg
                                        else -> bg
                                    }
                                )
                                .border(
                                    width = if (refHighlight != null && !inRange) 1.5.dp else 0.5.dp,
                                    color = if (refHighlight != null && !inRange) refHighlight else gridLine,
                                )
                                .drawBehind {
                                    if (inRange) {
                                        if (r == minSelRow) drawLine(accent, Offset(0f, borderPx / 2f), Offset(size.width, borderPx / 2f), borderPx)
                                        if (r == maxSelRow) drawLine(accent, Offset(0f, size.height - borderPx / 2f), Offset(size.width, size.height - borderPx / 2f), borderPx)
                                        if (c == minSelCol) drawLine(accent, Offset(borderPx / 2f, 0f), Offset(borderPx / 2f, size.height), borderPx)
                                        if (c == maxSelCol) drawLine(accent, Offset(size.width - borderPx / 2f, 0f), Offset(size.width - borderPx / 2f, size.height), borderPx)
                                    }
                                    if (inFillPreview) {
                                        drawRect(accent.copy(alpha = 0.55f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5f, 4f))))
                                    }
                                }
                                .clickable {
                                    val trimmed = formulaInput.trimEnd()
                                    val expectingRef = trimmed.startsWith("=") &&
                                        (trimmed.lastOrNull() in setOf('=', '(', ',', '+', '-', '*', '/', '^', ':'))
                                    if (expectingRef && addr != selectedAddress) {
                                        val next = formulaInput + addr
                                        formulaInput = next
                                        onCellChange(selectedAddress, next)
                                    } else {
                                        selectSingle(r, c)
                                    }
                                    formulaFocus.requestFocus()
                                },
                        ) {
                            BasicText(
                                text = cellVal.displayString(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(cellAlign)
                                    .padding(horizontal = 8.dp),
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = when {
                                        isError -> palette.error
                                        isFormula -> accent
                                        else -> fg
                                    },
                                    fontWeight = if (cStyle?.bold == true || r == 0 || isFormula) FontWeight.Bold else FontWeight.Normal,
                                ),
                            )
                            // Classic Excel Auto-Fill Handle at bottom-right of selected range
                            if (isFillCorner) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(8.dp)
                                        .background(accent)
                                        .border(1.dp, bg),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6. Bottom Summary Bar (live selected-range stats when multi-selecting!)
        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))
        val selectedRangeNumbers = remember(evaluated, minSelRow, maxSelRow, minSelCol, maxSelCol) {
            if (!isMultiSelection) emptyList()
            else buildList {
                for (r in minSelRow..maxSelRow) {
                    for (c in minSelCol..maxSelCol) {
                        evaluated[CellCoord.toAddress(r, c)]?.asDoubleOrNull()?.let(::add)
                    }
                }
            }
        }
        val selectedCellCount = (maxSelRow - minSelRow + 1) * (maxSelCol - minSelCol + 1)
        val numericVals = remember(evaluated) { evaluated.values.mapNotNull { it.asDoubleOrNull() } }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val leftSummary = if (isMultiSelection) {
                val stats = if (selectedRangeNumbers.isNotEmpty()) {
                    val sumStr = "%.2f".format(selectedRangeNumbers.sum()).trimEnd('0').trimEnd('.')
                    val avgStr = "%.2f".format(selectedRangeNumbers.average()).trimEnd('0').trimEnd('.')
                    "  求和 $sumStr  平均 $avgStr  数值 ${selectedRangeNumbers.size}"
                } else ""
                "已选 $selectionLabel ($selectedCellCount 格)$stats"
            } else {
                "单元格 ${document.cells.size}  数值 ${numericVals.size}" +
                    if (numericVals.isNotEmpty()) "  合计 ${"%.2f".format(numericVals.sum()).trimEnd('0').trimEnd('.')}" else ""
            }
            BasicText(
                text = leftSummary,
                style = TextStyle(fontSize = 11.sp, color = fgMuted),
            )
            Spacer(Modifier.weight(1f))
            BasicText(
                text = "数据源 ${document.dataSources.size}  支持拖拽多选与 25+ Excel 公式",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 11.sp, color = fgMuted),
            )
        }
    }

    // Add Data Source Mochi Dialog
    var dsName by remember(showDataSourceDialog) { mutableStateOf("") }
    var dsUrl by remember(showDataSourceDialog) { mutableStateOf("") }
    MochiDialog(
        visible = showDataSourceDialog,
        onDismissRequest = { showDataSourceDialog = false },
        title = "添加数据源",
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = { showDataSourceDialog = false }),
            MochiDialogAction(
                label = "从 URL 拉取",
                role = MochiDialogActionRole.Primary,
                onClick = {
                    if (dsUrl.isNotBlank()) {
                        onAddUrlDataSource(dsName, dsUrl)
                        showDataSourceDialog = false
                    }
                },
            ),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MochiButton(
                onClick = {
                    showDataSourceDialog = false
                    onImportCsv()
                },
                style = MochiButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BasicText("导入本地 CSV / TSV 文件", style = textStyles.labelMedium.copy(color = palette.onSecondaryContainer))
            }
            BasicText("或接入远程 JSON / CSV 数据接口：", style = textStyles.bodySmall.copy(color = fgMuted))
            MochiDialogTextField(
                value = dsName,
                onValueChange = { dsName = it },
                placeholder = "数据源名称（可选）",
                modifier = Modifier.fillMaxWidth(),
            )
            MochiDialogTextField(
                value = dsUrl,
                onValueChange = { dsUrl = it },
                placeholder = "https://...（返回 JSON 数组或 CSV）",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Native Mochi Animated Charts Dialog (Bar / Line / Sector from selected range or sheet)
    var chartKind by remember(showChartDialog) { mutableStateOf(0) }
    val chartPoints = remember(showChartDialog, evaluated, minSelRow, maxSelRow, minSelCol, maxSelCol, isMultiSelection) {
        if (!showChartDialog) persistentListOf()
        else {
            val pts = mutableListOf<MochiChartPoint>()
            val rStart = if (isMultiSelection) minSelRow else 0
            val rEnd = if (isMultiSelection) maxSelRow else (document.rowCount - 1).coerceAtMost(20)
            val cStart = if (isMultiSelection) minSelCol else 0
            val cEnd = if (isMultiSelection) maxSelCol else (document.colCount - 1).coerceAtMost(8)
            for (r in rStart..rEnd) {
                var label: String? = null
                var value: Float? = null
                for (c in cStart..cEnd) {
                    val v = evaluated[CellCoord.toAddress(r, c)] ?: continue
                    val num = v.asDoubleOrNull()
                    if (num != null) {
                        value = num.toFloat()
                    } else if (v !is CellValue.Empty && label == null) {
                        label = v.displayString()
                    }
                }
                if (value != null) {
                    val col = FormulaRefPalette[pts.size % FormulaRefPalette.size]
                    pts.add(MochiChartPoint(label = label ?: "第${r + 1}行", value = value, color = col))
                }
            }
            pts.take(12).toImmutableList()
        }
    }
    MochiDialog(
        visible = showChartDialog,
        onDismissRequest = { showChartDialog = false },
        title = "算表数据可视化（${if (isMultiSelection) selectionLabel else "当前表"}）",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Primary, onClick = { showChartDialog = false }),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MochiSegmentedControl(
                selectedIndex = chartKind,
                onSelect = { chartKind = it },
                items = persistentListOf("柱状图", "折线图", "扇形图"),
                modifier = Modifier.fillMaxWidth(),
            )
            if (chartPoints.isEmpty()) {
                BasicText("所选区域暂无可绘制的数值数据，请先选中包含数值的单元格区域。", style = textStyles.bodySmall.copy(color = fgMuted))
            } else {
                Box(modifier = Modifier.fillMaxWidth().height(240.dp)) {
                    when (chartKind) {
                        0 -> MochiBarChart(points = chartPoints, modifier = Modifier.fillMaxSize())
                        1 -> MochiLineChart(points = chartPoints, modifier = Modifier.fillMaxSize())
                        else -> MochiSectorChart(points = chartPoints, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
