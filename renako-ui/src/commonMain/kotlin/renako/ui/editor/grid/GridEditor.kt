package renako.ui.editor.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.persistentListOf
import renako.core.grid.CellCoord
import renako.core.grid.CellValue
import renako.core.grid.FormulaEngine
import renako.core.grid.GridDataSource
import renako.core.grid.GridDataSourceKind
import renako.core.grid.GridDocument
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiIconButton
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
    val selectedAddress = CellCoord.toAddress(selectedRow, selectedCol)
    val formulaFocus = remember { FocusRequester() }
    var showDataSourceDialog by remember(noteId) { mutableStateOf(false) }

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionDown, Key.Enter -> {
                        selectedRow = (selectedRow + 1).coerceAtMost(document.rowCount - 1)
                        true
                    }
                    Key.DirectionUp -> {
                        selectedRow = (selectedRow - 1).coerceAtLeast(0)
                        true
                    }
                    Key.Tab -> {
                        selectedCol = (selectedCol + 1).coerceAtMost(document.colCount - 1)
                        true
                    }
                    Key.Delete -> {
                        onCellChange(selectedAddress, "")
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
                    .width(56.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.surfaceContainerHigh)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = selectedAddress,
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

            MochiButton(onClick = { showDataSourceDialog = true }, style = MochiButtonStyle.Tonal) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MochiLucideIcon(name = "database", size = 13.dp, tint = palette.onSecondaryContainer)
                    BasicText("数据源", style = textStyles.labelMedium.copy(color = palette.onSecondaryContainer))
                }
            }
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

        // 4. Sticky Column Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .horizontalScroll(hScroll),
        ) {
            Box(
                modifier = Modifier.width(44.dp).height(28.dp).border(0.5.dp, gridLine),
                contentAlignment = Alignment.Center,
            ) {
                BasicText("", style = TextStyle(fontSize = 11.sp, color = fgMuted))
            }
            for (c in 0 until document.colCount) {
                val activeCol = c == selectedCol
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(28.dp)
                        .background(if (activeCol) accent.copy(alpha = 0.12f) else headerBg)
                        .border(0.5.dp, gridLine),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = CellCoord.colIndexToName(c),
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = if (activeCol) FontWeight.Bold else FontWeight.Medium,
                            color = if (activeCol) accent else fgMuted,
                        ),
                    )
                }
            }
        }

        // 5. Virtualized Spreadsheet Rows with Colored Formula Reference Highlights
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            items(document.rowCount, key = { it }) { r ->
                Row(modifier = Modifier.horizontalScroll(hScroll)) {
                    val activeRow = r == selectedRow
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(30.dp)
                            .background(if (activeRow) accent.copy(alpha = 0.12f) else headerBg)
                            .border(0.5.dp, gridLine),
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
                        val isSelected = r == selectedRow && c == selectedCol
                        val refHighlight = cellHighlightColorMap[addr]
                        val cellVal = evaluated[addr] ?: CellValue.Empty
                        val isFormula = document.cells[addr]?.startsWith("=") == true
                        val isError = cellVal is CellValue.ErrorVal
                        val isNumber = cellVal is CellValue.NumberVal

                        Box(
                            modifier = Modifier
                                .width(120.dp)
                                .height(30.dp)
                                .background(
                                    when {
                                        isSelected -> accent.copy(alpha = 0.14f)
                                        refHighlight != null -> refHighlight.copy(alpha = 0.14f)
                                        isError -> palette.errorContainer.copy(alpha = 0.45f)
                                        else -> bg
                                    }
                                )
                                .border(
                                    width = when {
                                        isSelected -> 1.8.dp
                                        refHighlight != null -> 1.5.dp
                                        else -> 0.5.dp
                                    },
                                    color = when {
                                        isSelected -> accent
                                        refHighlight != null -> refHighlight
                                        else -> gridLine
                                    },
                                )
                                .clickable {
                                    // Click-to-insert cell ref when typing a formula ending in operator/delimiter!
                                    val trimmed = formulaInput.trimEnd()
                                    val expectingRef = trimmed.startsWith("=") &&
                                        (trimmed.lastOrNull() in setOf('=', '(', ',', '+', '-', '*', '/', '^', ':'))
                                    if (expectingRef && addr != selectedAddress) {
                                        val next = formulaInput + addr
                                        formulaInput = next
                                        onCellChange(selectedAddress, next)
                                    } else {
                                        selectedRow = r
                                        selectedCol = c
                                    }
                                    formulaFocus.requestFocus()
                                }
                                .padding(horizontal = 8.dp),
                            contentAlignment = if (isNumber) Alignment.CenterEnd else Alignment.CenterStart,
                        ) {
                            BasicText(
                                text = cellVal.displayString(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = when {
                                        isError -> palette.error
                                        isFormula -> accent
                                        else -> fg
                                    },
                                    fontWeight = if (r == 0 || isFormula) FontWeight.Medium else FontWeight.Normal,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // 6. Bottom Summary Bar
        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))
        val numericVals = remember(evaluated) { evaluated.values.mapNotNull { it.asDoubleOrNull() } }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(headerBg)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = "单元格 ${document.cells.size}  数值 ${numericVals.size}" +
                    if (numericVals.isNotEmpty()) "  合计 ${"%.2f".format(numericVals.sum()).trimEnd('0').trimEnd('.')}" else "",
                style = TextStyle(fontSize = 11.sp, color = fgMuted),
            )
            Spacer(Modifier.weight(1f))
            BasicText(
                text = "数据源 ${document.dataSources.size}  支持 25+ Excel 公式与来源追踪",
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
}
