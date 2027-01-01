package renako.web

import kotlin.math.abs
import kotlin.math.round

object GridFormulaEngine {
    fun evaluateCell(
        raw: String,
        cells: Map<Pair<Int, Int>, String>,
        visited: Set<Pair<Int, Int>> = emptySet(),
    ): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("=")) return raw
        val expr = trimmed.drop(1).trim()
        if (expr.isEmpty()) return ""
        return try {
            val result = evalExpr(expr, cells, visited)
            formatNumber(result)
        } catch (_: Throwable) {
            "#ERR"
        }
    }

    fun evaluateNumeric(
        row: Int,
        col: Int,
        cells: Map<Pair<Int, Int>, String>,
        visited: Set<Pair<Int, Int>>,
    ): Double {
        val key = row to col
        if (key in visited) return 0.0
        val raw = cells[key].orEmpty().trim()
        if (raw.isEmpty()) return 0.0
        if (raw.startsWith("=")) {
            val res = evalExpr(raw.drop(1).trim(), cells, visited + key)
            return res
        }
        return raw.replace(",", "").replace("%", "").toDoubleOrNull() ?: 0.0
    }

    private fun parseCellRef(ref: String): Pair<Int, Int>? {
        val m = Regex("^([A-Za-z]+)([0-9]+)$").matchEntire(ref.trim()) ?: return null
        val colStr = m.groupValues[1].uppercase()
        val rowNum = m.groupValues[2].toIntOrNull() ?: return null
        var col = 0
        for (ch in colStr) {
            col = col * 26 + (ch - 'A' + 1)
        }
        return (rowNum - 1) to (col - 1)
    }

    private fun expandRange(rangeExpr: String, cells: Map<Pair<Int, Int>, String>, visited: Set<Pair<Int, Int>>): List<Double> {
        val parts = rangeExpr.split(":")
        if (parts.size == 2) {
            val start = parseCellRef(parts[0]) ?: return emptyList()
            val end = parseCellRef(parts[1]) ?: return emptyList()
            val rMin = minOf(start.first, end.first)
            val rMax = maxOf(start.first, end.first)
            val cMin = minOf(start.second, end.second)
            val cMax = maxOf(start.second, end.second)
            val out = mutableListOf<Double>()
            for (r in rMin..rMax) {
                for (c in cMin..cMax) {
                    out.add(evaluateNumeric(r, c, cells, visited))
                }
            }
            return out
        }
        val single = parseCellRef(rangeExpr)
        if (single != null) {
            return listOf(evaluateNumeric(single.first, single.second, cells, visited))
        }
        val num = rangeExpr.trim().toDoubleOrNull()
        return if (num != null) listOf(num) else emptyList()
    }

    private fun evalExpr(expr: String, cells: Map<Pair<Int, Int>, String>, visited: Set<Pair<Int, Int>>): Double {
        // Resolve function calls like SUM(B2:B5), AVERAGE(...), MAX(...), MIN(...), COUNT(...)
        var resolved = expr
        val fnRegex = Regex("([A-Za-z]+)\\(([^()]+)\\)")
        var guard = 0
        while (fnRegex.containsMatchIn(resolved) && guard < 12) {
            guard++
            resolved = fnRegex.replace(resolved) { m ->
                val fn = m.groupValues[1].uppercase()
                val argsRaw = m.groupValues[2].split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val values = argsRaw.flatMap { expandRange(it, cells, visited) }
                val v = when (fn) {
                    "SUM" -> values.sum()
                    "AVERAGE", "AVG" -> if (values.isEmpty()) 0.0 else values.sum() / values.size
                    "MAX" -> values.maxOrNull() ?: 0.0
                    "MIN" -> values.minOrNull() ?: 0.0
                    "COUNT" -> values.size.toDouble()
                    "ABS" -> abs(values.firstOrNull() ?: 0.0)
                    else -> 0.0
                }
                v.toString()
            }
        }
        // Replace remaining single cell references
        val cellRefRegex = Regex("\\b([A-Za-z]+[0-9]+)\\b")
        resolved = cellRefRegex.replace(resolved) { m ->
            val ref = parseCellRef(m.groupValues[1])
            if (ref != null) evaluateNumeric(ref.first, ref.second, cells, visited).toString() else m.value
        }
        return ArithmeticParser(resolved).parse()
    }

    private fun formatNumber(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "#ERR"
        val rounded = round(v * 100.0) / 100.0
        return if (abs(rounded - rounded.toLong().toDouble()) < 1e-9) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }

    private class ArithmeticParser(private val input: String) {
        private var pos = 0

        fun parse(): Double {
            val v = parseAddSub()
            return v
        }

        private fun skipWs() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun parseAddSub(): Double {
            var left = parseMulDiv()
            while (true) {
                skipWs()
                if (pos >= input.length) break
                val ch = input[pos]
                if (ch == '+') {
                    pos++
                    left += parseMulDiv()
                } else if (ch == '-') {
                    pos++
                    left -= parseMulDiv()
                } else {
                    break
                }
            }
            return left
        }

        private fun parseMulDiv(): Double {
            var left = parseFactor()
            while (true) {
                skipWs()
                if (pos >= input.length) break
                val ch = input[pos]
                if (ch == '*') {
                    pos++
                    left *= parseFactor()
                } else if (ch == '/') {
                    pos++
                    val r = parseFactor()
                    left = if (abs(r) < 1e-12) Double.NaN else left / r
                } else {
                    break
                }
            }
            return left
        }

        private fun parseFactor(): Double {
            skipWs()
            if (pos >= input.length) return 0.0
            val ch = input[pos]
            if (ch == '+') {
                pos++
                return parseFactor()
            }
            if (ch == '-') {
                pos++
                return -parseFactor()
            }
            if (ch == '(') {
                pos++
                val v = parseAddSub()
                skipWs()
                if (pos < input.length && input[pos] == ')') pos++
                return v
            }
            val start = pos
            while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
            return input.substring(start, pos).toDoubleOrNull() ?: 0.0
        }
    }
}
