package renako.core.grid

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Excel-style Smart Auto-Fill engine for Renako Grid (算表).
 *
 * Supports:
 * - Relative formula reference shifting (`=B2*C2` -> `=B3*C3`, respecting `$A$1` absolute locks)
 * - Numeric arithmetic progressions (`1, 2` -> `3, 4, 5`; `10, 20` -> `30, 40`)
 * - Text+number patterns (`项目1` -> `项目2, 项目3`; `Day 1` -> `Day 2, Day 3`)
 * - Chinese & English weekday/month cycles (`周一..周日`, `星期一..星期日`, `一月..十二月`, `Mon..Sun`, `Jan..Dec`)
 * - Constant value replication for single plain values
 */
object GridAutoFill {

    private val CELL_REF_REGEX = Regex("(\\\$?)([A-Za-z]{1,3})(\\\$?)([0-9]+)")
    private val TEXT_NUM_REGEX = Regex("^(.*?)(\\d+)([^\\d]*)$")

    private val CYCLES = listOf(
        listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日"),
        listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"),
        listOf("一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "十一月", "十二月"),
        listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"),
        listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"),
        listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"),
    )

    /**
     * Computes newly filled cell values when dragging the fill handle from the source rectangle
     * `[srcMinRow..srcMaxRow, srcMinCol..srcMaxCol]` to the target rectangle
     * `[tgtMinRow..tgtMaxRow, tgtMinCol..tgtMaxCol]`.
     *
     * Returns ONLY the newly filled cells outside the source rectangle.
     */
    fun computeAutoFill(
        cells: Map<String, String>,
        srcMinRow: Int,
        srcMaxRow: Int,
        srcMinCol: Int,
        srcMaxCol: Int,
        tgtMinRow: Int,
        tgtMaxRow: Int,
        tgtMinCol: Int,
        tgtMaxCol: Int,
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val fillVertical = tgtMinRow < srcMinRow || tgtMaxRow > srcMaxRow
        val fillHorizontal = tgtMinCol < srcMinCol || tgtMaxCol > srcMaxCol

        if (fillVertical) {
            for (c in srcMinCol..srcMaxCol) {
                val srcVals = (srcMinRow..srcMaxRow).map { r -> cells[CellCoord.toAddress(r, c)].orEmpty() }
                // Fill downwards
                if (tgtMaxRow > srcMaxRow) {
                    val count = tgtMaxRow - srcMaxRow
                    val generated = generateSeries(srcVals, count, forward = true, rowStepPerItem = 1, colStepPerItem = 0)
                    for (i in 0 until count) {
                        val r = srcMaxRow + 1 + i
                        out[CellCoord.toAddress(r, c)] = generated[i]
                    }
                }
                // Fill upwards
                if (tgtMinRow < srcMinRow) {
                    val count = srcMinRow - tgtMinRow
                    val generated = generateSeries(srcVals, count, forward = false, rowStepPerItem = -1, colStepPerItem = 0)
                    for (i in 0 until count) {
                        val r = srcMinRow - 1 - i
                        out[CellCoord.toAddress(r, c)] = generated[i]
                    }
                }
            }
        } else if (fillHorizontal) {
            for (r in srcMinRow..srcMaxRow) {
                val srcVals = (srcMinCol..srcMaxCol).map { c -> cells[CellCoord.toAddress(r, c)].orEmpty() }
                // Fill right
                if (tgtMaxCol > srcMaxCol) {
                    val count = tgtMaxCol - srcMaxCol
                    val generated = generateSeries(srcVals, count, forward = true, rowStepPerItem = 0, colStepPerItem = 1)
                    for (i in 0 until count) {
                        val c = srcMaxCol + 1 + i
                        out[CellCoord.toAddress(r, c)] = generated[i]
                    }
                }
                // Fill left
                if (tgtMinCol < srcMinCol) {
                    val count = srcMinCol - tgtMinCol
                    val generated = generateSeries(srcVals, count, forward = false, rowStepPerItem = 0, colStepPerItem = -1)
                    for (i in 0 until count) {
                        val c = srcMinCol - 1 - i
                        out[CellCoord.toAddress(r, c)] = generated[i]
                    }
                }
            }
        }
        return out
    }

    /**
     * Shifts all relative cell references in a formula by `(rowDelta, colDelta)`,
     * preserving `$`-locked absolute columns or rows.
     */
    fun shiftFormula(formula: String, rowDelta: Int, colDelta: Int): String {
        if (!formula.startsWith("=")) return formula
        return CELL_REF_REGEX.replace(formula) { m ->
            val colLock = m.groupValues[1]
            val colStr = m.groupValues[2].uppercase()
            val rowLock = m.groupValues[3]
            val rowNum = m.groupValues[4].toIntOrNull() ?: return@replace m.value

            val origCol = CellCoord.colNameToIndex(colStr)
            val newCol = if (colLock.isEmpty()) (origCol + colDelta).coerceAtLeast(0) else origCol
            val newRow = if (rowLock.isEmpty()) (rowNum + rowDelta).coerceAtLeast(1) else rowNum
            "$colLock${CellCoord.colIndexToName(newCol)}$rowLock$newRow"
        }
    }

    private fun generateSeries(
        src: List<String>,
        count: Int,
        forward: Boolean,
        rowStepPerItem: Int,
        colStepPerItem: Int,
    ): List<String> {
        if (src.isEmpty() || count <= 0) return emptyList()
        val n = src.size

        // 1. All formulas -> shift relative references per step
        if (src.all { it.startsWith("=") }) {
            return List(count) { i ->
                val baseIdx = if (forward) i % n else (n - 1 - (i % n))
                val shiftSteps = if (forward) (i + 1 + (n - 1 - baseIdx)) else (i + 1 + baseIdx)
                shiftFormula(src[baseIdx], shiftSteps * rowStepPerItem, shiftSteps * colStepPerItem)
            }
        }

        // 2. All numbers -> arithmetic progression if 2+ items, else repeat constant
        val nums = src.map { it.trim().toDoubleOrNull() }
        if (nums.all { it != null }) {
            val vals = nums.map { it!! }
            if (vals.size >= 2) {
                val step = (vals.last() - vals.first()) / (vals.size - 1)
                return List(count) { i ->
                    val v = if (forward) vals.last() + step * (i + 1) else vals.first() - step * (i + 1)
                    formatNumber(v)
                }
            } else {
                val single = src.first()
                return List(count) { single }
            }
        }

        // 3. Built-in weekday / month cycles
        for (cycle in CYCLES) {
            val indices = src.map { s -> cycle.indexOfFirst { it.equals(s.trim(), ignoreCase = true) } }
            if (indices.all { it >= 0 }) {
                val step = if (indices.size >= 2) {
                    val d = (indices[1] - indices[0]) % cycle.size
                    if (d == 0) 1 else d
                } else 1
                val anchor = if (forward) indices.last() else indices.first()
                val dir = if (forward) step else -step
                return List(count) { i ->
                    val idx = ((anchor + dir * (i + 1)) % cycle.size + cycle.size) % cycle.size
                    cycle[idx]
                }
            }
        }

        // 4. Text + number suffix pattern (e.g. "第1周", "Item 1", "Q1")
        val matches = src.map { TEXT_NUM_REGEX.matchEntire(it.trim()) }
        if (matches.all { it != null }) {
            val prefixes = matches.map { it!!.groupValues[1] }
            val suffixes = matches.map { it!!.groupValues[3] }
            if (prefixes.distinct().size == 1 && suffixes.distinct().size == 1) {
                val prefix = prefixes.first()
                val suffix = suffixes.first()
                val numbers = matches.map { it!!.groupValues[2].toLong() }
                val step = if (numbers.size >= 2) numbers.last() - numbers[numbers.size - 2] else 1L
                return List(count) { i ->
                    val nextNum = if (forward) numbers.last() + step * (i + 1) else numbers.first() - step * (i + 1)
                    "$prefix$nextNum$suffix"
                }
            }
        }

        // 5. Fallback: cycle through source values (preserving formula shifting if mixed)
        return List(count) { i ->
            val baseIdx = if (forward) i % n else (n - 1 - (i % n))
            val raw = src[baseIdx]
            if (raw.startsWith("=")) {
                val shiftSteps = if (forward) (i + 1 + (n - 1 - baseIdx)) else (i + 1 + baseIdx)
                shiftFormula(raw, shiftSteps * rowStepPerItem, shiftSteps * colStepPerItem)
            } else raw
        }
    }

    private fun formatNumber(v: Double): String {
        val rounded = v.roundToLong()
        return if (abs(v - rounded.toDouble()) < 1e-9) {
            rounded.toString()
        } else {
            "%.4f".format(v).trimEnd('0').trimEnd('.')
        }
    }
}
