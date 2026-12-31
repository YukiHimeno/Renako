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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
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
import renako.core.grid.CellCoord
import renako.core.grid.CellValue
import renako.core.grid.FormulaEngine
import renako.core.grid.GridDocument
import ui.feice.mochi.theme.MochiTheme

/**
 * 算表 (Grid) — Inspired by storytold/gridcraft.
 *
 * Performance & UX:
 * - Virtualized vertical rows via LazyColumn (zero Mochi components inside cells)
 * - Keyboard navigation (Arrow keys, Tab, Enter, Delete)
 * - Live formula bar (`fx`) + 25+ Excel functions + selection summary bar
 */
@Composable
fun GridEditor(
    noteId: String,
    document: GridDocument,
    onCellChange: (address: String, rawValue: String) -> Unit,
    onResize: (rows: Int, cols: Int) -> Unit,
    onExportCsv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MochiTheme.colorScheme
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

    var formulaInput by remember(noteId) { mutableStateOf(document.cells[selectedAddress].orEmpty()) }
    LaunchedEffect(noteId, selectedAddress, document.cells) {
        formulaInput = document.cells[selectedAddress].orEmpty()
    }

    val evaluated = remember(document.cells) {
        FormulaEngine(document.cells).evaluateAll()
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
        // Slim GridCraft-style Formula Bar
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

            GridToolbarChip("+10 行", fg, bg, gridLine) { onResize(document.rowCount + 10, document.colCount) }
            GridToolbarChip("+2 列", fg, bg, gridLine) { onResize(document.rowCount, document.colCount + 2) }
            GridToolbarChip("导出 CSV", accent, bg, gridLine, onExportCsv)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(gridLine))

        // Sticky Column Header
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

        // Virtualized Spreadsheet Rows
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
                                        isSelected -> accent.copy(alpha = 0.12f)
                                        isError -> palette.errorContainer.copy(alpha = 0.45f)
                                        else -> bg
                                    }
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 0.5.dp,
                                    color = if (isSelected) accent else gridLine,
                                )
                                .clickable {
                                    selectedRow = r
                                    selectedCol = c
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

        // GridCraft-style Bottom Summary Status Bar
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
                text = "支持 SUM / AVERAGE / SUMIF / COUNTIF / IF / ROUND 等 25+ 公式",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 11.sp, color = fgMuted),
            )
        }
    }
}

@Composable
private fun GridToolbarChip(label: String, fg: Color, bg: Color, border: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        BasicText(label, style = TextStyle(fontSize = 12.sp, color = fg))
    }
}
