package renako.ui.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.DynamicDrawableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import renako.core.cas.ContentAddressedStore
import renako.core.folio.MarkdownBlock
import renako.core.folio.NetworkImageLoader
import renako.core.folio.ObsidianMarkdownParser
import ru.noties.jlatexmath.JLatexMathAndroid
import ru.noties.jlatexmath.JLatexMathDrawable
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

object AndroidPlatformHost {
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activityRef: WeakReference<Activity>? = null

    @Volatile
    private var launchPicker: ((Array<String>) -> Unit)? = null

    @Volatile
    private var launchCreateDocument: ((String, String) -> Unit)? = null

    @Volatile
    private var onThemeBarsChanged: ((Boolean) -> Unit)? = null

    @Volatile
    private var pendingPick: CompletableDeferred<PickedFile?>? = null

    @Volatile
    private var pendingExportBytes: ByteArray? = null

    @Volatile
    private var pendingExportResult: CompletableDeferred<Boolean>? = null

    @Volatile
    private var latexInitialized: Boolean = false

    fun bind(
        context: Context,
        launchPicker: (Array<String>) -> Unit,
        launchCreateDocument: ((String, String) -> Unit)? = null,
        onThemeBarsChanged: ((Boolean) -> Unit)? = null,
        activity: Activity? = null,
    ) {
        val appCtx = context.applicationContext
        this.appContext = appCtx
        if (!latexInitialized) {
            runCatching {
                JLatexMathAndroid.init(appCtx)
                latexInitialized = true
            }
        }
        if (activity != null) this.activityRef = WeakReference(activity)
        this.launchPicker = launchPicker
        this.launchCreateDocument = launchCreateDocument
        this.onThemeBarsChanged = onThemeBarsChanged
    }

    internal fun ensureLatexInit() {
        if (!latexInitialized) {
            appContext?.let { ctx ->
                runCatching {
                    JLatexMathAndroid.init(ctx)
                    latexInitialized = true
                }
            }
        }
    }

    internal fun notifySystemBarsTheme(isDark: Boolean) {
        onThemeBarsChanged?.invoke(isDark)
    }

    internal fun currentActivity(): Activity? = activityRef?.get()

    internal fun requireContext(): Context =
        checkNotNull(appContext) { "AndroidPlatformHost.bind() must be called in MainActivity.onCreate" }

    internal suspend fun requestPick(mimeTypes: Array<String>): PickedFile? {
        val deferred = CompletableDeferred<PickedFile?>()
        pendingPick = deferred
        launchPicker?.invoke(mimeTypes) ?: deferred.complete(null)
        return deferred.await()
    }

    internal suspend fun requestCreateDocument(fileName: String, mimeType: String, bytes: ByteArray): Boolean {
        val launcher = launchCreateDocument ?: return false
        val deferred = CompletableDeferred<Boolean>()
        pendingExportBytes = bytes
        pendingExportResult = deferred
        val act = currentActivity()
        if (act != null) {
            act.runOnUiThread { launcher.invoke(fileName, mimeType) }
        } else {
            launcher.invoke(fileName, mimeType)
        }
        return deferred.await()
    }

    fun onDocumentCreated(context: Context, uri: Uri?) {
        val bytes = pendingExportBytes
        val deferred = pendingExportResult
        pendingExportBytes = null
        pendingExportResult = null
        if (uri == null || bytes == null) {
            deferred?.complete(false)
            return
        }
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: return@runCatching false
            true
        }.getOrDefault(false)
        deferred?.complete(ok)
    }

    fun onDocumentPicked(context: Context, uri: Uri?) {
        val deferred = pendingPick
        pendingPick = null
        if (uri == null) {
            deferred?.complete(null)
            return
        }
        val result = runCatching {
            val resolver = context.contentResolver
            var fileName = "attachment"
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIdx >= 0) {
                    fileName = cursor.getString(nameIdx)
                }
            }
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
            val mime = resolver.getType(uri) ?: ContentAddressedStore.guessMimeType(fileName)
            PickedFile(fileName, bytes, mime)
        }.getOrNull()
        deferred?.complete(result)
    }
}

actual object PlatformBridge {
    private val latexBitmapCache = ConcurrentHashMap<String, Bitmap>()

    actual fun defaultVaultDir(): File {
        val dir = File(AndroidPlatformHost.requireContext().filesDir, "renako_vault")
        dir.mkdirs()
        return dir
    }

    actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()

    private fun renderLatexBitmap(latex: String, fontSizePx: Float, colorArgb: Int): Bitmap? {
        val trimmed = latex.trim()
        if (trimmed.isEmpty()) return null
        val key = "$trimmed|$fontSizePx|$colorArgb"
        latexBitmapCache[key]?.let { return it }
        AndroidPlatformHost.ensureLatexInit()
        return runCatching {
            val drawable = JLatexMathDrawable.builder(trimmed)
                .textSize(fontSizePx * 1.5f)
                .color(colorArgb)
                .padding(6)
                .align(JLatexMathDrawable.ALIGN_CENTER)
                .build()
            val w = drawable.intrinsicWidth.coerceAtLeast(1)
            val h = drawable.intrinsicHeight.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            if (latexBitmapCache.size > 128) latexBitmapCache.clear()
            latexBitmapCache[key] = bmp
            bmp
        }.getOrNull()
    }

    actual fun renderLatex(latex: String, fontSizePx: Float, colorArgb: Int): ImageBitmap? =
        renderLatexBitmap(latex, fontSizePx, colorArgb)?.asImageBitmap()

    actual fun getPdfPageCount(pdfBytes: ByteArray): Int = runCatching {
        val tmp = File.createTempFile("renako_pdf_", ".pdf", AndroidPlatformHost.requireContext().cacheDir)
        try {
            tmp.writeBytes(pdfBytes)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { it.pageCount }
            }
        } finally {
            tmp.delete()
        }
    }.getOrDefault(0)

    actual fun renderPdfPage(pdfBytes: ByteArray, pageIndex: Int, dpi: Float): RenderedPdfPage? = runCatching {
        val tmp = File.createTempFile("renako_pdf_", ".pdf", AndroidPlatformHost.requireContext().cacheDir)
        try {
            tmp.writeBytes(pdfBytes)
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val total = renderer.pageCount
                    if (pageIndex !in 0 until total) return null
                    renderer.openPage(pageIndex).use { page ->
                        val scale = dpi / 72f
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        RenderedPdfPage(bmp.asImageBitmap(), w, h, pageIndex, total)
                    }
                }
            }
        } finally {
            tmp.delete()
        }
    }.getOrNull()

    actual suspend fun pickFile(title: String, extensions: List<String>): PickedFile? {
        val mimes = extensions.map { ContentAddressedStore.guessMimeType("file.$it") }.distinct().toTypedArray()
        return AndroidPlatformHost.requestPick(if (mimes.isEmpty()) arrayOf("*/*") else mimes)
    }

    actual suspend fun exportTextFile(defaultFileName: String, content: String): Boolean {
        val mime = ContentAddressedStore.guessMimeType(defaultFileName)
        return AndroidPlatformHost.requestCreateDocument(
            fileName = defaultFileName,
            mimeType = mime,
            bytes = content.toByteArray(Charsets.UTF_8),
        )
    }

    actual fun detectSystemAccentColorArgb(): Int? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AndroidPlatformHost.requireContext().getColor(android.R.color.system_accent1_500)
            } else null
        }.getOrNull()
    }

    actual fun resolveFontFamily(presetOrName: String): FontFamily = when (presetOrName.trim().uppercase()) {
        "SANS" -> FontFamily.SansSerif
        "SERIF" -> FontFamily.Serif
        "MONO" -> FontFamily.Monospace
        else -> FontFamily.Default
    }

    actual fun openUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            AndroidPlatformHost.requireContext().startActivity(intent)
        }
    }

    actual fun updateSystemBarsAppearance(isDark: Boolean) {
        runCatching {
            val act = AndroidPlatformHost.currentActivity() ?: return
            act.runOnUiThread {
                AndroidPlatformHost.notifySystemBarsTheme(isDark)
                val w = act.window
                @Suppress("DEPRECATION")
                w.statusBarColor = Color.TRANSPARENT
                @Suppress("DEPRECATION")
                w.navigationBarColor = Color.TRANSPARENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    w.isNavigationBarContrastEnforced = false
                    w.isStatusBarContrastEnforced = false
                }
                val controller = WindowCompat.getInsetsController(w, w.decorView)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    actual fun extractPdfText(pdfBytes: ByteArray): String = ""

    actual suspend fun exportBinaryFile(defaultFileName: String, bytes: ByteArray): Boolean {
        val mime = ContentAddressedStore.guessMimeType(defaultFileName)
        return AndroidPlatformHost.requestCreateDocument(
            fileName = defaultFileName,
            mimeType = mime,
            bytes = bytes,
        )
    }

    /**
     * Full Rich Rendered Android PDF Exporter:
     * Parses Markdown AST via [ObsidianMarkdownParser] and renders formatted headings, bold/italic/code/
     * highlight/links, tables, callouts, checklists, JLaTeXMath inline & display equations, and CAS/network
     * images onto crisp A4 pages — NEVER raw markdown text!
     */
    actual suspend fun exportFolioPdf(
        title: String,
        markdown: String,
        cas: ContentAddressedStore,
    ): Boolean {
        val ctx = AndroidPlatformHost.requireContext()
        val pdfBytes = withContext(Dispatchers.IO) {
            runCatching {
                val blocks = ObsidianMarkdownParser.parseBlocks(markdown)
                val pdfDoc = PdfDocument()
                val pageW = 595
                val pageH = 842
                val margin = 42f
                val contentW = (pageW - margin * 2).toInt()

                val fgColor = Color.rgb(17, 24, 39)
                val mutedColor = Color.rgb(75, 85, 99)
                val accentColor = Color.rgb(79, 70, 229)
                val codeBgColor = Color.rgb(243, 244, 246)
                val surfaceColor = Color.rgb(249, 250, 251)
                val calloutBgColor = Color.rgb(238, 242, 255)
                val borderColor = Color.rgb(209, 213, 219)
                val highlightColor = Color.argb(0x66, 0xFA, 0xCC, 0x15)

                var pageNum = 1
                var page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                var canvas = page.canvas
                var y = margin

                fun newPage() {
                    pdfDoc.finishPage(page)
                    pageNum++
                    page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    y = margin
                }

                fun ensureSpace(neededHeight: Float) {
                    if (y + neededHeight > pageH - margin && y > margin + 20f) {
                        newPage()
                    }
                }

                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 0.8f
                    color = borderColor
                }

                val inlineTokenRegex = Regex(
                    "(<https?://[^>\\s\\n]+>|\\[[^\\]\\n]+\\]\\([^)\\n]+\\)|<u>[^<\\n]+</u>|\\*\\*\\*[^*]+\\*\\*\\*|\\*\\*[^*]+\\*\\*|==[^=]+==|~~[^~]+~~|`[^`]+`|\\[\\[[^\\]]+\\]\\]|\\$[^$\\n]+\\$|\\*[^*]+\\*)",
                    RegexOption.IGNORE_CASE,
                )

                fun buildRichSpannable(raw: String, fontSizePt: Float, baseColor: Int): SpannableStringBuilder {
                    val sb = SpannableStringBuilder()
                    var lastIdx = 0
                    for (m in inlineTokenRegex.findAll(raw)) {
                        if (m.range.first > lastIdx) sb.append(raw.substring(lastIdx, m.range.first))
                        val tok = m.value
                        val start = sb.length
                        when {
                            tok.startsWith("<http", true) && tok.endsWith(">") -> {
                                sb.append(tok.substring(1, tok.length - 1).trim())
                                sb.setSpan(ForegroundColorSpan(accentColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("[") && !tok.startsWith("[[") && tok.contains("](") && tok.endsWith(")") -> {
                                val label = tok.substring(1, tok.indexOf("]("))
                                sb.append(label)
                                sb.setSpan(ForegroundColorSpan(accentColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("<u>", true) && tok.endsWith("</u>", true) -> {
                                sb.append(tok.substring(3, tok.length - 4))
                                sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("***") && tok.endsWith("***") -> {
                                sb.append(tok.removeSurrounding("***"))
                                sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("**") && tok.endsWith("**") -> {
                                sb.append(tok.removeSurrounding("**"))
                                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("==") && tok.endsWith("==") -> {
                                sb.append(tok.removeSurrounding("=="))
                                sb.setSpan(BackgroundColorSpan(highlightColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("~~") && tok.endsWith("~~") -> {
                                sb.append(tok.removeSurrounding("~~"))
                                sb.setSpan(StrikethroughSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("`") && tok.endsWith("`") -> {
                                sb.append(" ${tok.removeSurrounding("`")} ")
                                sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(BackgroundColorSpan(codeBgColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("[[") && tok.endsWith("]]") -> {
                                val inner = tok.removeSurrounding("[[", "]]")
                                val label = inner.substringAfter("|", inner.substringBefore("#")).trim()
                                sb.append(label)
                                sb.setSpan(ForegroundColorSpan(accentColor), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                sb.setSpan(UnderlineSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            tok.startsWith("$") && tok.endsWith("$") -> {
                                val expr = tok.removeSurrounding("$").trim()
                                val mathBmp = renderLatexBitmap(expr, fontSizePt * 1.15f, baseColor)
                                if (mathBmp != null) {
                                    val targetH = (fontSizePt * 1.45f).toInt().coerceAtLeast(12)
                                    val targetW = ((mathBmp.width.toFloat() / mathBmp.height.coerceAtLeast(1)) * targetH).toInt().coerceIn(10, contentW)
                                    val scaled = Bitmap.createScaledBitmap(mathBmp, targetW, targetH, true)
                                    sb.append("\uFFFC")
                                    sb.setSpan(ImageSpan(ctx, scaled, DynamicDrawableSpan.ALIGN_BASELINE), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                } else {
                                    sb.append(expr)
                                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                }
                            }
                            tok.startsWith("*") && tok.endsWith("*") -> {
                                sb.append(tok.removeSurrounding("*"))
                                sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            else -> sb.append(tok)
                        }
                        lastIdx = m.range.last + 1
                    }
                    if (lastIdx < raw.length) sb.append(raw.substring(lastIdx))
                    return sb
                }

                fun makeLayout(
                    text: CharSequence,
                    sizePt: Float,
                    color: Int,
                    widthPx: Int,
                    bold: Boolean = false,
                    italic: Boolean = false,
                    mono: Boolean = false,
                    strike: Boolean = false,
                ): StaticLayout {
                    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = sizePt
                        this.color = color
                        isFakeBoldText = bold
                        isStrikeThruText = strike
                        typeface = when {
                            mono -> Typeface.MONOSPACE
                            italic -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
                            else -> Typeface.DEFAULT
                        }
                    }
                    return StaticLayout.Builder.obtain(text, 0, text.length, tp, widthPx.coerceAtLeast(24))
                        .setLineSpacing(2.5f, 1.15f)
                        .build()
                }

                fun drawRichParagraph(
                    raw: String,
                    sizePt: Float,
                    color: Int = fgColor,
                    bold: Boolean = false,
                    italic: Boolean = false,
                    strike: Boolean = false,
                    indentX: Float = 0f,
                    gapAfter: Float = 8f,
                ) {
                    val sp = buildRichSpannable(raw, sizePt, color)
                    val layout = makeLayout(sp, sizePt, color, (contentW - indentX).toInt(), bold = bold, italic = italic, strike = strike)
                    ensureSpace(layout.height + gapAfter)
                    canvas.save()
                    canvas.translate(margin + indentX, y)
                    layout.draw(canvas)
                    canvas.restore()
                    y += layout.height + gapAfter
                }

                // Document Title + Divider
                if (title.isNotBlank()) {
                    val titleLayout = makeLayout(title, 21f, fgColor, contentW, bold = true)
                    canvas.save()
                    canvas.translate(margin, y)
                    titleLayout.draw(canvas)
                    canvas.restore()
                    y += titleLayout.height + 8f
                    canvas.drawLine(margin, y, pageW - margin, y, strokePaint)
                    y += 14f
                }

                for (block in blocks) {
                    when (block) {
                        is MarkdownBlock.Heading -> {
                            val sz = when (block.level) { 1 -> 18f; 2 -> 15.5f; 3 -> 13.5f; else -> 12f }
                            y += 4f
                            drawRichParagraph(block.text, sz, fgColor, bold = true, gapAfter = 7f)
                        }
                        is MarkdownBlock.Paragraph -> {
                            drawRichParagraph(block.text, 11.5f, fgColor, gapAfter = 8f)
                        }
                        is MarkdownBlock.TaskItem -> {
                            val prefix = if (block.checked) "☑  " else "☐  "
                            val sp = SpannableStringBuilder(prefix).apply {
                                setSpan(ForegroundColorSpan(if (block.checked) accentColor else mutedColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                append(buildRichSpannable(block.text, 11.5f, if (block.checked) mutedColor else fgColor))
                            }
                            val layout = makeLayout(sp, 11.5f, if (block.checked) mutedColor else fgColor, contentW - 8, strike = block.checked)
                            ensureSpace(layout.height + 6f)
                            canvas.save()
                            canvas.translate(margin + 8f, y)
                            layout.draw(canvas)
                            canvas.restore()
                            y += layout.height + 6f
                        }
                        is MarkdownBlock.BulletItem -> {
                            val marker = block.ordinal?.let { "$it.  " } ?: "•  "
                            val sp = SpannableStringBuilder(marker).apply {
                                setSpan(ForegroundColorSpan(accentColor), 0, marker.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                setSpan(StyleSpan(Typeface.BOLD), 0, marker.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                append(buildRichSpannable(block.text, 11.5f, fgColor))
                            }
                            val layout = makeLayout(sp, 11.5f, fgColor, contentW - 10)
                            ensureSpace(layout.height + 5f)
                            canvas.save()
                            canvas.translate(margin + 10f, y)
                            layout.draw(canvas)
                            canvas.restore()
                            y += layout.height + 5f
                        }
                        is MarkdownBlock.Quote -> {
                            val sp = buildRichSpannable(block.text, 11f, mutedColor)
                            val layout = makeLayout(sp, 11f, mutedColor, contentW - 22, italic = true)
                            val boxH = layout.height + 14f
                            ensureSpace(boxH + 8f)
                            fillPaint.color = surfaceColor
                            canvas.drawRoundRect(RectF(margin, y, pageW - margin, y + boxH), 5f, 5f, fillPaint)
                            fillPaint.color = accentColor
                            canvas.drawRect(margin, y + 4f, margin + 3f, y + boxH - 4f, fillPaint)
                            canvas.save()
                            canvas.translate(margin + 12f, y + 7f)
                            layout.draw(canvas)
                            canvas.restore()
                            y += boxH + 8f
                        }
                        is MarkdownBlock.Callout -> {
                            val headLayout = makeLayout("${block.kind.uppercase()}  ${block.title}", 11f, accentColor, contentW - 20, bold = true)
                            val bodySp = buildRichSpannable(block.body, 11f, fgColor)
                            val bodyLayout = makeLayout(bodySp, 11f, fgColor, contentW - 20)
                            val boxH = headLayout.height + bodyLayout.height + 22f
                            ensureSpace(boxH + 8f)
                            fillPaint.color = calloutBgColor
                            val rect = RectF(margin, y, pageW - margin, y + boxH)
                            canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                            strokePaint.color = Color.argb(90, 79, 70, 229)
                            canvas.drawRoundRect(rect, 6f, 6f, strokePaint)
                            strokePaint.color = borderColor
                            canvas.save()
                            canvas.translate(margin + 10f, y + 8f)
                            headLayout.draw(canvas)
                            canvas.translate(0f, headLayout.height + 4f)
                            bodyLayout.draw(canvas)
                            canvas.restore()
                            y += boxH + 8f
                        }
                        is MarkdownBlock.CodeBlock -> {
                            val codeText = if (block.language.isNotBlank()) "${block.language}\n${block.code}" else block.code
                            val layout = makeLayout(codeText, 9.5f, fgColor, contentW - 20, mono = true)
                            val boxH = layout.height + 16f
                            ensureSpace(boxH + 8f)
                            fillPaint.color = codeBgColor
                            canvas.drawRoundRect(RectF(margin, y, pageW - margin, y + boxH), 6f, 6f, fillPaint)
                            canvas.save()
                            canvas.translate(margin + 10f, y + 8f)
                            layout.draw(canvas)
                            canvas.restore()
                            y += boxH + 8f
                        }
                        is MarkdownBlock.LatexBlock -> {
                            val mathBmp = renderLatexBitmap(block.expression, 20f, fgColor)
                            if (mathBmp != null) {
                                val maxW = (contentW - 24).toFloat()
                                val scale = minOf(0.55f, maxW / mathBmp.width.coerceAtLeast(1))
                                val drawW = (mathBmp.width * scale).coerceAtLeast(24f)
                                val drawH = (mathBmp.height * scale).coerceIn(18f, 160f)
                                val boxH = drawH + 18f
                                ensureSpace(boxH + 8f)
                                fillPaint.color = surfaceColor
                                val rect = RectF(margin, y, pageW - margin, y + boxH)
                                canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                                canvas.drawRoundRect(rect, 6f, 6f, strokePaint)
                                val left = margin + (contentW - drawW) / 2f
                                canvas.drawBitmap(mathBmp, null, RectF(left, y + 9f, left + drawW, y + 9f + drawH), null)
                                y += boxH + 8f
                            } else {
                                drawRichParagraph(block.expression, 12f, fgColor, italic = true)
                            }
                        }
                        is MarkdownBlock.Table -> {
                            val colCount = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                            val colW = contentW.toFloat() / colCount
                            val allRows = buildList {
                                if (block.headers.isNotEmpty()) add(true to block.headers)
                                block.rows.forEach { add(false to it) }
                            }
                            for ((isHeader, cells) in allRows) {
                                val layouts = (0 until colCount).map { c ->
                                    val txt = cells.getOrElse(c) { "" }
                                    val sp = buildRichSpannable(txt, 10.5f, fgColor)
                                    makeLayout(sp, 10.5f, fgColor, (colW - 10).toInt().coerceAtLeast(20), bold = isHeader)
                                }
                                val rowH = (layouts.maxOfOrNull { it.height } ?: 14) + 10f
                                ensureSpace(rowH + 4f)
                                if (isHeader) {
                                    fillPaint.color = codeBgColor
                                    canvas.drawRect(margin, y, pageW - margin, y + rowH, fillPaint)
                                }
                                for (c in 0 until colCount) {
                                    val x = margin + c * colW
                                    canvas.drawRect(x, y, x + colW, y + rowH, strokePaint)
                                    canvas.save()
                                    canvas.translate(x + 5f, y + 5f)
                                    layouts[c].draw(canvas)
                                    canvas.restore()
                                }
                                y += rowH
                            }
                            y += 10f
                        }
                        is MarkdownBlock.ImageEmbed -> {
                            val sha = block.blobSha256
                            val bytes = if (sha != null) cas.getBytes(sha) else NetworkImageLoader.fetchBytes(block.target)
                            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                            if (bmp != null) {
                                val maxW = contentW.toFloat()
                                val maxH = 260f
                                val scale = minOf(maxW / bmp.width.coerceAtLeast(1), maxH / bmp.height.coerceAtLeast(1), 1f)
                                val dw = bmp.width * scale
                                val dh = bmp.height * scale
                                ensureSpace(dh + 22f)
                                val left = margin + (contentW - dw) / 2f
                                canvas.drawBitmap(bmp, null, RectF(left, y, left + dw, y + dh), null)
                                y += dh + 6f
                                if (block.alt.isNotBlank()) {
                                    drawRichParagraph(block.alt, 9.5f, mutedColor, gapAfter = 8f)
                                } else {
                                    y += 4f
                                }
                            } else {
                                drawRichParagraph("[图片: ${block.alt.ifBlank { block.target }}]", 10.5f, mutedColor)
                            }
                        }
                        is MarkdownBlock.MermaidDiagram -> {
                            val layout = makeLayout("Mermaid 图表\n${block.source}", 9.5f, mutedColor, contentW - 20, mono = true)
                            val boxH = layout.height + 16f
                            ensureSpace(boxH + 8f)
                            fillPaint.color = surfaceColor
                            val rect = RectF(margin, y, pageW - margin, y + boxH)
                            canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                            canvas.drawRoundRect(rect, 6f, 6f, strokePaint)
                            canvas.save()
                            canvas.translate(margin + 10f, y + 8f)
                            layout.draw(canvas)
                            canvas.restore()
                            y += boxH + 8f
                        }
                        is MarkdownBlock.FunctionGraph -> {
                            val layout = makeLayout("函数图像\n${block.source}", 9.5f, mutedColor, contentW - 20, mono = true)
                            val boxH = layout.height + 16f
                            ensureSpace(boxH + 8f)
                            fillPaint.color = surfaceColor
                            val rect = RectF(margin, y, pageW - margin, y + boxH)
                            canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                            canvas.drawRoundRect(rect, 6f, 6f, strokePaint)
                            canvas.save()
                            canvas.translate(margin + 10f, y + 8f)
                            layout.draw(canvas)
                            canvas.restore()
                            y += boxH + 8f
                        }
                        is MarkdownBlock.Divider -> {
                            ensureSpace(14f)
                            y += 5f
                            canvas.drawLine(margin, y, pageW - margin, y, strokePaint)
                            y += 9f
                        }
                    }
                }

                pdfDoc.finishPage(page)
                val baos = ByteArrayOutputStream()
                pdfDoc.writeTo(baos)
                pdfDoc.close()
                baos.toByteArray()
            }.getOrNull()
        } ?: return false

        val safeName = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "Renako" }
        return exportBinaryFile("$safeName.pdf", pdfBytes)
    }

    actual fun readClipboardImage(): PickedFile? = null

    actual fun copyTextToClipboard(text: String) {
        runCatching {
            val cm = AndroidPlatformHost.requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("Renako", text))
        }
    }

    actual fun readTextFromClipboard(): String? = runCatching {
        val cm = AndroidPlatformHost.requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        cm?.primaryClip?.getItemAt(0)?.coerceToText(AndroidPlatformHost.requireContext())?.toString()
    }.getOrNull()
}
