package renako.ui.platform

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CompletableDeferred
import renako.core.cas.ContentAddressedStore
import java.io.File
import java.lang.ref.WeakReference

object AndroidPlatformHost {
    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activityRef: WeakReference<Activity>? = null

    @Volatile
    private var launchPicker: ((Array<String>) -> Unit)? = null

    @Volatile
    private var pendingPick: CompletableDeferred<PickedFile?>? = null

    fun bind(context: Context, launchPicker: (Array<String>) -> Unit, activity: Activity? = null) {
        this.appContext = context.applicationContext
        if (activity != null) this.activityRef = WeakReference(activity)
        this.launchPicker = launchPicker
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
    actual fun defaultVaultDir(): File {
        val dir = File(AndroidPlatformHost.requireContext().filesDir, "renako_vault")
        dir.mkdirs()
        return dir
    }

    actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()

    actual fun renderLatex(latex: String, fontSizePx: Float, colorArgb: Int): ImageBitmap? = null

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
        return runCatching {
            val out = File(AndroidPlatformHost.requireContext().getExternalFilesDir(null) ?: defaultVaultDir(), defaultFileName)
            out.writeText(content, Charsets.UTF_8)
            true
        }.getOrDefault(false)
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
                val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }
}
