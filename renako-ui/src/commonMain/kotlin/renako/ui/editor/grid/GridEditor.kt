package renako.ui.editor.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontStyle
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
import renako.core.grid.GridOperations
import renako.core.grid.NumberFormat
import renako.ui.components.EditorRightClickMenuHost
import renako.ui.platform.PlatformBridge
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiItem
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
 * 算表 (Grid) — Refactored on GridCraft (`storytold/gridcraft`) architecture:
 * - 55+ Excel/GridCraft functions (`VLOOKUP`, `XLOOKUP`, `INDEX/MATCH`, `SUMIF`, `IFERROR`, `$A$1`, `&`, `%`)
 * - Direct in-cell editing (double-click / F2 / Enter) + synchronized Formula Bar
 * - Multi-cell drag selection (`A1:C4`), Smart Auto-Fill Handle, TSV Copy/Paste, Undo/Redo
 * - Frozen Header Row, Numeric-Aware Column Sorting, AutoFilter, Number Formatting, Insert/Delete Rows & Cols
 * - Native Mochi Charts (`MochiBarChart`, `MochiLineChart`, `MochiSectorChart`) & CSV/HTTP Data Sources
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

    // Clamp selection safely if rows/cols shrink
    val safeSelRow = selectedRow.coerceIn(0, (document.rowCount - 1).coerceAtLeast(0))
    val safeSelCol = selectedCol.coerceIn(0, (document.colCount - 1).coerceAtLeast(0))
    val safeEndRow = selEndRow.coerceIn(0, (document.rowCount - 1).coerceAtLeast(0))
    val safeEndCol = selEndCol.coerceIn(0, (document.colCount - 1).coerceAtLeast(0))

    val minSelRow = minOf(safeSelRow, safeEndRow)
    val maxSelRow = maxOf(safeSelRow, safeEndRow)
    val minSelCol = minOf(safeSelCol, safeEndCol)
    val maxSelCol = maxOf(safeSelCol, safeEndCol)
    val isMultiSelection = minSelRow != maxSelRow || minSelCol != maxSelCol

    val selectedAddress = CellCoord.toAddress(safeSelRow, safeSelCol)
    val selectionLabel = if (isMultiSelection) {
        "${CellCoord.toAddress(minSelRow, minSelCol)}:${CellCoord.toAddress(maxSelRow, maxSelCol)}"
    } else selectedAddress

    // Direct in-cell editing state
    var editingAddress by remember(noteId) { mutableStateOf<String?>(null) }
    var editDraft by remember(noteId) { mutableStateOf("") }
    var showFilterBar by remember(noteId) { mutableStateOf(false) }
    var filterQuery by remember(noteId) { mutableStateOf("") }

    val inlineFocus = remember { FocusRequester() }
    val formulaFocus = remember { FocusRequester() }
    var showDataSourceDialog by remember(noteId) { mutableStateOf(false) }
    var showChartDialog by remember(noteId) { mutableStateOf(false) }

    var formulaInput by remember(noteId) { mutableStateOf(document.cells[selectedAddress].orEmpty()) }
    LaunchedEffect(noteId, selectedAddress) {
        formulaInput = document.cells[selectedAddress].orEmpty()
    }
    LaunchedEffect(editingAddress) {
        if (editingAddress != null) {
            runCatching { inlineFocus.requestFocus() }
        }
    }

    val evaluated = remember(document.cells) {
        FormulaEngine(document.cells).evaluateAll()
    }

    val visibleRows = remember(document.rowCount, document.colCount, document.frozenRows, document.cells, evaluated, filterQuery) {
        GridOperations.filterVisibleRows(document, evaluated, filterQuery)
    }
    val frozenCount = document.frozenRows.coerceIn(0, minOf(3, document.rowCount))
    val frozenRowIndices = remember(visibleRows, frozenCount) { visibleRows.filter { it < frozenCount } }
    val scrollableRowIndices = remember(visibleRows, frozenCount) { visibleRows.filter { it >= frozenCount } }

    // Formula precedents for colored reference highlighting
    val activeFormulaText = if (editingAddress != null) editDraft else formulaInput
    val precedents = remember(activeFormulaText) {
        FormulaEngine.extractPrecedents(activeFormulaText)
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

    // Copy-on-write Undo / Redo stacks
    val undoStack = remember(noteId) { mutableStateListOf<GridDocument>() }
    val redoStack = remember(noteId) { mutableStateListOf<GridDocument>() }
    val curDoc by rememberUpdatedState(document)

    fun commitGridDoc(next: GridDocument) {
        undoStack.add(curDoc)
        if (undoStack.size > 60) undoStack.removeAt(0)
        redoStack.clear()
        onUpdateDocument(next)
    }

    fun commitSingleCell(address: String, rawValue: String) {
        val key = address.uppercase()
        if (curDoc.cells[key].orEmpty() == rawValue) return
        val nextCells = curDoc.cells.toMutableMap()
        if (rawValue.isEmpty()) nextCells.remove(key) else nextCells[key] = rawValue
        commitGridDoc(curDoc.copy(cells = nextCells))
        if (key == selectedAddress) formulaInput = rawValue
    }

    fun beginInCellEdit(addr: String = selectedAddress, initial: String? = null) {
        editingAddress = addr
        editDraft = initial ?: document.cells[addr].orEmpty()
        formulaInput = editDraft
    }

    fun commitInCellEdit() {
        val addr = editingAddress ?: return
        commitSingleCell(addr, editDraft)
        editingAddress = null
    }

    fun cancelInCellEdit() {
        editingAddress = null
        formulaInput = document.cells[selectedAddress].orEmpty()
    }

    fun colWidthDp(col: Int): Float = (document.columnWidths[col] ?: 120f).coerceIn(56f, 360f)

    fun selectSingle(r: Int, c: Int) {
        if (editingAddress != null) commitInCellEdit()
        val rr = r.coerceIn(0, (document.rowCount - 1).coerceAtLeast(0))
        val cc = c.coerceIn(0, (document.colCount - 1).coerceAtLeast(0))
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

    fun copySelectionToClipboard() {
        val tsv = (minSelRow..maxSelRow).joinToString("\n") { r ->
            (minSelCol..maxSelCol).joinToString("\t") { c ->
                val addr = CellCoord.toAddress(r, c)
                val fmt = document.cellStyles[addr]?.numberFormat ?: NumberFormat.GENERAL
                evaluated[addr]?.displayString(fmt) ?: document.cells[addr].orEmpty()
            }
        }
        PlatformBridge.copyTextToClipboard(tsv)
    }

    fun pasteFromClipboard(): Boolean {
        val raw = PlatformBridge.readTextFromClipboard() ?: return false
        val lines = raw.replace("\r\n", "\n").trimEnd('\n').split("\n")
        val nextCells = curDoc.cells.toMutableMap()
        var maxR = safeSelRow
        var maxC = safeSelCol
        lines.forEachIndexed { rOff, line ->
            line.split("\t").forEachIndexed { cOff, cellText ->
                val rr = safeSelRow + rOff
                val cc = safeSelCol + cOff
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
        formulaInput = nextCells[selectedAddress].orEmpty()
        return true
    }

    fun clearSelectionCells() {
        val nextCells = curDoc.cells.toMutableMap()
        for (r in minSelRow..maxSelRow) {
            for (c in minSelCol..maxSelCol) {
                nextCells.remove(CellCoord.toAddress(r, c))
            }
        }
        commitGridDoc(curDoc.copy(cells = nextCells))
        formulaInput = ""
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val mod = ev.isCtrlPressed || ev.isMetaPressed

                // While inline editing a cell, handle Enter/Tab/Escape cleanly
                if (editingAddress != null) {
                    when (ev.key) {
                        Key.Enter, Key.NumPadEnter -> {
                            commitInCellEdit()
                            selectSingle(safeSelRow + 1, safeSelCol)
                            return@onPreviewKeyEvent true
                        }
                        Key.Tab -> {
                            commitInCellEdit()
                            selectSingle(safeSelRow, safeSelCol + if (ev.isShiftPressed) -1 else 1)
                            return@onPreviewKeyEvent true
                        }
                        Key.Escape -> {
                            cancelInCellEdit()
                            return@onPreviewKeyEvent true
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                }

                if (mod) {
                    when (ev.key) {
                        Key.C -> { copySelectionToClipboard(); return@onPreviewKeyEvent true }
                        Key.V -> { if (pasteFromClipboard()) return@onPreviewKeyEvent true }
                        Key.B -> { applyStyleToSelection { it.copy(bold = !it.bold) }; return@onPreviewKeyEvent true }
                        Key.I -> { applyStyleToSelection { it.copy(italic = !it.italic) }; return@onPreviewKeyEvent true }
                        Key.F -> { showFilterBar = !showFilterBar; return@onPreviewKeyEvent true }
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
                    Key.F2 -> {
                        beginInCellEdit(selectedAddress)
                        true
                    }
                    Key.Enter, Key.NumPadEnter -> {
                        beginInCellEdit(selectedAddress)
                        true
                    }
                    Key.DirectionDown -> {
                        if (ev.isShiftPressed) selEndRow = (safeEndRow + 1).coerceAtMost(document.rowCount - 1)
                        else selectSingle(safeSelRow + 1, safeSelCol)
                        true
                    }
                    Key.DirectionUp -> {
                        if (ev.isShiftPressed) selEndRow = (safeEndRow - 1).coerceAtLeast(0)
                        else selectSingle(safeSelRow - 1, safeSelCol)
                        true
                    }
                    Key.DirectionRight -> {
                        if (ev.isShiftPressed) selEndCol = (safeEndCol + 1).coerceAtMost(document.colCount - 1)
                        else selectSingle(safeSelRow, safeSelCol + 1)
                        true
                    }
                    Key.DirectionLeft -> {
                        if (ev.isShiftPressed) selEndCol = (safeEndCol - 1).coerceAtLeast(0)
                        else selectSingle(safeSelRow, safeSelCol - 1)
                        true
                    }
                    Key.Tab -> {
                        selectSingle(safeSelRow, safeSelCol + if (ev.isShiftPressed) -1 else 1)
                        true
                    }
                    Key.Delete, Key.Backspace -> {
                        clearSelectionCells()
                        true
                    }
                    else -> false
                }
            },
    ) {
        // 1. Unified Folio-style flat 40.dp Mochi Toolbar
        val anchorStyle = document.cellStyles[selectedAddress] ?: CellStyle()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(headerBg)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GridToolBtn("undo-2", "", if (undoStack.isNotEmpty()) fg else fgMuted.copy(0.35f), false, accent) {
                if (undoStack.isNotEmpty()) {
                    redoStack.add(curDoc)
                    onUpdateDocument(undoStack.removeAt(undoStack.lastIndex))
                }
            }
            GridToolBtn("redo-2", "", if (redoStack.isNotEmpty()) fg else fgMuted.copy(0.35f), false, accent) {
                if (redoStack.isNotEmpty()) {
                    undoStack.add(curDoc)
                    onUpdateDocument(redoStack.removeAt(redoStack.lastIndex))
                }
            }

            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(18.dp).background(gridLine))

            GridToolBtn("bold", "", if (anchorStyle.bold) accent else fg, anchorStyle.bold, accent) {
                applyStyleToSelection { it.copy(bold = !anchorStyle.bold) }
            }
            GridToolBtn("italic", "", if (anchorStyle.italic) accent else fg, anchorStyle.italic, accent) {
                applyStyleToSelection { it.copy(italic = !anchorStyle.italic) }
            }
            listOf(
                Triple("LEFT", "align-left", "左对齐"),
                Triple("CENTER", "align-center", "居中"),
                Triple("RIGHT", "align-right", "右对齐"),
            ).forEach { (al, iconName, tip) ->
                val active = anchorStyle.align == al
                MochiTooltip(tip) {
                    GridToolBtn(iconName, "", if (active) accent else fg, active, accent) {
                        applyStyleToSelection { it.copy(align = if (active) "AUTO" else al) }
                    }
                }
            }

            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(18.dp).background(gridLine))

            // Number Format cycle button (常规 / 千分位 / 货币 ¥ / 百分比 % / 整数 / 科学计数)
            MochiTooltip("点击切换数字格式") {
                GridToolBtn("hash", anchorStyle.numberFormat.zhLabel, if (anchorStyle.numberFormat != NumberFormat.GENERAL) accent else fg, anchorStyle.numberFormat != NumberFormat.GENERAL, accent) {
                    val entries = NumberFormat.entries
                    val nextFmt = entries[(entries.indexOf(anchorStyle.numberFormat) + 1) % entries.size]
                    applyStyleToSelection { it.copy(numberFormat = nextFmt) }
                }
            }

            listOf<String?>(null, "#FEF3C7", "#DCFCE7", "#DBEAFE", "#FCE7F3").forEach { hex ->
                val swatch = if (hex == null) bg else Color((0xFF000000L or hex.removePrefix("#").toLong(16)).toInt())
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(swatch)
                        .border(if (anchorStyle.bgHex == hex) 1.5.dp else 1.dp, if (anchorStyle.bgHex == hex) accent else gridLine, RoundedCornerShape(4.dp))
                        .clickable { applyStyleToSelection { it.copy(bgHex = hex) } },
                )
            }

            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(18.dp).background(gridLine))

            // GridCraft Sort, Freeze Header & AutoFilter
            MochiTooltip("按当前列升序排列") {
                GridToolBtn("arrow-up-narrow-wide", "升序", fg, false, accent) {
                    commitGridDoc(GridOperations.sortByColumn(curDoc, safeSelCol, ascending = true))
                }
            }
            MochiTooltip("按当前列降序排列") {
                GridToolBtn("arrow-down-wide-narrow", "降序", fg, false, accent) {
                    commitGridDoc(GridOperations.sortByColumn(curDoc, safeSelCol, ascending = false))
                }
            }
            GridToolBtn("pin", "冻结首行", if (frozenCount > 0) accent else fg, frozenCount > 0, accent) {
                commitGridDoc(curDoc.copy(frozenRows = if (frozenCount > 0) 0 else 1))
            }
            GridToolBtn("filter", "筛选", if (showFilterBar || filterQuery.isNotBlank()) accent else fg, showFilterBar || filterQuery.isNotBlank(), accent) {
                showFilterBar = !showFilterBar
            }

            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(18.dp).background(gridLine))

            GridToolBtn("bar-chart-2", "图表", accent, false, accent) { showChartDialog = true }
            GridToolBtn("database", "数据源", accent, false, accent) { showDataSourceDialog = true }
            GridToolBtn("list-plus", "+10 行", fg, false, accent) { onResize(document.rowCount + 10, document.colCount) }
            GridToolBtn("columns-2", "+2 列", fg, false, accent) { onResize(document.rowCount, document.colCount + 2) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))

        // 1b. Sleek single-line Formula Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(bg)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(min = 54.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(palette.surfaceContainerHigh)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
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
                    .clip(RoundedCornerShape(5.dp))
                    .background(headerBg.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                BasicTextField(
                    value = activeFormulaText,
                    onValueChange = { next ->
                        formulaInput = next
                        if (editingAddress != null) editDraft = next
                        onCellChange(editingAddress ?: selectedAddress, next)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = fg),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth().focusRequester(formulaFocus),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))

        // 1c. AutoFilter Bar
        if (showFilterBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBg)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiLucideIcon(name = "filter", size = 13.dp, tint = accent)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(5.dp))
                        .background(bg)
                        .border(1.dp, gridLine, RoundedCornerShape(5.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    if (filterQuery.isEmpty()) {
                        BasicText("输入关键词筛选表格行（保留冻结表头）…", style = TextStyle(fontSize = 12.sp, color = fgMuted.copy(0.6f)))
                    }
                    BasicTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 12.sp, color = fg),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BasicText("显示 ${visibleRows.size}/${document.rowCount} 行", style = textStyles.labelSmall.copy(color = fgMuted))
                if (filterQuery.isNotEmpty()) {
                    GridToolBtn("x", "清空", fgMuted, false, accent) { filterQuery = "" }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))
        }

        // 2. Formula Precedent Source Trace Bar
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
                                if (first != null) selectSingle(first.first, first.second)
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
            Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))
        }

        // 3. Connected Data Sources Strip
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
            Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))
        }

        val gridMenuItems = remember(anchorStyle.bold, frozenCount) {
            listOf(
                MochiItem(label = "编辑单元格 (F2)", icon = { t -> MochiLucideIcon("pencil", size = 14.dp, tint = t) }),
                MochiItem(label = "复制选区 (Ctrl+C)", icon = { t -> MochiLucideIcon("copy", size = 14.dp, tint = t) }),
                MochiItem(label = "粘贴 (Ctrl+V)", icon = { t -> MochiLucideIcon("clipboard-paste", size = 14.dp, tint = t) }),
                MochiItem(label = "清空选区 (Del)", icon = { t -> MochiLucideIcon("eraser", size = 14.dp, tint = t) }),
                MochiItem(label = "在上方插入行", divider = true, icon = { t -> MochiLucideIcon("between-horizontal-start", size = 14.dp, tint = t) }),
                MochiItem(label = "删除当前行", destructive = true, icon = { t -> MochiLucideIcon("trash-2", size = 14.dp, tint = t) }),
                MochiItem(label = "在左侧插入列", icon = { t -> MochiLucideIcon("between-vertical-start", size = 14.dp, tint = t) }),
                MochiItem(label = "删除当前列", destructive = true, icon = { t -> MochiLucideIcon("trash-2", size = 14.dp, tint = t) }),
                MochiItem(label = "按当前列升序排列", divider = true, icon = { t -> MochiLucideIcon("arrow-up-narrow-wide", size = 14.dp, tint = t) }),
                MochiItem(label = "按当前列降序排列", icon = { t -> MochiLucideIcon("arrow-down-wide-narrow", size = 14.dp, tint = t) }),
                MochiItem(label = if (frozenCount > 0) "取消冻结首行" else "冻结首行", icon = { t -> MochiLucideIcon("pin", size = 14.dp, tint = t) }),
                MochiItem(label = "生成图表", divider = true, icon = { t -> MochiLucideIcon("bar-chart-2", size = 14.dp, tint = t) }),
            )
        }

        EditorRightClickMenuHost(
            items = gridMenuItems,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            onItemClick = { idx ->
                when (idx) {
                    0 -> beginInCellEdit(selectedAddress)
                    1 -> copySelectionToClipboard()
                    2 -> pasteFromClipboard()
                    3 -> clearSelectionCells()
                    4 -> commitGridDoc(GridOperations.insertRowAt(curDoc, safeSelRow))
                    5 -> commitGridDoc(GridOperations.deleteRowAt(curDoc, safeSelRow))
                    6 -> commitGridDoc(GridOperations.insertColAt(curDoc, safeSelCol))
                    7 -> commitGridDoc(GridOperations.deleteColAt(curDoc, safeSelCol))
                    8 -> commitGridDoc(GridOperations.sortByColumn(curDoc, safeSelCol, ascending = true))
                    9 -> commitGridDoc(GridOperations.sortByColumn(curDoc, safeSelCol, ascending = false))
                    10 -> commitGridDoc(curDoc.copy(frozenRows = if (frozenCount > 0) 0 else 1))
                    11 -> showChartDialog = true
                }
            },
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 4. Sticky Column Header (click to select whole column, drag border to resize!)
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
                                if (editingAddress != null) commitInCellEdit()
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
                                    if (editingAddress != null) commitInCellEdit()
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
                            // Column width drag handle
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

                // Shared row renderer (used by BOTH frozen header rows and scrollable rows!)
                val borderPx = with(density) { 2.dp.toPx() }
                var isFilling by remember(noteId) { mutableStateOf(false) }
                var fillTargetRow by remember(noteId) { mutableStateOf(0) }
                var fillTargetCol by remember(noteId) { mutableStateOf(0) }

                @Composable
                fun GridRowView(r: Int, isFrozen: Boolean) {
                    val activeRow = r in minSelRow..maxSelRow
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isFrozen) headerBg.copy(alpha = 0.65f) else Color.Transparent)
                            .horizontalScroll(hScroll),
                    ) {
                        // Row number header (click to select whole row!)
                        Box(
                            modifier = Modifier
                                .width(44.dp)
                                .height(30.dp)
                                .background(if (activeRow) accent.copy(alpha = 0.14f) else headerBg)
                                .border(0.5.dp, gridLine)
                                .clickable {
                                    if (editingAddress != null) commitInCellEdit()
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
                            val isAnchor = r == safeSelRow && c == safeSelCol
                            val inRange = r in minSelRow..maxSelRow && c in minSelCol..maxSelCol
                            val isEditingThis = editingAddress == addr
                            val inFillPreview = isFilling && run {
                                val dR = maxOf(maxOf(0, fillTargetRow - maxSelRow), maxOf(0, minSelRow - fillTargetRow))
                                val dC = maxOf(maxOf(0, fillTargetCol - maxSelCol), maxOf(0, minSelCol - fillTargetCol))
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
                            val numFmt = cStyle?.numberFormat ?: NumberFormat.GENERAL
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
                                            isEditingThis -> bg
                                            isAnchor -> accent.copy(alpha = 0.16f)
                                            inRange -> accent.copy(alpha = 0.10f)
                                            inFillPreview -> accent.copy(alpha = 0.07f)
                                            refHighlight != null -> refHighlight.copy(alpha = 0.14f)
                                            isError -> palette.errorContainer.copy(alpha = 0.45f)
                                            customBg != null -> customBg
                                            isFrozen -> headerBg.copy(alpha = 0.55f)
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
                                    .pointerInput(noteId, r, c) {
                                        detectTapGestures(
                                            onTap = {
                                                // If currently typing a formula expecting a cell ref, insert clicked address!
                                                val activeText = if (editingAddress != null) editDraft else formulaInput
                                                val trimmed = activeText.trimEnd()
                                                val expectingRef = trimmed.startsWith("=") &&
                                                    (trimmed.lastOrNull() in setOf('=', '(', ',', '+', '-', '*', '/', '^', ':', '&'))
                                                val targetFormulaAddr = editingAddress ?: selectedAddress
                                                if (expectingRef && addr != targetFormulaAddr) {
                                                    val next = activeText + addr
                                                    formulaInput = next
                                                    if (editingAddress != null) editDraft = next
                                                    onCellChange(targetFormulaAddr, next)
                                                } else {
                                                    selectSingle(r, c)
                                                }
                                            },
                                            onDoubleTap = {
                                                selectSingle(r, c)
                                                beginInCellEdit(addr)
                                            },
                                        )
                                    }
                                    .padding(horizontal = 6.dp),
                                contentAlignment = cellAlign,
                            ) {
                                if (isEditingThis) {
                                    BasicTextField(
                                        value = editDraft,
                                        onValueChange = { next ->
                                            editDraft = next
                                            formulaInput = next
                                        },
                                        singleLine = true,
                                        textStyle = TextStyle(fontSize = 13.sp, fontFamily = if (editDraft.startsWith("=")) FontFamily.Monospace else FontFamily.Default, color = fg),
                                        cursorBrush = SolidColor(accent),
                                        modifier = Modifier.fillMaxWidth().focusRequester(inlineFocus),
                                    )
                                } else {
                                    BasicText(
                                        text = cellVal.displayString(numFmt),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = TextStyle(
                                            fontSize = 13.sp,
                                            fontFamily = if (isNumber) FontFamily.Monospace else FontFamily.Default,
                                            fontWeight = when {
                                                cStyle?.bold == true || isFrozen -> FontWeight.Bold
                                                isFormula -> FontWeight.Medium
                                                else -> FontWeight.Normal
                                            },
                                            fontStyle = if (cStyle?.italic == true) FontStyle.Italic else FontStyle.Normal,
                                            color = when {
                                                isError -> palette.error
                                                isFormula -> accent
                                                else -> fg
                                            },
                                        ),
                                    )
                                }
                                if (isFillCorner && !isEditingThis) {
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

                // 4b. Frozen Header Rows (stay pinned above scrollable rows!)
                if (frozenRowIndices.isNotEmpty()) {
                    frozenRowIndices.forEach { fr -> GridRowView(fr, isFrozen = true) }
                    Box(Modifier.fillMaxWidth().height(1.5.dp).background(accent.copy(alpha = 0.55f)))
                }

                // 5. Scrollable Virtualized Rows with Fixed Drag Selection & Smart Auto-Fill Handle
                val rowHeaderPx = with(density) { 44.dp.toPx() }
                val cellHeightPx = with(density) { 30.dp.toPx() }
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
                val curColLeftPx by rememberUpdatedState(colLeftPx)
                val curScrollRows by rememberUpdatedState(scrollableRowIndices)
                val curMinSelRow by rememberUpdatedState(minSelRow)
                val curMaxSelRow by rememberUpdatedState(maxSelRow)
                val curMinSelCol by rememberUpdatedState(minSelCol)
                val curMaxSelCol by rememberUpdatedState(maxSelCol)

                fun pointToScrollCell(pos: Offset): Pair<Int, Int>? {
                    val leftArr = curColLeftPx
                    val cols = curDoc.colCount
                    val xInCells = pos.x + hScroll.value - rowHeaderPx
                    if (xInCells < 0f) return null
                    var col = cols - 1
                    for (c in 0 until cols) {
                        if (xInCells < leftArr[c + 1]) {
                            col = c
                            break
                        }
                    }
                    val rowsList = curScrollRows
                    if (rowsList.isEmpty()) return null
                    val firstIdx = lazyListState.firstVisibleItemIndex
                    val firstOff = lazyListState.firstVisibleItemScrollOffset
                    val listIdx = (firstIdx + ((pos.y + firstOff) / cellHeightPx).toInt()).coerceIn(0, rowsList.lastIndex)
                    return rowsList[listIdx] to col
                }

                fun isNearFillHandle(pos: Offset): Boolean {
                    val rowsList = curScrollRows
                    val maxRowListIdx = rowsList.indexOf(curMaxSelRow)
                    if (maxRowListIdx == -1) return false
                    val firstIdx = lazyListState.firstVisibleItemIndex
                    val firstOff = lazyListState.firstVisibleItemScrollOffset
                    val handleX = rowHeaderPx - hScroll.value + curColLeftPx[(curMaxSelCol + 1).coerceAtMost(curDoc.colCount)]
                    val handleY = (maxRowListIdx - firstIdx + 1) * cellHeightPx - firstOff
                    return kotlin.math.hypot(pos.x - handleX, pos.y - handleY) <= 18f
                }

                var dragFormulaTargetAddr by remember(noteId) { mutableStateOf<String?>(null) }
                var dragFormulaPrefix by remember(noteId) { mutableStateOf<String?>(null) }
                var dragRangeStart by remember(noteId) { mutableStateOf<Pair<Int, Int>?>(null) }
                var dragRangeEnd by remember(noteId) { mutableStateOf<Pair<Int, Int>?>(null) }

                val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                LazyColumn(
                    state = lazyListState,
                    contentPadding = PaddingValues(bottom = navBottomPad),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(noteId) {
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
                                    val cell = pointToScrollCell(startPos) ?: return@detectDragGestures
                                    val activeText = if (editingAddress != null) editDraft else formulaInput
                                    val trimmed = activeText.trimEnd()
                                    val expectingRef = trimmed.startsWith("=") &&
                                        (trimmed.lastOrNull() in setOf('=', '(', ',', '+', '-', '*', '/', '^', ':', '&'))
                                    if (expectingRef) {
                                        dragFormulaTargetAddr = editingAddress ?: selectedAddress
                                        dragFormulaPrefix = activeText
                                        dragRangeStart = cell
                                        dragRangeEnd = cell
                                    } else {
                                        if (editingAddress != null) commitInCellEdit()
                                        dragFormulaTargetAddr = null
                                        dragFormulaPrefix = null
                                        selectedRow = cell.first
                                        selectedCol = cell.second
                                        selEndRow = cell.first
                                        selEndCol = cell.second
                                    }
                                },
                                onDrag = { change, _ ->
                                    val cell = pointToScrollCell(change.position) ?: return@detectDragGestures
                                    change.consume()
                                    when {
                                        isFilling -> {
                                            fillTargetRow = cell.first
                                            fillTargetCol = cell.second
                                        }
                                        dragFormulaPrefix != null -> {
                                            dragRangeEnd = cell
                                        }
                                        else -> {
                                            selEndRow = cell.first
                                            selEndCol = cell.second
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (isFilling) {
                                        isFilling = false
                                        val sR0 = curMinSelRow; val sR1 = curMaxSelRow
                                        val sC0 = curMinSelCol; val sC1 = curMaxSelCol
                                        val tR = fillTargetRow; val tC = fillTargetCol
                                        val dR = maxOf(maxOf(0, tR - sR1), maxOf(0, sR0 - tR))
                                        val dC = maxOf(maxOf(0, tC - sC1), maxOf(0, sC0 - tC))
                                        if (dR > 0 || dC > 0) {
                                            val added = if (dR >= dC) {
                                                val dstR0 = minOf(sR0, tR); val dstR1 = maxOf(sR1, tR)
                                                selectedRow = dstR0; selEndRow = dstR1
                                                GridAutoFill.computeAutoFill(curDoc.cells, sR0, sR1, sC0, sC1, dstR0, dstR1, sC0, sC1)
                                            } else {
                                                val dstC0 = minOf(sC0, tC); val dstC1 = maxOf(sC1, tC)
                                                selectedCol = dstC0; selEndCol = dstC1
                                                GridAutoFill.computeAutoFill(curDoc.cells, sR0, sR1, sC0, sC1, sR0, sR1, dstC0, dstC1)
                                            }
                                            if (added.isNotEmpty()) {
                                                commitGridDoc(curDoc.copy(cells = curDoc.cells + added))
                                            }
                                        }
                                        return@detectDragGestures
                                    }
                                    val prefix = dragFormulaPrefix
                                    val targetAddr = dragFormulaTargetAddr
                                    val rStart = dragRangeStart
                                    val rEnd = dragRangeEnd
                                    dragFormulaPrefix = null
                                    dragFormulaTargetAddr = null
                                    dragRangeStart = null
                                    dragRangeEnd = null
                                    if (prefix != null && targetAddr != null && rStart != null && rEnd != null) {
                                        val a0 = CellCoord.toAddress(minOf(rStart.first, rEnd.first), minOf(rStart.second, rEnd.second))
                                        val a1 = CellCoord.toAddress(maxOf(rStart.first, rEnd.first), maxOf(rStart.second, rEnd.second))
                                        val refText = if (a0 == a1) a0 else "$a0:$a1"
                                        val next = prefix + refText
                                        formulaInput = next
                                        if (editingAddress == targetAddr) editDraft = next
                                        onCellChange(targetAddr, next)
                                    }
                                },
                                onDragCancel = {
                                    isFilling = false
                                    dragFormulaPrefix = null
                                    dragFormulaTargetAddr = null
                                },
                            )
                        },
                ) {
                    items(scrollableRowIndices, key = { it }) { r ->
                        GridRowView(r, isFrozen = false)
                    }
                }
            }
        }

        // 6. Bottom Summary Bar (hidden on phone/mobile so Grid cells draw 100% edge-to-edge behind the bottom gesture pill!)
        val navBottomPadBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (navBottomPadBar == 0.dp) {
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
                style = textStyles.labelSmall.copy(color = fgMuted),
                modifier = Modifier.weight(1f),
            )
            BasicText(
                text = "双击/F2 编辑  55+ 公式 (VLOOKUP/XLOOKUP/SUMIF/IFERROR)",
                style = textStyles.labelSmall.copy(color = fgMuted),
            )
        }
        }
    }

    // Data Sources Dialog
    var dsName by remember(showDataSourceDialog) { mutableStateOf("") }
    var dsUrl by remember(showDataSourceDialog) { mutableStateOf("") }
    MochiDialog(
        visible = showDataSourceDialog,
        onDismissRequest = { showDataSourceDialog = false },
        title = "数据源管理",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Cancel, onClick = { showDataSourceDialog = false }),
            MochiDialogAction(
                label = "添加 URL 数据源",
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText("1. 本地 CSV / TSV 文件", style = textStyles.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = fg))
            MochiButton(
                onClick = {
                    showDataSourceDialog = false
                    onImportCsv()
                },
                style = MochiButtonStyle.Tonal,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BasicText("从本地导入 CSV / TSV 文件", style = textStyles.labelLarge.copy(color = palette.onSecondaryContainer))
            }

            BasicText("2. 远程 HTTP JSON / CSV 数据源", style = textStyles.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = fg))
            MochiDialogTextField(
                value = dsName,
                onValueChange = { dsName = it },
                placeholder = "数据源名称（如 销售日报）",
                modifier = Modifier.fillMaxWidth(),
            )
            MochiDialogTextField(
                value = dsUrl,
                onValueChange = { dsUrl = it },
                placeholder = "https://example.com/data.json 或 data.csv",
                modifier = Modifier.fillMaxWidth(),
            )
            BasicText(
                text = "支持 JSON 对象数组或标准 CSV，导入后可一键刷新同步最新数据。",
                style = textStyles.bodySmall.copy(color = fgMuted),
            )
        }
    }

    // Native Mochi Chart Visualizer Dialog
    var chartKind by remember(showChartDialog) { mutableStateOf(0) }
    val chartPoints = remember(showChartDialog, evaluated, minSelRow, maxSelRow, minSelCol, maxSelCol) {
        if (!showChartDialog) persistentListOf()
        else {
            val pts = mutableListOf<MochiChartPoint>()
            val r0 = if (isMultiSelection) minSelRow else 0
            val r1 = if (isMultiSelection) maxSelRow else (document.rowCount - 1).coerceAtMost(24)
            val c0 = if (isMultiSelection) minSelCol else 0
            val c1 = if (isMultiSelection) maxSelCol else (document.colCount - 1).coerceAtMost(8)
            for (r in r0..r1) {
                if (c1 > c0) {
                    val lbl = evaluated[CellCoord.toAddress(r, c0)]?.displayString().orEmpty()
                    val v = (c0 + 1..c1).firstNotNullOfOrNull { c -> evaluated[CellCoord.toAddress(r, c)]?.asDoubleOrNull() }
                    if (v != null && lbl.isNotBlank()) {
                        pts.add(MochiChartPoint(label = lbl.take(10), value = v.toFloat()))
                    }
                } else {
                    val v = evaluated[CellCoord.toAddress(r, c0)]?.asDoubleOrNull()
                    if (v != null) {
                        pts.add(MochiChartPoint(label = CellCoord.toAddress(r, c0), value = v.toFloat()))
                    }
                }
            }
            pts.take(16).toImmutableList()
        }
    }
    MochiDialog(
        visible = showChartDialog,
        onDismissRequest = { showChartDialog = false },
        title = "算表图表 ($selectionLabel)",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Cancel, onClick = { showChartDialog = false }),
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

@Composable
private fun GridToolBtn(
    icon: String,
    label: String,
    tint: Color,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) accent.copy(alpha = 0.15f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = if (label.isEmpty()) 6.dp else 7.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MochiLucideIcon(name = icon, size = 14.dp, tint = tint)
        if (label.isNotEmpty()) {
            BasicText(label, style = TextStyle(fontSize = 12.sp, color = tint.copy(alpha = 0.92f)))
        }
    }
}
