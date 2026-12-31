package renako.core.folio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Data model & parser compatible with `DylanHojnoski/obsidian-graphs` (`graph` code blocks)
 * as well as concise `f(x) = ...` / `y = ...` mathematical plotting syntax.
 */
data class GraphBounds(
    val xMin: Double = -10.0,
    val yMax: Double = 10.0,
    val xMax: Double = 10.0,
    val yMin: Double = -10.0,
) {
    val width: Double get() = (xMax - xMin).coerceAtLeast(1e-6)
    val height: Double get() = (yMax - yMin).coerceAtLeast(1e-6)
}

sealed class GraphElement {
    data class FunctionCurve(
        val id: String,
        val expression: String,
        val label: String,
        val colorHex: String? = null,
        val domainMin: Double? = null,
        val domainMax: Double? = null,
    ) : GraphElement()

    data class SliderDef(
        val id: String,
        val name: String,
        val min: Double,
        val initial: Double,
        val max: Double,
    ) : GraphElement()

    data class PointDef(
        val id: String,
        val x: Double,
        val y: Double,
        val label: String = "",
        val colorHex: String? = null,
    ) : GraphElement()

    data class LineDef(
        val id: String,
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val segmentOnly: Boolean = false,
        val colorHex: String? = null,
    ) : GraphElement()

    data class CircleDef(
        val id: String,
        val cx: Double,
        val cy: Double,
        val radius: Double,
        val colorHex: String? = null,
    ) : GraphElement()
}

data class ParsedFunctionGraph(
    val title: String = "",
    val xLabel: String = "x",
    val yLabel: String = "y",
    val showGrid: Boolean = true,
    val bounds: GraphBounds = GraphBounds(),
    val elements: List<GraphElement> = emptyList(),
)

object FunctionGraphParser {
    private val boundsRegex = Regex("^bounds\\s*:\\s*\\[([^\\]]+)\\]", RegexOption.IGNORE_CASE)
    private val titleRegex = Regex("^title\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val xLabelRegex = Regex("^xLabel\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val yLabelRegex = Regex("^yLabel\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val gridRegex = Regex("^grid\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
    private val shorthandFnRegex = Regex("^(?:([a-zA-Z][a-zA-Z0-9_]*)\\s*\\(\\s*x\\s*\\)|y)\\s*=\\s*(.+)$")

    fun parse(source: String): ParsedFunctionGraph {
        var title = ""
        var xLabel = "x"
        var yLabel = "y"
        var showGrid = true
        var bounds = GraphBounds()
        val elements = mutableListOf<GraphElement>()
        var elemCounter = 0

        for (rawLine in source.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line == "elements:") continue

            boundsRegex.find(line)?.let { m ->
                val nums = m.groupValues[1].split(",").mapNotNull { it.trim().toDoubleOrNull() }
                if (nums.size == 4) {
                    // obsidian-graphs uses [Xmin, Ymax, Xmax, Ymin]; also handle [Xmin, Xmax, Ymin, Ymax] gracefully
                    bounds = if (nums[1] > nums[3] && nums[2] > nums[0]) {
                        GraphBounds(xMin = nums[0], yMax = nums[1], xMax = nums[2], yMin = nums[3])
                    } else {
                        GraphBounds(
                            xMin = min(nums[0], nums[1]),
                            xMax = max(nums[0], nums[1]),
                            yMin = min(nums[2], nums[3]),
                            yMax = max(nums[2], nums[3]),
                        )
                    }
                }
                continue
            }
            titleRegex.matchEntire(line)?.let { title = it.groupValues[1].trim().trim('"', '\''); continue }
            xLabelRegex.matchEntire(line)?.let { xLabel = it.groupValues[1].trim().trim('"', '\''); continue }
            yLabelRegex.matchEntire(line)?.let { yLabel = it.groupValues[1].trim().trim('"', '\''); continue }
            gridRegex.find(line)?.let { showGrid = it.groupValues[1].equals("true", true); continue }

            // obsidian-graphs element syntax: - {type: functiongraph, def: ["f:Math.sin(x)"], att: {name: "sin"}}
            if (line.startsWith("-") && line.contains("type")) {
                elemCounter++
                parseYamlElement(line.removePrefix("-").trim(), "e$elemCounter")?.let { elements.add(it) }
                continue
            }

            // Shorthand math syntax: f(x) = sin(x) * 2 or y = x^2
            shorthandFnRegex.matchEntire(line)?.let { m ->
                elemCounter++
                val fnName = m.groupValues[1].ifBlank { "y" }
                val expr = normalizeExpression(m.groupValues[2].trim())
                elements.add(
                    GraphElement.FunctionCurve(
                        id = "e$elemCounter",
                        expression = expr,
                        label = "$fnName(x) = ${m.groupValues[2].trim()}",
                    )
                )
                continue
            }

            // Bare expression fallback (e.g. `sin(x)` or `x^2 - 3`)
            if (!line.contains(":")) {
                elemCounter++
                val expr = normalizeExpression(line)
                elements.add(
                    GraphElement.FunctionCurve(
                        id = "e$elemCounter",
                        expression = expr,
                        label = "f$elemCounter(x) = $line",
                    )
                )
            }
        }

        return ParsedFunctionGraph(
            title = title,
            xLabel = xLabel,
            yLabel = yLabel,
            showGrid = showGrid,
            bounds = bounds,
            elements = elements,
        )
    }

    private fun parseYamlElement(obj: String, id: String): GraphElement? {
        val type = Regex("type\\s*:\\s*['\"]?([a-zA-Z0-9_]+)['\"]?").find(obj)?.groupValues?.get(1)?.lowercase()
            ?: return null
        val name = Regex("name\\s*:\\s*['\"]([^'\"]+)['\"]").find(obj)?.groupValues?.get(1)
        val color = Regex("strokeColor\\s*:\\s*['\"]([^'\"]+)['\"]").find(obj)?.groupValues?.get(1)
            ?: Regex("color\\s*:\\s*['\"]([^'\"]+)['\"]").find(obj)?.groupValues?.get(1)

        val defBody = extractBracketContent(obj, "def") ?: ""

        return when (type) {
            "functiongraph", "function", "plot" -> {
                val quoted = Regex("['\"]([^'\"]+)['\"]").findAll(defBody).map { it.groupValues[1] }.toList()
                val rawFn = quoted.firstOrNull() ?: defBody.trim()
                val cleaned = normalizeExpression(rawFn.removePrefix("f:").trim())
                if (cleaned.isBlank()) return null
                GraphElement.FunctionCurve(
                    id = id,
                    expression = cleaned,
                    label = name ?: cleaned,
                    colorHex = color,
                )
            }
            "slider" -> {
                // def: [[x1, y1], [x2, y2], [min, init, max]]
                val groups = Regex("\\[([^\\[\\]]+)\\]").findAll(defBody).map { m ->
                    m.groupValues[1].split(",").mapNotNull { it.trim().toDoubleOrNull() }
                }.toList()
                val triple = groups.lastOrNull { it.size >= 3 } ?: listOf(-5.0, 1.0, 5.0)
                val lo = min(triple[0], triple[2])
                val hi = max(triple[0], triple[2])
                val init = triple[1].coerceIn(lo, hi)
                GraphElement.SliderDef(
                    id = id,
                    name = name ?: id,
                    min = lo,
                    initial = init,
                    max = hi,
                )
            }
            "point" -> {
                val nums = defBody.split(",").mapNotNull { it.trim().toDoubleOrNull() }
                if (nums.size < 2) return null
                GraphElement.PointDef(id = id, x = nums[0], y = nums[1], label = name.orEmpty(), colorHex = color)
            }
            "line", "segment" -> {
                val pts = Regex("\\[([^\\[\\]]+)\\]").findAll(defBody).map { m ->
                    m.groupValues[1].split(",").mapNotNull { it.trim().toDoubleOrNull() }
                }.filter { it.size >= 2 }.toList()
                if (pts.size < 2) return null
                GraphElement.LineDef(
                    id = id,
                    x1 = pts[0][0],
                    y1 = pts[0][1],
                    x2 = pts[1][0],
                    y2 = pts[1][1],
                    segmentOnly = type == "segment",
                    colorHex = color,
                )
            }
            "circle" -> {
                val center = Regex("\\[([^\\[\\]]+)\\]").find(defBody)?.groupValues?.get(1)
                    ?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() }
                val afterCenter = defBody.substringAfter("]", "").replace(",", " ").trim().toDoubleOrNull()
                if (center == null || center.size < 2 || afterCenter == null) return null
                GraphElement.CircleDef(id = id, cx = center[0], cy = center[1], radius = abs(afterCenter), colorHex = color)
            }
            else -> null
        }
    }

    private fun extractBracketContent(text: String, key: String): String? {
        val m = Regex("$key\\s*:\\s*\\[").find(text) ?: return null
        val start = m.range.last + 1
        var depth = 1
        var idx = start
        while (idx < text.length && depth > 0) {
            when (text[idx]) {
                '[' -> depth++
                ']' -> depth--
            }
            idx++
        }
        return if (depth == 0) text.substring(start, idx - 1) else null
    }

    internal fun normalizeExpression(raw: String): String {
        var s = raw.trim()
        // Strip surrounding $...$ or $$...$$ if user wrote LaTeX math directly
        if (s.startsWith("$$") && s.endsWith("$$") && s.length > 4) {
            s = s.substring(2, s.length - 2).trim()
        } else if (s.startsWith("$") && s.endsWith("$") && s.length > 2) {
            s = s.substring(1, s.length - 1).trim()
        }
        // Convert LaTeX \frac{a}{b} (iteratively handles nested fractions)
        s = replaceLatexFrac(s)
        // Convert \sqrt[n]{x} and \sqrt{x}
        s = replaceLatexSqrt(s)
        // Convert \left| ... \right| to abs(...)
        s = Regex("\\\\left\\|(.*?)\\\\right\\|").replace(s) { "abs(${it.groupValues[1]})" }
        s = s
            .replace("\\left(", "(")
            .replace("\\right)", ")")
            .replace("\\left[", "(")
            .replace("\\right]", ")")
            .replace("\\cdot", "*")
            .replace("\\times", "*")
            .replace("\\div", "/")
            .replace("\\pi", "pi")
            .replace("\\arcsin", "asin")
            .replace("\\arccos", "acos")
            .replace("\\arctan", "atan")
            .replace("\\sinh", "sinh")
            .replace("\\cosh", "cosh")
            .replace("\\tanh", "tanh")
            .replace("\\sin", "sin")
            .replace("\\cos", "cos")
            .replace("\\tan", "tan")
            .replace("\\ln", "ln")
            .replace("\\log", "log")
            .replace("\\exp", "exp")
            .replace("\\abs", "abs")
            .replace("\\,", "")
            .replace("\\;", "")
            .replace("\\ ", " ")
            .replace("Math.", "")
            .replace("**", "^")
            // Convert LaTeX braces {expr} -> (expr) so e^{-x^2}, x^{2}, sin{x} all evaluate cleanly
            .replace("{", "(")
            .replace("}", ")")
            .trim()
        return s
    }

    private fun extractBalancedBraces(text: String, openIndex: Int): Pair<String, Int>? {
        if (openIndex >= text.length || text[openIndex] != '{') return null
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(openIndex + 1, i) to (i + 1)
                }
            }
            i++
        }
        return null
    }

    private fun replaceLatexFrac(input: String): String {
        var s = input
        var guard = 0
        while (s.contains("\\frac") && guard++ < 16) {
            val idx = s.indexOf("\\frac")
            var p = idx + 5
            while (p < s.length && s[p].isWhitespace()) p++
            val num = extractBalancedBraces(s, p) ?: break
            var q = num.second
            while (q < s.length && s[q].isWhitespace()) q++
            val den = extractBalancedBraces(s, q) ?: break
            s = s.substring(0, idx) + "((${num.first})/(${den.first}))" + s.substring(den.second)
        }
        return s
    }

    private fun replaceLatexSqrt(input: String): String {
        var s = input
        var guard = 0
        while (s.contains("\\sqrt") && guard++ < 16) {
            val idx = s.indexOf("\\sqrt")
            var p = idx + 5
            while (p < s.length && s[p].isWhitespace()) p++
            var rootN: String? = null
            if (p < s.length && s[p] == '[') {
                val closeBracket = s.indexOf(']', p + 1)
                if (closeBracket != -1) {
                    rootN = s.substring(p + 1, closeBracket).trim()
                    p = closeBracket + 1
                    while (p < s.length && s[p].isWhitespace()) p++
                }
            }
            val body = extractBalancedBraces(s, p) ?: break
            val repl = if (rootN != null) "((${body.first})^(1/($rootN)))" else "sqrt(${body.first})"
            s = s.substring(0, idx) + repl + s.substring(body.second)
        }
        return s
    }
}

/**
 * Pure Kotlin recursive-descent mathematical expression evaluator for function plotting.
 * Supports `+ - * / ^`, implicit multiplication (`2x`, `2sin(x)`), standard math functions,
 * constants (`pi`, `e`), and slider variables (`e1`, `a`, `b`, etc.).
 */
object MathExpressionEvaluator {
    fun evaluate(expression: String, x: Double, variables: Map<String, Double> = emptyMap()): Double {
        return try {
            val parser = ExprParser(expression, x, variables)
            val result = parser.parseExpression()
            if (result.isFinite()) result else Double.NaN
        } catch (_: Throwable) {
            Double.NaN
        }
    }

    private class ExprParser(
        private val input: String,
        private val xVal: Double,
        private val vars: Map<String, Double>,
    ) {
        private var pos = 0

        private fun skipWs() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }

        private fun peek(): Char? {
            skipWs()
            return if (pos < input.length) input[pos] else null
        }

        fun parseExpression(): Double {
            var left = parseTerm()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; left += parseTerm() }
                    '-' -> { pos++; left -= parseTerm() }
                    else -> return left
                }
            }
        }

        private fun parseTerm(): Double {
            var left = parsePower()
            while (true) {
                val ch = peek()
                when {
                    ch == '*' -> { pos++; left *= parsePower() }
                    ch == '/' -> { pos++; left /= parsePower() }
                    ch == '(' || (ch != null && ch.isLetter()) -> {
                        // Implicit multiplication: 2x, 2(x+1), 2sin(x)
                        left *= parsePower()
                    }
                    else -> return left
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            return if (peek() == '^') {
                pos++
                base.pow(parsePower())
            } else {
                base
            }
        }

        private fun parseUnary(): Double {
            return when (peek()) {
                '+' -> { pos++; parseUnary() }
                '-' -> { pos++; -parseUnary() }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipWs()
            if (pos >= input.length) return Double.NaN
            val ch = input[pos]
            if (ch == '(') {
                pos++
                val v = parseExpression()
                if (peek() == ')') pos++
                return v
            }
            if (ch.isDigit() || ch == '.') {
                val start = pos
                while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) pos++
                return input.substring(start, pos).toDoubleOrNull() ?: Double.NaN
            }
            if (ch.isLetter() || ch == '_') {
                val start = pos
                while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) pos++
                val ident = input.substring(start, pos)
                if (peek() == '(') {
                    pos++
                    val args = mutableListOf<Double>()
                    if (peek() != ')') {
                        args.add(parseExpression())
                        while (peek() == ',') {
                            pos++
                            args.add(parseExpression())
                        }
                    }
                    if (peek() == ')') pos++
                    return applyFunc(ident.lowercase(), args)
                }
                return when (ident) {
                    "x", "X" -> xVal
                    "pi", "PI" -> PI
                    "e", "E" -> kotlin.math.E
                    else -> vars[ident] ?: vars[ident.lowercase()] ?: Double.NaN
                }
            }
            return Double.NaN
        }

        private fun applyFunc(name: String, args: List<Double>): Double {
            val a = args.firstOrNull() ?: return Double.NaN
            val b = args.getOrNull(1)
            return when (name) {
                "sin" -> sin(a)
                "cos" -> cos(a)
                "tan" -> tan(a)
                "asin" -> asin(a)
                "acos" -> acos(a)
                "atan" -> atan(a)
                "sinh" -> sinh(a)
                "cosh" -> cosh(a)
                "tanh" -> tanh(a)
                "sqrt" -> sqrt(a)
                "abs" -> abs(a)
                "ln" -> ln(a)
                "log" -> ln(a)
                "log10" -> log10(a)
                "exp" -> exp(a)
                "floor" -> floor(a)
                "ceil" -> ceil(a)
                "round" -> round(a)
                "pow" -> if (b != null) a.pow(b) else Double.NaN
                "min" -> if (b != null) min(a, b) else a
                "max" -> if (b != null) max(a, b) else a
                else -> Double.NaN
            }
        }
    }
}
