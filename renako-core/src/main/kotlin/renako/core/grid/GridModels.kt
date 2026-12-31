package renako.core.grid

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/**
 * 算表 (Grid) — Excel-style spreadsheet document with formula support.
 */
@Serializable
data class GridDocument(
    val rowCount: Int = 30,
    val colCount: Int = 12,
    val cells: Map<String, String> = emptyMap(), // key like "A1", value raw string or "=SUM(A1:A5)"
    val columnWidths: Map<Int, Float> = emptyMap(),
)

sealed class CellValue {
    data object Empty : CellValue()
    data class NumberVal(val value: Double) : CellValue()
    data class TextVal(val value: String) : CellValue()
    data class BoolVal(val value: Boolean) : CellValue()
    data class ErrorVal(val code: String) : CellValue()

    fun displayString(): String = when (this) {
        is Empty -> ""
        is NumberVal -> {
            if (value == value.toLong().toDouble() && abs(value) < 1e15) {
                value.toLong().toString()
            } else {
                "%.6f".format(value).trimEnd('0').trimEnd('.')
            }
        }
        is TextVal -> value
        is BoolVal -> if (value) "TRUE" else "FALSE"
        is ErrorVal -> code
    }

    fun asDoubleOrNull(): Double? = when (this) {
        is NumberVal -> value
        is BoolVal -> if (value) 1.0 else 0.0
        is TextVal -> value.toDoubleOrNull()
        else -> null
    }
}

object CellCoord {
    private val refRegex = Regex("^([A-Z]+)([1-9][0-9]*)$")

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
}

/**
 * Recursive-descent Excel-like formula evaluator.
 * Supports:
 * - Arithmetic: +, -, *, /, ^, parentheses, unary minus
 * - Comparisons: =, !=, <>, <, <=, >, >=
 * - Cell references (A1) & ranges (A1:C5)
 * - Functions: SUM, AVERAGE (AVG), MIN, MAX, COUNT, IF, ROUND, ABS, CONCAT
 * - Cycle detection (#CYCLE!) and division by zero (#DIV/0!)
 */
class FormulaEngine(
    private val cells: Map<String, String>,
) {
    private val cache = mutableMapOf<String, CellValue>()

    fun evaluate(address: String): CellValue {
        val key = address.uppercase()
        cache[key]?.let { return it }
        val result = evaluateInternal(key, mutableSetOf())
        cache[key] = result
        return result
    }

    fun evaluateAll(): Map<String, CellValue> {
        cells.keys.forEach { evaluate(it) }
        return cache.toMap()
    }

    private fun evaluateInternal(address: String, visiting: MutableSet<String>): CellValue {
        val key = address.uppercase()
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
            raw.toDoubleOrNull()?.let { CellValue.NumberVal(it) }
                ?: when (raw.uppercase()) {
                    "TRUE" -> CellValue.BoolVal(true)
                    "FALSE" -> CellValue.BoolVal(false)
                    else -> CellValue.TextVal(raw)
                }
        }
        visiting.remove(key)
        cache[key] = value
        return value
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
            var left = parseAddSub()
            skipSpaces()
            val op = matchAny(">=", "<=", "<>", "!=", "=", "<", ">") ?: return left
            val right = parseAddSub()
            if (left is CellValue.ErrorVal) return left
            if (right is CellValue.ErrorVal) return right
            val lNum = left.asDoubleOrNull()
            val rNum = right.asDoubleOrNull()
            val cmp = if (lNum != null && rNum != null) {
                lNum.compareTo(rNum)
            } else {
                left.displayString().compareTo(right.displayString())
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
            var left = parseUnary()
            skipSpaces()
            if (matchAny("^") != null) {
                val right = parsePower()
                left = binaryNumeric(left, right) { a, b -> a.pow(b) }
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
            return parsePrimary()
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

            // String literal
            if (input[pos] == '"') {
                pos++
                val start = pos
                while (pos < input.length && input[pos] != '"') pos++
                if (pos >= input.length) throw FormulaException("#PARSE!")
                val str = input.substring(start, pos)
                pos++
                return CellValue.TextVal(str)
            }

            // Number literal
            if (input[pos].isDigit() || input[pos] == '.') {
                val start = pos
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                val num = input.substring(start, pos).toDoubleOrNull() ?: throw FormulaException("#VALUE!")
                return CellValue.NumberVal(num)
            }

            // Identifier: Function call, boolean, or cell reference
            if (input[pos].isLetter()) {
                val start = pos
                while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) pos++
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

                // Cell reference
                if (CellCoord.parseAddress(ident) != null) {
                    return evaluateInternal(ident, visiting)
                }
                throw FormulaException("#NAME?")
            }

            throw FormulaException("#VALUE!")
        }

        private fun parseFunctionArgs(): List<List<CellValue>> {
            val args = mutableListOf<List<CellValue>>()
            skipSpaces()
            if (pos < input.length && input[pos] == ')') {
                pos++
                return args
            }
            while (true) {
                skipSpaces()
                // Check for cell range like A1:B5
                val savedPos = pos
                val rangeToken = tryReadRange()
                if (rangeToken != null) {
                    val values = CellCoord.expandRange(rangeToken).map { evaluateInternal(it, visiting) }
                    args.add(values)
                } else {
                    pos = savedPos
                    args.add(listOf(parseComparison()))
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
            while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == ':')) pos++
            val token = input.substring(start, pos).uppercase()
            if (':' in token && CellCoord.expandRange(token).isNotEmpty()) {
                return token
            }
            return null
        }

        private fun evalFunction(name: String, args: List<List<CellValue>>): CellValue {
            val flat = args.flatten()
            flat.firstOrNull { it is CellValue.ErrorVal }?.let { return it }
            val numbers = flat.mapNotNull { it.asDoubleOrNull() }

            return when (name) {
                "SUM" -> CellValue.NumberVal(numbers.sum())
                "AVERAGE", "AVG" -> {
                    if (numbers.isEmpty()) CellValue.ErrorVal("#DIV/0!")
                    else CellValue.NumberVal(numbers.average())
                }
                "MIN" -> CellValue.NumberVal(numbers.minOrNull() ?: 0.0)
                "MAX" -> CellValue.NumberVal(numbers.maxOrNull() ?: 0.0)
                "COUNT" -> CellValue.NumberVal(numbers.size.toDouble())
                "COUNTA" -> CellValue.NumberVal(flat.count { it !is CellValue.Empty && it.displayString().isNotEmpty() }.toDouble())
                "SUMIF" -> {
                    val range = args.getOrNull(0).orEmpty()
                    val criteria = args.getOrNull(1)?.firstOrNull()?.displayString().orEmpty()
                    val sumRange = args.getOrNull(2) ?: range
                    var total = 0.0
                    range.forEachIndexed { idx, cv ->
                        if (matchesCriteria(cv, criteria)) {
                            total += sumRange.getOrNull(idx)?.asDoubleOrNull() ?: 0.0
                        }
                    }
                    CellValue.NumberVal(total)
                }
                "COUNTIF" -> {
                    val range = args.getOrNull(0).orEmpty()
                    val criteria = args.getOrNull(1)?.firstOrNull()?.displayString().orEmpty()
                    CellValue.NumberVal(range.count { matchesCriteria(it, criteria) }.toDouble())
                }
                "ABS" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    CellValue.NumberVal(abs(v))
                }
                "SQRT" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    if (v < 0) CellValue.ErrorVal("#NUM!") else CellValue.NumberVal(kotlin.math.sqrt(v))
                }
                "POWER" -> {
                    val a = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val b = numbers.getOrNull(1) ?: throw FormulaException("#VALUE!")
                    CellValue.NumberVal(a.pow(b))
                }
                "MOD" -> {
                    val a = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val b = numbers.getOrNull(1) ?: throw FormulaException("#VALUE!")
                    if (b == 0.0) CellValue.ErrorVal("#DIV/0!") else CellValue.NumberVal(a % b)
                }
                "FLOOR" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    CellValue.NumberVal(kotlin.math.floor(v))
                }
                "CEIL", "CEILING" -> {
                    val v = numbers.firstOrNull() ?: throw FormulaException("#VALUE!")
                    CellValue.NumberVal(kotlin.math.ceil(v))
                }
                "ROUND" -> {
                    val v = numbers.getOrNull(0) ?: throw FormulaException("#VALUE!")
                    val digits = numbers.getOrNull(1)?.toInt() ?: 0
                    val factor = 10.0.pow(digits)
                    CellValue.NumberVal(round(v * factor) / factor)
                }
                "IF" -> {
                    val cond = args.getOrNull(0)?.firstOrNull() ?: throw FormulaException("#VALUE!")
                    val truthy = isTruthy(cond)
                    if (truthy) {
                        args.getOrNull(1)?.firstOrNull() ?: CellValue.BoolVal(true)
                    } else {
                        args.getOrNull(2)?.firstOrNull() ?: CellValue.BoolVal(false)
                    }
                }
                "AND" -> CellValue.BoolVal(flat.all(::isTruthy))
                "OR" -> CellValue.BoolVal(flat.any(::isTruthy))
                "NOT" -> {
                    val cond = flat.firstOrNull() ?: throw FormulaException("#VALUE!")
                    CellValue.BoolVal(!isTruthy(cond))
                }
                "LEN" -> CellValue.NumberVal((flat.firstOrNull()?.displayString()?.length ?: 0).toDouble())
                "UPPER" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.uppercase().orEmpty())
                "LOWER" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.lowercase().orEmpty())
                "TRIM" -> CellValue.TextVal(flat.firstOrNull()?.displayString()?.trim().orEmpty())
                "LEFT" -> {
                    val s = args.getOrNull(0)?.firstOrNull()?.displayString().orEmpty()
                    val n = args.getOrNull(1)?.firstOrNull()?.asDoubleOrNull()?.toInt() ?: 1
                    CellValue.TextVal(s.take(n.coerceAtLeast(0)))
                }
                "RIGHT" -> {
                    val s = args.getOrNull(0)?.firstOrNull()?.displayString().orEmpty()
                    val n = args.getOrNull(1)?.firstOrNull()?.asDoubleOrNull()?.toInt() ?: 1
                    CellValue.TextVal(s.takeLast(n.coerceAtLeast(0)))
                }
                "CONCAT" -> CellValue.TextVal(flat.joinToString("") { it.displayString() })
                "TODAY" -> CellValue.TextVal(java.time.LocalDate.now().toString())
                "NOW" -> CellValue.TextVal(java.time.LocalDateTime.now().withNano(0).toString())
                else -> CellValue.ErrorVal("#NAME?")
            }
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
                val v = if (engine != null) engine.evaluate(addr).displayString() else (doc.cells[addr] ?: "")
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
}
