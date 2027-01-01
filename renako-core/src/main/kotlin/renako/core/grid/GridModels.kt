package renako.core.grid

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.DecimalFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

@Serializable
enum class GridDataSourceKind {
    CSV_FILE,
    HTTP_URL,
}

@Serializable
data class GridDataSource(
    val id: String,
    val name: String,
    val kind: GridDataSourceKind,
    val sourceRef: String,
    val lastRefreshedAt: Long = 0L,
)

data class FormulaReference(
    val token: String,          // e.g. "D2:D4" or "$B$2"
    val cells: List<String>,    // expanded uppercase addresses without $
    val colorIndex: Int,
)

@Serializable
enum class NumberFormat(val zhLabel: String) {
    GENERAL("常规"),
    NUMBER("千分位"),
    CURRENCY("货币 ¥"),
    PERCENT("百分比 %"),
    INTEGER("整数"),
    SCIENTIFIC("科学计数"),
}

@Serializable
data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val align: String = "AUTO", // AUTO | LEFT | CENTER | RIGHT
    val bgHex: String? = null,
    val numberFormat: NumberFormat = NumberFormat.GENERAL,
)

/**
 * 算表 (Grid) — GridCraft/Excel-inspired spreadsheet document with dependency-graph formula engine,
 * number formats, frozen header rows, sorting, filtering, and data sources.
 */
@Serializable
data class GridDocument(
    val rowCount: Int = 30,
    val colCount: Int = 12,
    val cells: Map<String, String> = emptyMap(), // key like "A1", value raw string or "=SUM(A1:A5)"
    val columnWidths: Map<Int, Float> = emptyMap(),
    val cellStyles: Map<String, CellStyle> = emptyMap(),
    val dataSources: List<GridDataSource> = emptyList(),
    val frozenRows: Int = 0,
)

sealed class CellValue {
    data object Empty : CellValue()
    data class NumberVal(val value: Double) : CellValue()
    data class TextVal(val value: String) : CellValue()
    data class BoolVal(val value: Boolean) : CellValue()
    data class ErrorVal(val code: String) : CellValue()

    fun displayString(format: NumberFormat = NumberFormat.GENERAL): String = when (this) {
        is Empty -> ""
        is NumberVal -> formatNumber(value, format)
        is TextVal -> value
        is BoolVal -> if (value) "TRUE" else "FALSE"
        is ErrorVal -> code
    }

    fun asDoubleOrNull(): Double? = when (this) {
        is NumberVal -> value
        is BoolVal -> if (value) 1.0 else 0.0
        is TextVal -> value.trim().removeSuffix("%").let { s ->
            val n = s.toDoubleOrNull() ?: return null
            if (value.trim().endsWith("%")) n / 100.0 else n
        }
        else -> null
    }

    companion object {
        private val numFmt = DecimalFormat("#,##0.00")
        private val intFmt = DecimalFormat("#,##0")
        private val sciFmt = DecimalFormat("0.00E0")

        fun formatNumber(value: Double, format: NumberFormat): String {
            if (value.isNaN() || value.isInfinite()) return "#NUM!"
            return when (format) {
                NumberFormat.GENERAL -> {
                    if (value == value.toLong().toDouble() && abs(value) < 1e15) {
                        value.toLong().toString()
                    } else {
                        "%.6f".format(value).trimEnd('0').trimEnd('.')
                    }
                }
                NumberFormat.NUMBER -> numFmt.format(value)
                NumberFormat.CURRENCY -> "¥${numFmt.format(value)}"
                NumberFormat.PERCENT -> "${"%.1f".format(value * 100.0).trimEnd('0').trimEnd('.')}%"
                NumberFormat.INTEGER -> intFmt.format(round(value))
                NumberFormat.SCIENTIFIC -> sciFmt.format(value)
            }
        }
    }
}

object CellCoord {
    private val refRegex = Regex("^\\$?([A-Z]+)\\$?([1-9][0-9]*)$")

    fun colIndexToName(colIndex: Int): String {
        var n = colIndex
        val sb = StringBuilder()
        while (n >= 0) {
            sb.append(('A' + (n % 26)))
            n = n / 26 - 1
        }
        return sb.reverse().toString()
    }

    fun colNameToIndex(name: String): Int {
        var result = 0
        for (ch in name.uppercase()) {
            result = result * 26 + (ch - 'A' + 1)
        }
        return result - 1
    }

    fun toAddress(row: Int, col: Int): String = "${colIndexToName(col)}${row + 1}"

    fun stripLocks(addr: String): String = addr.replace("$", "").trim().uppercase()

    fun parseAddress(addr: String): Pair<Int, Int>? {
        val m = refRegex.matchEntire(addr.trim().uppercase()) ?: return null
        val col = colNameToIndex(m.groupValues[1])
        val row = m.groupValues[2].toInt() - 1
        return row to col
    }

    fun expandRange(rangeExpr: String): List<String> {
        val parts = rangeExpr.split(":")
        if (parts.size != 2) return emptyList()
        val start = parseAddress(parts[0]) ?: return emptyList()
        val end = parseAddress(parts[1]) ?: return emptyList()
        val r1 = minOf(start.first, end.first)
        val r2 = maxOf(start.first, end.first)
        val c1 = minOf(start.second, end.second)
        val c2 = maxOf(start.second, end.second)
        val out = mutableListOf<String>()
        for (r in r1..r2) {
            for (c in c1..c2) {
                out.add(toAddress(r, c))
            }
        }
        return out
    }

    fun parseRangeRect(rangeExpr: String): IntArray? {
        val parts = rangeExpr.split(":")
        if (parts.size != 2) return null
        val s = parseAddress(parts[0]) ?: return null
        val e = parseAddress(parts[1]) ?: return null
        return intArrayOf(minOf(s.first, e.first), minOf(s.second, e.second), maxOf(s.first, e.first), maxOf(s.second, e.second))
    }
}

/**
 * GridCraft-inspired Dependency-Graph Excel Formula Engine.
 *
 * Supports:
 * - Arithmetic: +, -, *, /, ^, unary +/-, postfix % (e.g. 50%), parentheses
 * - String concatenation: &
 * - Comparisons: =, !=, <>, <, <=, >, >=
 * - Absolute/mixed/relative references ($A$1, $A1, A$1, A1) & 2D ranges ($A$1:$C$10)
 * - 55+ Excel/GridCraft functions (Math, Stats, Logic, Lookup VLOOKUP/HLOOKUP/INDEX/MATCH/XLOOKUP, Text, Date)
 * - Cycle detection (#CYCLE!), #DIV/0!, #VALUE!, #NAME?, #N/A, #NUM!, #REF!
 */
class FormulaEngine(
    private val cells: Map<String, String>,
) {
    private val cache = mutableMapOf<String, CellValue>()

    fun evaluate(address: String): CellValue {
        val key = CellCoord.stripLocks(address)
        cache[key]?.let { return it }
        val result = evaluateInternal(key, mutableSetOf())
        cache[key] = result
        return result
    }

    fun evaluateAll(): Map<String, CellValue> {
        cells.keys.forEach { evaluate(it) }
        return cache.toMap()
    }

    companion object {
        private val refTokenRegex = Regex("(?<![A-Za-z0-9_])(\\$?[A-Za-z]+\\$?[1-9][0-9]*(?::\\$?[A-Za-z]+\\$?[1-9][0-9]*)?)(?![A-Za-z0-9_(])")

        fun extractPrecedents(rawFormula: String): List<FormulaReference> {
            val trimmed = rawFormula.trim()
            if (!trimmed.startsWith("=")) return emptyList()
            val stripped = trimmed.substring(1).replace(Regex("\"([^\"]|\"\")*\""), "\"\"")
            val seen = linkedMapOf<String, FormulaReference>()
            var colorIdx = 0
            for (m in refTokenRegex.findAll(stripped)) {
                val token = m.groupValues[1].uppercase()
                if (token in seen) continue
                val expanded = if (token.contains(":")) {
                    CellCoord.expandRange(token)
                } else {
                    if (CellCoord.parseAddress(token) != null) listOf(CellCoord.stripLocks(token)) else emptyList()
                }
                if (expanded.isNotEmpty()) {
                    seen[token] = FormulaReference(token = token, cells = expanded, colorIndex = colorIdx++)
                }
            }
            return seen.values.toList()
        }
    }

    private data class ArgVal(
        val flat: List<CellValue>,
        val rows: Int = 1,
        val cols: Int = flat.size,
    ) {
        fun scalar(): CellValue = flat.firstOrNull() ?: CellValue.Empty
        fun at(r: Int, c: Int): CellValue? = if (r in 0 until rows && c in 0 until cols) flat[r * cols + c] else null
    }

    private fun evaluateInternal(address: String, visiting: MutableSet<String>): CellValue {
        val key = CellCoord.stripLocks(address)
        cache[key]?.let { return it }
        if (!visiting.add(key)) return CellValue.ErrorVal("#CYCLE!")

        val raw = cells[key]?.trim() ?: return CellValue.Empty
        val value = if (raw.isEmpty()) {
            CellValue.Empty
        } else if (raw.startsWith("=")) {
            val expr = raw.substring(1).trim()
            try {
                Parser(expr, visiting).parseExpression()
            } catch (e: FormulaException) {
                CellValue.ErrorVal(e.code)
            } catch (_: Exception) {
                CellValue.ErrorVal("#ERROR!")
            }
        } else {
            parseLiteral(raw)
        }
        visiting.remove(key)
        cache[key] = value
        return value
    }

    private fun parseLiteral(raw: String): CellValue {
        val t = raw.trim()
        if (t.endsWith("%")) {
            t.removeSuffix("%").trim().toDoubleOrNull()?.let { return CellValue.NumberVal(it / 100.0) }
        }
        t.toDoubleOrNull()?.let { return CellValue.NumberVal(it) }
        return when (t.uppercase()) {
            "TRUE" -> CellValue.BoolVal(true)
            "FALSE" -> CellValue.BoolVal(false)
            else -> CellValue.TextVal(raw)
        }
    }

    private class FormulaException(val code: String) : RuntimeException(code)

    private inner class Parser(
        private val input: String,
        private val visiting: MutableSet<String>,
    ) {
        private var pos = 0

        fun parseExpression(): CellValue {
            val res = parseComparison()
            skipSpaces()
            if (pos < input.length) throw FormulaException("#PARSE!")
            return res
        }

        private fun parseComparison(): CellValue {
            val left = parseConcat()
            skipSpaces()
            val op = matchAny(">=", "<=", "<>", "!=", "=", "<", ">") ?: return left
            val right = parseConcat()
            if (left is CellValue.ErrorVal) return left
            if (right is CellValue.ErrorVal) return right
            val lNum = left.asDoubleOrNull()
            val rNum = right.asDoubleOrNull()
            val cmp = if (lNum != null && rNum != null) {
                lNum.compareTo(rNum)
            } else {
                left.displayString().compareTo(right.displayString(), ignoreCase = true)
            }
            val result = when (op) {
                "=" -> cmp == 0
                "<>", "!=" -> cmp != 0
                "<" -> cmp < 0
                "<=" -> cmp <= 0
                ">" -> cmp > 0
                ">=" -> cmp >= 0
                else -> false
            }
            return CellValue.BoolVal(result)
        }

        private fun parseConcat(): CellValue {
            var left = parseAddSub()
            while (true) {
                skipSpaces()
                if (matchAny("&") == null) break
                val right = parseAddSub()
                if (left is CellValue.ErrorVal) return left
                if (right is CellValue.ErrorVal) return right
                left = CellValue.TextVal(left.displayString() + right.displayString())
            }
            return left
        }

        private fun parseAddSub(): CellValue {
            var left = parseMulDiv()
            while (true) {
                skipSpaces()
                val op = matchAny("+", "-") ?: break
                val right = parseMulDiv()
                left = binaryNumeric(left, right) { a, b -> if (op == "+") a + b else a - b }
            }
            return left
        }

        private fun parseMulDiv(): CellValue {
            var left = parsePower()
            while (true) {
                skipSpaces()
                val op = matchAny("*", "/") ?: break
                val right = parsePower()
                left = binaryNumeric(left, right) { a, b ->
                    if (op == "*") a * b else {
                        if (b == 0.0) throw FormulaException("#DIV/0!")
                        a / b
                    }
                }
            }
            return left
        }

        private fun parsePower(): CellValue {
            val left = parseUnary()
            skipSpaces()
            if (matchAny("^") != null) {
                val right = parsePower()
                return binaryNumeric(left, right) { a, b -> a.pow(b) }
            }
            return left
        }

        private fun parseUnary(): CellValue {
            skipSpaces()
            if (matchAny("-") != null) {
                val v = parseUnary()
                return unaryNumeric(v) { -it }
            }
            if (matchAny("+") != null) {
                return parseUnary()
            }
            return parsePostfix()
        }

        private fun parsePostfix(): CellValue {
            var v = parsePrimary()
            while (true) {
                skipSpaces()
                if (pos < input.length && input[pos] == '%') {
                    pos++
                    v = unaryNumeric(v) { it / 100.0 }
                } else break
            }
            return v
        }

        private fun parsePrimary(): CellValue {
            skipSpaces()
            if (pos >= input.length) throw FormulaException("#VALUE!")

            // Parentheses
            if (input[pos] == '(') {
                pos++
                val v = parseComparison()
                skipSpaces()
                if (pos >= input.length || input[pos] != ')') throw FormulaException("#PARSE!")
                pos++
                return v
            }

            // String literal (supports "" escaped quotes)
            if (input[pos] == '"') {
                pos++
                val sb = StringBuilder()
                while (pos < input.length) {
                    if (input[pos] == '"') {
                        if (pos + 1 < input.length && input[pos + 1] == '"') {
                            sb.append('"')
                            pos += 2
                        } else {
                            pos++
                            return CellValue.TextVal(sb.toString())
                        }
                    } else {
                        sb.append(input[pos++])
                    }
                }
                throw FormulaException("#PARSE!")
            }

            // Number literal (supports decimals & scientific notation like 1.5e-3)
            if (input[pos].isDigit() || input[pos] == '.') {
                val start = pos
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                    val saved = pos
                    pos++
                    if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                    val expStart = pos
                    while (pos < input.length && input[pos].isDigit()) pos++
                    if (pos == expStart) pos = saved
                }
                val num = input.substring(start, pos).toDoubleOrNull() ?: throw FormulaException("#VALUE!")
                return CellValue.NumberVal(num)
            }

            // Identifier: Function call, boolean, or cell reference (including $A$1!)
            if (input[pos].isLetter() || input[pos] == '$') {
                val start = pos
                while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_' || input[pos] == '$' || input[pos] == '.')) pos++
                val ident = input.substring(start, pos).uppercase()
                skipSpaces()

                // Function call
                if (pos < input.length && input[pos] == '(') {
                    pos++
                    val args = parseFunctionArgs()
                    return evalFunction(ident, args)
                }

                if (ident == "TRUE") return CellValue.BoolVal(true)
                if (ident == "FALSE") return CellValue.BoolVal(false)

                // Cell reference ($A$1 / A1)
                if (CellCoord.parseAddress(ident) != null) {
                    return evaluateInternal(ident, visiting)
                }
                throw FormulaException("#NAME?")
            }

            throw FormulaException("#VALUE!")
        }

        private fun parseFunctionArgs(): List<ArgVal> {
            val args = mutableListOf<ArgVal>()
            skipSpaces()
            if (pos < input.length && input[pos] == ')') {
                pos++
                return args
            }
            while (true) {
                skipSpaces()
                val savedPos = pos
                val rangeToken = tryReadRange()
                if (rangeToken != null) {
                    val rect = CellCoord.parseRangeRect(rangeToken)!!
                    val rows = rect[2] - rect[0] + 1
                    val cols = rect[3] - rect[1] + 1
                    val values = ArrayList<CellValue>(rows * cols)
                    for (r in rect[0]..rect[2]) {
                        for (c in rect[1]..rect[3]) {
                            values.add(evaluateInternal(CellCoord.toAddress(r, c), visiting))
                        }
                    }
                    args.add(ArgVal(values, rows, cols))
                } else {
                    pos = savedPos
                    val v = try {
                        parseComparison()
                    } catch (e: FormulaException) {
                        CellValue.ErrorVal(e.code)
                    }
                    args.add(ArgVal(listOf(v), 1, 1))
                }
                skipSpaces()
                if (pos < input.length && input[pos] == ',') {
                    pos++
                } else if (pos < input.length && input[pos] == ')') {
                    pos++
                    break
                } else {
                    throw FormulaException("#PARSE!")
                }
            }
            return args
        }

        private fun tryReadRange(): String? {
            val start = pos
            while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == ':' || input[pos] == '$')) pos++
            val token = input.substring(start, pos).uppercase()
            if (':' in token && CellCoord.parseRangeRect(token) != null) {
                return token
            }
            return null
        }

        private fun evalFunction(name: String, args: List<ArgVal>): CellValue {
            // Error-handling & info functions inspect errors directly
            when (name) {
                "IFERROR" -> {
                    val first = args.getOrNull(0)?.scalar() ?: CellValue.Empty
                    return if (first is CellValue.ErrorVal) args.getOrNull(1)?.scalar() ?: CellValue.Empty else first
                }
                "IFNA" -> {
                    val first = args.getOrNull(0)?.scalar() ?: CellValue.Empty
                    return if (first is CellValue.ErrorVal && first.code == "#N/A") args.getOrNull(1)?.scalar() ?: CellValue.Empty else first
                }
                "ISERROR" -> return CellValue.BoolVal(args.getOrNull(0)?.scalar() is CellValue.ErrorVal)
                "ISBLANK" -> return CellValue.BoolVal(args.getOrNull(0)?.scalar() is CellValue.Empty)
                "ISNUMBER" -> return CellValue.BoolVal(args.getOrNull(0)?.scalar() is CellValue.NumberVal)
                "ISTEXT" -> return CellValue.BoolVal(args.getOrNull(0)?.scalar() is CellValue.TextVal)
            }

            val flat = args.flatMap { it.flat }
            // Propagate errors for normal functions (except IF/IFS/CHOOSE which branch)
            if (name !in setOf("IF", "IFS", "CHOOSE")) {
                flat.firstOrNull { it is CellValue.ErrorVal }?.let { return it }
            }
            val numbers = flat.mapNotNull { it.asDoubleOrNull() }

            return when (name) {
                // Math & Trig
                "SUM" -> CellValue.NumberVal(numbers.sum())
                "PRODUCT" -> CellValue.NumberVal(if (numbers.isEmpty()) 0.0 else numbers.fold(1.0) { acc, v -> acc * v })
                "ABS" -> CellValue.NumberVal(abs(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "SIGN" -> CellValue.NumberVal(sign(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "SQRT" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    if (v < 0) CellValue.ErrorVal("#NUM!") else CellValue.NumberVal(sqrt(v))
                }
                "POWER" -> {
                    val a = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val b = numbers.getOrNull(1) ?: throw FormulaException("#VALUE!")
                    CellValue.NumberVal(a.pow(b))
                }
                "MOD" -> {
                    val a = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val b = numbers.getOrNull(1) ?: throw FormulaException("#VALUE!")
                    if (b == 0.0) CellValue.ErrorVal("#DIV/0!") else CellValue.NumberVal(a - b * floor(a / b))
                }
                "INT" -> CellValue.NumberVal(floor(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "FLOOR" -> CellValue.NumberVal(floor(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "CEIL", "CEILING" -> CellValue.NumberVal(ceil(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "ROUND" -> {
                    val v = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val digits = numbers.getOrNull(1)?.toInt() ?: 0
                    val factor = 10.0.pow(digits)
                    CellValue.NumberVal(round(v * factor) / factor)
                }
                "ROUNDUP" -> {
                    val v = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val digits = numbers.getOrNull(1)?.toInt() ?: 0
                    val factor = 10.0.pow(digits)
                    CellValue.NumberVal(if (v >= 0) ceil(v * factor) / factor else floor(v * factor) / factor)
                }
                "ROUNDDOWN" -> {
                    val v = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val digits = numbers.getOrNull(1)?.toInt() ?: 0
                    val factor = 10.0.pow(digits)
                    CellValue.NumberVal(if (v >= 0) floor(v * factor) / factor else ceil(v * factor) / factor)
                }
                "PI" -> CellValue.NumberVal(PI)
                "SIN" -> CellValue.NumberVal(sin(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "COS" -> CellValue.NumberVal(cos(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "TAN" -> CellValue.NumberVal(tan(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))
                "LN" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    if (v <= 0) CellValue.ErrorVal("#NUM!") else CellValue.NumberVal(ln(v))
                }
                "LOG10" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    if (v <= 0) CellValue.ErrorVal("#NUM!") else CellValue.NumberVal(log10(v))
                }
                "LOG" -> {
                    val v = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val base = numbers.getOrNull(1) ?: 10.0
                    if (v <= 0 || base <= 0 || base == 1.0) CellValue.ErrorVal("#NUM!") else CellValue.NumberVal(ln(v) / ln(base))
                }
                "EXP" -> CellValue.NumberVal(exp(numbers.firstOrNull() ?: throw FormulaException("#VALUE!")))

                // Statistical
                "AVERAGE", "AVG" -> if (numbers.isEmpty()) CellValue.ErrorVal("#DIV/0!") else CellValue.NumberVal(numbers.average())
                "MIN" -> CellValue.NumberVal(numbers.minOrNull() ?: 0.0)
                "MAX" -> CellValue.NumberVal(numbers.maxOrNull() ?: 0.0)
                "COUNT" -> CellValue.NumberVal(numbers.size.toDouble())
                "COUNTA" -> CellValue.NumberVal(flat.count { it !is CellValue.Empty && it.displayString().isNotEmpty() }.toDouble())
                "COUNTBLANK" -> CellValue.NumberVal(flat.count { it is CellValue.Empty || it.displayString().isEmpty() }.toDouble())
                "MEDIAN" -> {
                    if (numbers.isEmpty()) CellValue.ErrorVal("#NUM!")
                    else {
                        val sorted = numbers.sorted()
                        val mid = sorted.size / 2
                        val med = if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
                        CellValue.NumberVal(med)
                    }
                }
                "STDEV", "STDEV.S" -> {
                    if (numbers.size < 2) CellValue.ErrorVal("#DIV/0!")
                    else {
                        val avg = numbers.average()
                        val variance = numbers.sumOf { (it - avg) * (it - avg) } / (numbers.size - 1)
                        CellValue.NumberVal(sqrt(variance))
                    }
                }
                "VAR", "VAR.S" -> {
                    if (numbers.size < 2) CellValue.ErrorVal("#DIV/0!")
                    else {
                        val avg = numbers.average()
                        CellValue.NumberVal(numbers.sumOf { (it - avg) * (it - avg) } / (numbers.size - 1))
                    }
                }
                "LARGE" -> {
                    val rangeNums = args.getOrNull(0)?.flat?.mapNotNull { it.asDoubleOrNull() }?.sortedDescending().orEmpty()
                    val k = args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1
                    rangeNums.getOrNull(k - 1)?.let { CellValue.NumberVal(it) } ?: CellValue.ErrorVal("#NUM!")
                }
                "SMALL" -> {
                    val rangeNums = args.getOrNull(0)?.flat?.mapNotNull { it.asDoubleOrNull() }?.sorted().orEmpty()
                    val k = args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1
                    rangeNums.getOrNull(k - 1)?.let { CellValue.NumberVal(it) } ?: CellValue.ErrorVal("#NUM!")
                }
                "RANK" -> {
                    val target = args.getOrNull(0)?.scalar()?.asDoubleOrNull() ?: return CellValue.ErrorVal("#VALUE!")
                    val rangeNums = args.getOrNull(1)?.flat?.mapNotNull { it.asDoubleOrNull() }.orEmpty()
                    val asc = (args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: 0) != 0
                    val rank = if (asc) rangeNums.count { it < target } + 1 else rangeNums.count { it > target } + 1
                    CellValue.NumberVal(rank.toDouble())
                }
                "SUMIF" -> {
                    val range = args.getOrNull(0)?.flat.orEmpty()
                    val criteria = args.getOrNull(1)?.scalar()?.displayString().orEmpty()
                    val sumRange = args.getOrNull(2)?.flat ?: range
                    var total = 0.0
                    range.forEachIndexed { idx, cv ->
                        if (matchesCriteria(cv, criteria)) {
                            total += sumRange.getOrNull(idx)?.asDoubleOrNull() ?: 0.0
                        }
                    }
                    CellValue.NumberVal(total)
                }
                "AVERAGEIF" -> {
                    val range = args.getOrNull(0)?.flat.orEmpty()
                    val criteria = args.getOrNull(1)?.scalar()?.displayString().orEmpty()
                    val avgRange = args.getOrNull(2)?.flat ?: range
                    var total = 0.0
                    var cnt = 0
                    range.forEachIndexed { idx, cv ->
                        if (matchesCriteria(cv, criteria)) {
                            avgRange.getOrNull(idx)?.asDoubleOrNull()?.let {
                                total += it
                                cnt++
                            }
                        }
                    }
                    if (cnt == 0) CellValue.ErrorVal("#DIV/0!") else CellValue.NumberVal(total / cnt)
                }
                "COUNTIF" -> {
                    val range = args.getOrNull(0)?.flat.orEmpty()
                    val criteria = args.getOrNull(1)?.scalar()?.displayString().orEmpty()
                    CellValue.NumberVal(range.count { matchesCriteria(it, criteria) }.toDouble())
                }

                // Logical
                "IF" -> {
                    val cond = args.getOrNull(0)?.scalar() ?: throw FormulaException("#VALUE!")
                    if (cond is CellValue.ErrorVal) return cond
                    if (isTruthy(cond)) args.getOrNull(1)?.scalar() ?: CellValue.BoolVal(true)
                    else args.getOrNull(2)?.scalar() ?: CellValue.BoolVal(false)
                }
                "IFS" -> {
                    var i = 0
                    while (i + 1 < args.size) {
                        val cond = args[i].scalar()
                        if (cond is CellValue.ErrorVal) return cond
                        if (isTruthy(cond)) return args[i + 1].scalar()
                        i += 2
                    }
                    CellValue.ErrorVal("#N/A")
                }
                "CHOOSE" -> {
                    val idx = args.getOrNull(0)?.scalar()?.asDoubleOrNull()?.toInt() ?: return CellValue.ErrorVal("#VALUE!")
                    args.getOrNull(idx)?.scalar() ?: CellValue.ErrorVal("#VALUE!")
                }
                "AND" -> CellValue.BoolVal(flat.all(::isTruthy))
                "OR" -> CellValue.BoolVal(flat.any(::isTruthy))
                "XOR" -> CellValue.BoolVal(flat.count(::isTruthy) % 2 == 1)
                "NOT" -> CellValue.BoolVal(!isTruthy(flat.firstOrNull() ?: throw FormulaException("#VALUE!")))

                // Lookup & Reference (GridCraft / Excel core!)
                "VLOOKUP" -> {
                    val lookup = args.getOrNull(0)?.scalar() ?: return CellValue.ErrorVal("#N/A")
                    val table = args.getOrNull(1) ?: return CellValue.ErrorVal("#N/A")
                    val colIdx = (args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    val approx = args.getOrNull(3)?.scalar()?.let { isTruthy(it) } ?: true
                    if (colIdx !in 0 until table.cols) return CellValue.ErrorVal("#REF!")
                    for (r in 0 until table.rows) {
                        val keyCell = table.at(r, 0) ?: continue
                        if (valuesEqual(keyCell, lookup)) {
                            return table.at(r, colIdx) ?: CellValue.Empty
                        }
                    }
                    if (approx) {
                        val targetNum = lookup.asDoubleOrNull()
                        if (targetNum != null) {
                            var bestRow = -1
                            var bestVal = Double.NEGATIVE_INFINITY
                            for (r in 0 until table.rows) {
                                val v = table.at(r, 0)?.asDoubleOrNull() ?: continue
                                if (v <= targetNum && v >= bestVal) {
                                    bestVal = v; bestRow = r
                                }
                            }
                            if (bestRow != -1) return table.at(bestRow, colIdx) ?: CellValue.Empty
                        }
                    }
                    CellValue.ErrorVal("#N/A")
                }
                "HLOOKUP" -> {
                    val lookup = args.getOrNull(0)?.scalar() ?: return CellValue.ErrorVal("#N/A")
                    val table = args.getOrNull(1) ?: return CellValue.ErrorVal("#N/A")
                    val rowIdx = (args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    if (rowIdx !in 0 until table.rows) return CellValue.ErrorVal("#REF!")
                    for (c in 0 until table.cols) {
                        val keyCell = table.at(0, c) ?: continue
                        if (valuesEqual(keyCell, lookup)) {
                            return table.at(rowIdx, c) ?: CellValue.Empty
                        }
                    }
                    CellValue.ErrorVal("#N/A")
                }
                "XLOOKUP" -> {
                    val lookup = args.getOrNull(0)?.scalar() ?: return CellValue.ErrorVal("#N/A")
                    val lookupArr = args.getOrNull(1)?.flat.orEmpty()
                    val returnArr = args.getOrNull(2)?.flat.orEmpty()
                    val ifNotFound = args.getOrNull(3)?.scalar() ?: CellValue.ErrorVal("#N/A")
                    val idx = lookupArr.indexOfFirst { valuesEqual(it, lookup) }
                    if (idx != -1 && idx < returnArr.size) returnArr[idx] else ifNotFound
                }
                "INDEX" -> {
                    val arr = args.getOrNull(0) ?: return CellValue.ErrorVal("#REF!")
                    val rIdx = (args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    val cIdx = (args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    arr.at(rIdx, cIdx) ?: CellValue.ErrorVal("#REF!")
                }
                "MATCH" -> {
                    val lookup = args.getOrNull(0)?.scalar() ?: return CellValue.ErrorVal("#N/A")
                    val arr = args.getOrNull(1)?.flat.orEmpty()
                    val idx = arr.indexOfFirst { valuesEqual(it, lookup) }
                    if (idx != -1) CellValue.NumberVal((idx + 1).toDouble()) else CellValue.ErrorVal("#N/A")
                }

                // Text
                "CONCAT", "CONCATENATE" -> CellValue.TextVal(flat.joinToString("") { it.displayString() })
                "TEXTJOIN" -> {
                    val delim = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val ignoreEmpty = args.getOrNull(1)?.scalar()?.let { isTruthy(it) } ?: true
                    val parts = args.drop(2).flatMap { it.flat }.map { it.displayString() }
                        .filter { !ignoreEmpty || it.isNotEmpty() }
                    CellValue.TextVal(parts.joinToString(delim))
                }
                "LEN" -> CellValue.NumberVal((flat.firstOrNull()?.displayString()?.length ?: 0).toDouble())
                "UPPER" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.uppercase().orEmpty())
                "LOWER" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.lowercase().orEmpty())
                "TRIM" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.trim().orEmpty())
                "LEFT" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val n = args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1
                    CellValue.TextVal(s.take(n.coerceAtLeast(0)))
                }
                "RIGHT" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val n = args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1
                    CellValue.TextVal(s.takeLast(n.coerceAtLeast(0)))
                }
                "MID" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val start1 = (args.getOrNull(1)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    val len = args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: s.length
                    if (start1 < 0 || len < 0) CellValue.ErrorVal("#VALUE!")
                    else CellValue.TextVal(s.drop(start1).take(len))
                }
                "SUBSTITUTE" -> {
                    val text = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val oldTxt = args.getOrNull(1)?.scalar()?.displayString().orEmpty()
                    val newTxt = args.getOrNull(2)?.scalar()?.displayString().orEmpty()
                    CellValue.TextVal(if (oldTxt.isEmpty()) text else text.replace(oldTxt, newTxt))
                }
                "FIND", "SEARCH" -> {
                    val needle = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    val hay = args.getOrNull(1)?.scalar()?.displayString().orEmpty()
                    val start1 = (args.getOrNull(2)?.scalar()?.asDoubleOrNull()?.toInt() ?: 1) - 1
                    val idx = hay.indexOf(needle, startIndex = start1.coerceAtLeast(0), ignoreCase = name == "SEARCH")
                    if (idx == -1) CellValue.ErrorVal("#VALUE!") else CellValue.NumberVal((idx + 1).toDouble())
                }
                "VALUE" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty().trim().replace(",", "")
                    s.toDoubleOrNull()?.let { CellValue.NumberVal(it) } ?: CellValue.ErrorVal("#VALUE!")
                }

                // Date
                "TODAY" -> CellValue.TextVal(LocalDate.now().toString())
                "NOW" -> CellValue.TextVal(LocalDateTime.now().withNano(0).toString())
                "YEAR" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    runCatching { LocalDate.parse(s.take(10)).year.toDouble() }.getOrNull()?.let { CellValue.NumberVal(it) }
                        ?: CellValue.ErrorVal("#VALUE!")
                }
                "MONTH" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    runCatching { LocalDate.parse(s.take(10)).monthValue.toDouble() }.getOrNull()?.let { CellValue.NumberVal(it) }
                        ?: CellValue.ErrorVal("#VALUE!")
                }
                "DAY" -> {
                    val s = args.getOrNull(0)?.scalar()?.displayString().orEmpty()
                    runCatching { LocalDate.parse(s.take(10)).dayOfMonth.toDouble() }.getOrNull()?.let { CellValue.NumberVal(it) }
                        ?: CellValue.ErrorVal("#VALUE!")
                }
                else -> CellValue.ErrorVal("#NAME?")
            }
        }

        private fun valuesEqual(a: CellValue, b: CellValue): Boolean {
            val an = a.asDoubleOrNull()
            val bn = b.asDoubleOrNull()
            if (an != null && bn != null) return abs(an - bn) < 1e-9
            return a.displayString().equals(b.displayString(), ignoreCase = true)
        }

        private fun isTruthy(v: CellValue): Boolean = when (v) {
            is CellValue.BoolVal -> v.value
            is CellValue.NumberVal -> v.value != 0.0
            is CellValue.TextVal -> v.value.isNotEmpty()
            else -> false
        }

        private fun matchesCriteria(v: CellValue, criteria: String): Boolean {
            val c = criteria.trim()
            val num = v.asDoubleOrNull()
            val ops = listOf(">=", "<=", "<>", "!=", ">", "<", "=")
            for (op in ops) {
                if (c.startsWith(op)) {
                    val rhs = c.removePrefix(op).trim()
                    val rhsNum = rhs.toDoubleOrNull()
                    if (num != null && rhsNum != null) {
                        return when (op) {
                            ">=" -> num >= rhsNum
                            "<=" -> num <= rhsNum
                            "<>", "!=" -> num != rhsNum
                            ">" -> num > rhsNum
                            "<" -> num < rhsNum
                            "=" -> num == rhsNum
                            else -> false
                        }
                    }
                    val lhsStr = v.displayString()
                    return when (op) {
                        "=" -> lhsStr.equals(rhs, ignoreCase = true)
                        "<>", "!=" -> !lhsStr.equals(rhs, ignoreCase = true)
                        else -> false
                    }
                }
            }
            val cNum = c.toDoubleOrNull()
            return if (num != null && cNum != null) num == cNum else v.displayString().equals(c, ignoreCase = true)
        }

        private fun binaryNumeric(a: CellValue, b: CellValue, op: (Double, Double) -> Double): CellValue {
            if (a is CellValue.ErrorVal) return a
            if (b is CellValue.ErrorVal) return b
            val an = if (a is CellValue.Empty) 0.0 else a.asDoubleOrNull() ?: throw FormulaException("#VALUE!")
            val bn = if (b is CellValue.Empty) 0.0 else b.asDoubleOrNull() ?: throw FormulaException("#VALUE!")
            return CellValue.NumberVal(op(an, bn))
        }

        private fun unaryNumeric(a: CellValue, op: (Double) -> Double): CellValue {
            if (a is CellValue.ErrorVal) return a
            val an = if (a is CellValue.Empty) 0.0 else a.asDoubleOrNull() ?: throw FormulaException("#VALUE!")
            return CellValue.NumberVal(op(an))
        }

        private fun skipSpaces() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun matchAny(vararg tokens: String): String? {
            for (t in tokens) {
                if (input.startsWith(t, pos)) {
                    pos += t.length
                    return t
                }
            }
            return null
        }
    }
}

/**
 * GridCraft-inspired structural spreadsheet operations:
 * - Row-aligned numeric-aware column sorting (preserving frozen header row)
 * - Row / Column insertion & deletion with automatic formula reference shifting
 * - Fast AutoFilter row filtering
 */
object GridOperations {
    private val refShiftRegex = Regex("(\\$?)([A-Z]+)(\\$?)([1-9][0-9]*)")

    fun sortByColumn(
        doc: GridDocument,
        col: Int,
        ascending: Boolean,
        preserveHeader: Boolean = true,
    ): GridDocument {
        val startRow = if (preserveHeader) maxOf(1, doc.frozenRows) else 0
        val evaluated = FormulaEngine(doc.cells).evaluateAll()

        // Find last populated row
        var lastPopulatedRow = -1
        for (addr in doc.cells.keys) {
            val (r, _) = CellCoord.parseAddress(addr) ?: continue
            if (r > lastPopulatedRow) lastPopulatedRow = r
        }
        if (lastPopulatedRow <= startRow) return doc

        val rowIndices = (startRow..lastPopulatedRow).toList()
        val sortedIndices = rowIndices.sortedWith { rA, rB ->
            val aVal = evaluated[CellCoord.toAddress(rA, col)] ?: CellValue.Empty
            val bVal = evaluated[CellCoord.toAddress(rB, col)] ?: CellValue.Empty
            // Always push empty cells to the bottom
            val aEmpty = aVal is CellValue.Empty || aVal.displayString().isBlank()
            val bEmpty = bVal is CellValue.Empty || bVal.displayString().isBlank()
            if (aEmpty && bEmpty) return@sortedWith 0
            if (aEmpty) return@sortedWith 1
            if (bEmpty) return@sortedWith -1

            val an = aVal.asDoubleOrNull()
            val bn = bVal.asDoubleOrNull()
            val cmp = if (an != null && bn != null) {
                an.compareTo(bn)
            } else {
                aVal.displayString().compareTo(bVal.displayString(), ignoreCase = true)
            }
            if (ascending) cmp else -cmp
        }

        val nextCells = doc.cells.toMutableMap()
        val nextStyles = doc.cellStyles.toMutableMap()
        // Clear old rows in [startRow..lastPopulatedRow]
        for (r in startRow..lastPopulatedRow) {
            for (c in 0 until doc.colCount) {
                val addr = CellCoord.toAddress(r, c)
                nextCells.remove(addr)
                nextStyles.remove(addr)
            }
        }
        // Write sorted rows back with aligned styles
        sortedIndices.forEachIndexed { idx, oldRow ->
            val newRow = startRow + idx
            for (c in 0 until doc.colCount) {
                val oldAddr = CellCoord.toAddress(oldRow, c)
                val newAddr = CellCoord.toAddress(newRow, c)
                doc.cells[oldAddr]?.let { nextCells[newAddr] = it }
                doc.cellStyles[oldAddr]?.let { nextStyles[newAddr] = it }
            }
        }
        return doc.copy(cells = nextCells, cellStyles = nextStyles)
    }

    fun insertRowAt(doc: GridDocument, atRow: Int): GridDocument {
        val nextCells = linkedMapOf<String, String>()
        val nextStyles = linkedMapOf<String, CellStyle>()
        for ((addr, raw) in doc.cells) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            val newR = if (r >= atRow) r + 1 else r
            nextCells[CellCoord.toAddress(newR, c)] = shiftFormulaRefs(raw, rowThreshold = atRow, rowDelta = 1, colThreshold = Int.MAX_VALUE, colDelta = 0)
        }
        for ((addr, st) in doc.cellStyles) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            val newR = if (r >= atRow) r + 1 else r
            nextStyles[CellCoord.toAddress(newR, c)] = st
        }
        return doc.copy(rowCount = doc.rowCount + 1, cells = nextCells, cellStyles = nextStyles)
    }

    fun deleteRowAt(doc: GridDocument, atRow: Int): GridDocument {
        if (doc.rowCount <= 1) return doc
        val nextCells = linkedMapOf<String, String>()
        val nextStyles = linkedMapOf<String, CellStyle>()
        for ((addr, raw) in doc.cells) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            if (r == atRow) continue
            val newR = if (r > atRow) r - 1 else r
            nextCells[CellCoord.toAddress(newR, c)] = shiftFormulaRefs(raw, rowThreshold = atRow + 1, rowDelta = -1, colThreshold = Int.MAX_VALUE, colDelta = 0)
        }
        for ((addr, st) in doc.cellStyles) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            if (r == atRow) continue
            val newR = if (r > atRow) r - 1 else r
            nextStyles[CellCoord.toAddress(newR, c)] = st
        }
        return doc.copy(rowCount = (doc.rowCount - 1).coerceAtLeast(1), cells = nextCells, cellStyles = nextStyles)
    }

    fun insertColAt(doc: GridDocument, atCol: Int): GridDocument {
        val nextCells = linkedMapOf<String, String>()
        val nextStyles = linkedMapOf<String, CellStyle>()
        val nextWidths = linkedMapOf<Int, Float>()
        for ((addr, raw) in doc.cells) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            val newC = if (c >= atCol) c + 1 else c
            nextCells[CellCoord.toAddress(r, newC)] = shiftFormulaRefs(raw, rowThreshold = Int.MAX_VALUE, rowDelta = 0, colThreshold = atCol, colDelta = 1)
        }
        for ((addr, st) in doc.cellStyles) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            val newC = if (c >= atCol) c + 1 else c
            nextStyles[CellCoord.toAddress(r, newC)] = st
        }
        for ((c, w) in doc.columnWidths) {
            nextWidths[if (c >= atCol) c + 1 else c] = w
        }
        return doc.copy(colCount = doc.colCount + 1, cells = nextCells, cellStyles = nextStyles, columnWidths = nextWidths)
    }

    fun deleteColAt(doc: GridDocument, atCol: Int): GridDocument {
        if (doc.colCount <= 1) return doc
        val nextCells = linkedMapOf<String, String>()
        val nextStyles = linkedMapOf<String, CellStyle>()
        val nextWidths = linkedMapOf<Int, Float>()
        for ((addr, raw) in doc.cells) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            if (c == atCol) continue
            val newC = if (c > atCol) c - 1 else c
            nextCells[CellCoord.toAddress(r, newC)] = shiftFormulaRefs(raw, rowThreshold = Int.MAX_VALUE, rowDelta = 0, colThreshold = atCol + 1, colDelta = -1)
        }
        for ((addr, st) in doc.cellStyles) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            if (c == atCol) continue
            val newC = if (c > atCol) c - 1 else c
            nextStyles[CellCoord.toAddress(r, newC)] = st
        }
        for ((c, w) in doc.columnWidths) {
            if (c == atCol) continue
            nextWidths[if (c > atCol) c - 1 else c] = w
        }
        return doc.copy(colCount = (doc.colCount - 1).coerceAtLeast(1), cells = nextCells, cellStyles = nextStyles, columnWidths = nextWidths)
    }

    fun filterVisibleRows(
        doc: GridDocument,
        evaluated: Map<String, CellValue>,
        query: String,
    ): List<Int> {
        val q = query.trim()
        if (q.isEmpty()) return (0 until doc.rowCount).toList()
        val keepHeader = doc.frozenRows.coerceAtLeast(0)
        return (0 until doc.rowCount).filter { r ->
            if (r < keepHeader) true
            else (0 until doc.colCount).any { c ->
                val addr = CellCoord.toAddress(r, c)
                val raw = doc.cells[addr].orEmpty()
                val disp = evaluated[addr]?.displayString().orEmpty()
                raw.contains(q, ignoreCase = true) || disp.contains(q, ignoreCase = true)
            }
        }
    }

    private fun shiftFormulaRefs(
        raw: String,
        rowThreshold: Int,
        rowDelta: Int,
        colThreshold: Int,
        colDelta: Int,
    ): String {
        if (!raw.trimStart().startsWith("=")) return raw
        return refShiftRegex.replace(raw) { m ->
            val colLock = m.groupValues[1]
            val colName = m.groupValues[2]
            val rowLock = m.groupValues[3]
            val row1 = m.groupValues[4].toIntOrNull() ?: return@replace m.value
            val cIdx = CellCoord.colNameToIndex(colName)
            val rIdx = row1 - 1
            val newC = if (cIdx >= colThreshold) (cIdx + colDelta).coerceAtLeast(0) else cIdx
            val newR = if (rIdx >= rowThreshold) (rIdx + rowDelta).coerceAtLeast(0) else rIdx
            "$colLock${CellCoord.colIndexToName(newC)}$rowLock${newR + 1}"
        }
    }
}

object GridCodec {
    val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(doc: GridDocument): String = json.encodeToString(doc)

    fun decode(raw: String): GridDocument {
        if (raw.isBlank()) return GridDocument()
        return json.decodeFromString(raw)
    }

    fun exportCsv(doc: GridDocument, evaluateFormulas: Boolean = true): String {
        val engine = if (evaluateFormulas) FormulaEngine(doc.cells) else null
        val sb = StringBuilder()
        var maxRow = 0
        var maxCol = 0
        for (addr in doc.cells.keys) {
            val (r, c) = CellCoord.parseAddress(addr) ?: continue
            if (r > maxRow) maxRow = r
            if (c > maxCol) maxCol = c
        }
        for (r in 0..maxRow) {
            val rowVals = (0..maxCol).map { c ->
                val addr = CellCoord.toAddress(r, c)
                val fmt = doc.cellStyles[addr]?.numberFormat ?: NumberFormat.GENERAL
                val v = if (engine != null) engine.evaluate(addr).displayString(fmt) else (doc.cells[addr] ?: "")
                if (v.contains(',') || v.contains('"') || v.contains('\n')) {
                    "\"${v.replace("\"", "\"\"")}\""
                } else {
                    v
                }
            }
            sb.appendLine(rowVals.joinToString(","))
        }
        return sb.toString()
    }

    fun importCsv(csvText: String): GridDocument {
        val rows = parseCsvRows(csvText)
        val cells = linkedMapOf<String, String>()
        var maxCols = 0
        rows.forEachIndexed { r, row ->
            if (row.size > maxCols) maxCols = row.size
            row.forEachIndexed { c, value ->
                val clean = value.trim()
                if (clean.isNotEmpty()) {
                    cells[CellCoord.toAddress(r, c)] = clean
                }
            }
        }
        return GridDocument(
            rowCount = maxOf(30, rows.size + 5),
            colCount = maxOf(12, maxCols + 2),
            cells = cells,
        )
    }

    private fun parseCsvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < text.length && text[i + 1] == '"') {
                            cell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' || ch == '\t' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                }
                ch == '\r' -> Unit
                ch == '\n' -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                    if (currentRow.any { it.isNotBlank() }) rows.add(currentRow.toList())
                    currentRow.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString())
            if (currentRow.any { it.isNotBlank() }) rows.add(currentRow.toList())
        }
        return rows
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun fetchUrlDataSource(url: String): Result<GridDocument> = runCatching {
        val req = Request.Builder().url(url).get().build()
        val body = httpClient.newCall(req).execute().use { resp ->
            check(resp.code in 200..299) { "HTTP ${resp.code}" }
            resp.body?.string().orEmpty()
        }
        val trimmed = body.trim()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            val parsed = json.parseToJsonElement(trimmed)
            val arr = when (parsed) {
                is JsonArray -> parsed
                is JsonObject -> parsed.values.firstOrNull { it is JsonArray } as? JsonArray
                    ?: JsonArray(listOf(parsed))
                else -> error("不支持的 JSON 格式")
            }
            val headers = linkedSetOf<String>()
            val objRows = arr.mapNotNull { it as? JsonObject }
            objRows.forEach { obj -> headers.addAll(obj.keys) }
            val headerList = headers.toList()
            val cells = linkedMapOf<String, String>()
            headerList.forEachIndexed { c, h -> cells[CellCoord.toAddress(0, c)] = h }
            objRows.forEachIndexed { idx, obj ->
                val r = idx + 1
                headerList.forEachIndexed { c, h ->
                    val v = obj[h]
                    val str = when (v) {
                        is JsonPrimitive -> v.content
                        null -> ""
                        else -> v.toString()
                    }
                    if (str.isNotEmpty()) cells[CellCoord.toAddress(r, c)] = str
                }
            }
            GridDocument(
                rowCount = maxOf(30, objRows.size + 6),
                colCount = maxOf(12, headerList.size + 2),
                cells = cells,
            )
        } else {
            importCsv(body)
        }
    }
}
