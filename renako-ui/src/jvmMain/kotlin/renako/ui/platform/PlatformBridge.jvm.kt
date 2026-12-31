package renako.ui.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font as PlatformFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.jetbrains.skia.Image as SkiaImage
import org.scilab.forge.jlatexmath.TeXConstants
import org.scilab.forge.jlatexmath.TeXFormula
import renako.core.cas.ContentAddressedStore
import java.awt.Color as AwtColor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

actual object PlatformBridge {
    actual fun defaultVaultDir(): File {
        val overridePath = System.getProperty("renako.vault")
        val dir = if (!overridePath.isNullOrBlank()) {
            File(overridePath)
        } else {
            val home = System.getProperty("user.home") ?: "."
            File(home, ".renako/vault")
        }
        dir.mkdirs()
        return dir
    }

    private val latexCache = ConcurrentHashMap<String, ImageBitmap>()

    actual fun decodeImageBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
        SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()

    actual fun renderLatex(latex: String, fontSizePx: Float, colorArgb: Int): ImageBitmap? {
        val trimmed = latex.trim()
        if (trimmed.isEmpty()) return null
        val key = "$trimmed|$fontSizePx|$colorArgb"
        latexCache[key]?.let { return it }
        return runCatching {
            val formula = TeXFormula(trimmed)
            val icon = formula.createTeXIcon(TeXConstants.STYLE_DISPLAY, fontSizePx)
            icon.insets = java.awt.Insets(6, 8, 6, 8)
            val w = icon.iconWidth.coerceAtLeast(1)
            val h = icon.iconHeight.coerceAtLeast(1)
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g2 = img.createGraphics()
            try {
                g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                icon.setForeground(AwtColor(colorArgb, true))
                icon.paintIcon(null, g2, 0, 0)
            } finally {
                g2.dispose()
            }
            val baos = ByteArrayOutputStream()
            ImageIO.write(img, "png", baos)
            val bmp = SkiaImage.makeFromEncoded(baos.toByteArray()).toComposeImageBitmap()
            if (latexCache.size > 128) latexCache.clear()
            latexCache[key] = bmp
            bmp
        }.getOrNull()
    }

    actual fun getPdfPageCount(pdfBytes: ByteArray): Int = runCatching {
        Loader.loadPDF(pdfBytes).use { doc -> doc.numberOfPages }
    }.getOrDefault(0)

    actual fun renderPdfPage(pdfBytes: ByteArray, pageIndex: Int, dpi: Float): RenderedPdfPage? = runCatching {
        Loader.loadPDF(pdfBytes).use { doc ->
            val total = doc.numberOfPages
            if (pageIndex !in 0 until total) return null
            val renderer = PDFRenderer(doc)
            val buffered: BufferedImage = renderer.renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
            val baos = ByteArrayOutputStream()
            ImageIO.write(buffered, "png", baos)
            val bitmap = SkiaImage.makeFromEncoded(baos.toByteArray()).toComposeImageBitmap()
            RenderedPdfPage(
                bitmap = bitmap,
                widthPx = buffered.width,
                heightPx = buffered.height,
                pageIndex = pageIndex,
                totalPages = total,
            )
        }
    }.getOrNull()

    actual suspend fun pickFile(title: String, extensions: List<String>): PickedFile? = withContext(Dispatchers.IO) {
        val selected: File? = if (isLinux()) {
            pickFileLinuxNative(title, extensions) ?: pickFileSwing(title, extensions)
        } else {
            pickFileSwing(title, extensions)
        }
        val file = selected ?: return@withContext null
        if (!file.exists() || !file.isFile) return@withContext null
        PickedFile(
            fileName = file.name,
            bytes = file.readBytes(),
            mimeType = ContentAddressedStore.guessMimeType(file.name),
        )
    }

    actual suspend fun exportTextFile(defaultFileName: String, content: String): Boolean = withContext(Dispatchers.IO) {
        val target: File? = if (isLinux()) {
            saveFileLinuxNative("导出文件", defaultFileName) ?: saveFileSwing(defaultFileName)
        } else {
            saveFileSwing(defaultFileName)
        }
        if (target != null) {
            target.writeText(content, Charsets.UTF_8)
            true
        } else {
            false
        }
    }

    private fun isLinux(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("linux")

    private fun pickFileLinuxNative(title: String, extensions: List<String>): File? {
        if (commandExists("zenity")) {
            val cmd = mutableListOf("zenity", "--file-selection", "--title=$title")
            if (extensions.isNotEmpty()) {
                val pattern = extensions.joinToString(" ") { "*.$it" }
                cmd.add("--file-filter=${extensions.joinToString(", ") { "*.$it" }} | $pattern")
            }
            val out = runCommandOutput(cmd) ?: return null
            return File(out).takeIf { it.exists() }
        }
        if (commandExists("kdialog")) {
            val filter = if (extensions.isEmpty()) "*" else extensions.joinToString(" ") { "*.$it" }
            val out = runCommandOutput(listOf("kdialog", "--getopenfilename", System.getProperty("user.home") ?: ".", filter, "--title", title))
                ?: return null
            return File(out).takeIf { it.exists() }
        }
        return null
    }

    private fun saveFileLinuxNative(title: String, defaultFileName: String): File? {
        val defaultPath = File(System.getProperty("user.home") ?: ".", defaultFileName).absolutePath
        if (commandExists("zenity")) {
            val out = runCommandOutput(
                listOf("zenity", "--file-selection", "--save", "--confirm-overwrite", "--title=$title", "--filename=$defaultPath")
            ) ?: return null
            return File(out)
        }
        if (commandExists("kdialog")) {
            val out = runCommandOutput(listOf("kdialog", "--getsavefilename", defaultPath, "--title", title))
                ?: return null
            return File(out)
        }
        return null
    }

    private fun pickFileSwing(title: String, extensions: List<String>): File? {
        var selected: File? = null
        SwingUtilities.invokeAndWait {
            val chooser = JFileChooser()
            chooser.dialogTitle = title
            if (extensions.isNotEmpty()) {
                chooser.fileFilter = FileNameExtensionFilter(
                    extensions.joinToString(", ") { "*.$it" },
                    *extensions.toTypedArray(),
                )
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                selected = chooser.selectedFile
            }
        }
        return selected
    }

    private fun saveFileSwing(defaultFileName: String): File? {
        var selected: File? = null
        SwingUtilities.invokeAndWait {
            val chooser = JFileChooser()
            chooser.dialogTitle = "导出文件"
            chooser.selectedFile = File(defaultFileName)
            if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                selected = chooser.selectedFile
            }
        }
        return selected
    }

    private fun commandExists(cmd: String): Boolean = runCatching {
        ProcessBuilder("which", cmd).redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false)

    private fun runCommandOutput(cmd: List<String>): String? = runCatching {
        val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
        val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
        if (proc.waitFor() == 0 && output.isNotEmpty()) output else null
    }.getOrNull()

    private val fontCache = ConcurrentHashMap<String, FontFamily>()

    actual fun detectSystemAccentColorArgb(): Int? {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("linux")) {
            detectLinuxPortalAccent()?.let { return it }
            detectKdeQtAccent()?.let { return it }
            detectGtkAccent()?.let { return it }
            return null
        }
        if (os.contains("win")) {
            val out = runCommandOutput(listOf("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\DWM", "/v", "AccentColor"))
            val hex = Regex("0x([0-9a-fA-F]{6,8})").find(out.orEmpty())?.groupValues?.get(1)
            if (hex != null) {
                val abgr = hex.toLongOrNull(16) ?: return null
                val r = (abgr and 0xFF).toInt()
                val g = ((abgr shr 8) and 0xFF).toInt()
                val b = ((abgr shr 16) and 0xFF).toInt()
                return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return null
    }

    private fun detectLinuxPortalAccent(): Int? {
        val out = runCommandOutput(
            listOf(
                "dbus-send", "--session", "--print-reply=literal",
                "--dest=org.freedesktop.portal.Desktop",
                "/org/freedesktop/portal/desktop",
                "org.freedesktop.portal.Settings.Read",
                "string:org.freedesktop.appearance",
                "string:accent-color",
            )
        ) ?: return null
        val doubles = Regex("double\\s+([0-9.eE+-]+)").findAll(out).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
        if (doubles.size >= 3) {
            val r = (doubles[0].coerceIn(0.0, 1.0) * 255.0).toInt()
            val g = (doubles[1].coerceIn(0.0, 1.0) * 255.0).toInt()
            val b = (doubles[2].coerceIn(0.0, 1.0) * 255.0).toInt()
            if (r + g + b > 0) return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return null
    }

    private fun detectKdeQtAccent(): Int? {
        val home = System.getProperty("user.home") ?: return null
        val kdeGlobals = File(home, ".config/kdeglobals")
        if (!kdeGlobals.exists()) return null
        val text = runCatching { kdeGlobals.readText() }.getOrNull() ?: return null
        // Check [General] AccentColor=r,g,b first, then [Colors:Selection] BackgroundNormal=r,g,b
        val accentMatch = Regex("(?m)^AccentColor\\s*=\\s*(\\d+),(\\d+),(\\d+)").find(text)
            ?: Regex("(?s)\\[Colors:Selection].*?BackgroundNormal\\s*=\\s*(\\d+),(\\d+),(\\d+)").find(text)
            ?: return null
        val r = accentMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val g = accentMatch.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val b = accentMatch.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun detectGtkAccent(): Int? {
        val gset = runCommandOutput(listOf("gsettings", "get", "org.gnome.desktop.interface", "accent-color"))
            ?.trim('\'', '"', ' ')?.lowercase()
        when (gset) {
            "blue" -> return 0xFF3584E4.toInt()
            "teal" -> return 0xFF2190A4.toInt()
            "green" -> return 0xFF3A944A.toInt()
            "yellow" -> return 0xFFC88800.toInt()
            "orange" -> return 0xFFED5B00.toInt()
            "red" -> return 0xFFE62D42.toInt()
            "pink" -> return 0xFFD56199.toInt()
            "purple" -> return 0xFF9141AC.toInt()
            "slate" -> return 0xFF6F8396.toInt()
        }
        val home = System.getProperty("user.home") ?: return null
        for (rel in listOf(".config/gtk-4.0/gtk.css", ".config/gtk-3.0/gtk.css")) {
            val css = File(home, rel)
            if (!css.exists()) continue
            val content = runCatching { css.readText() }.getOrNull() ?: continue
            val hex = Regex("@define-color\\s+(?:accent_bg_color|theme_selected_bg_color)\\s+#([0-9a-fA-F]{6})").find(content)?.groupValues?.get(1)
            if (hex != null) {
                return (0xFF000000L or hex.toLong(16)).toInt()
            }
        }
        return null
    }

    actual fun resolveFontFamily(presetOrName: String): FontFamily {
        val clean = presetOrName.trim()
        if (clean.isEmpty() || clean.equals("DEFAULT", ignoreCase = true)) return FontFamily.Default
        if (clean.equals("SANS", ignoreCase = true)) return FontFamily.SansSerif
        if (clean.equals("SERIF", ignoreCase = true)) return FontFamily.Serif
        if (clean.equals("MONO", ignoreCase = true)) return FontFamily.Monospace
        fontCache[clean]?.let { return it }
        val loaded = runCatching {
            val filePath = if (isLinux() && commandExists("fc-match")) {
                runCommandOutput(listOf("fc-match", "-f", "%{file}", clean))
            } else null
            val fontFile = filePath?.let { File(it) }?.takeIf { it.exists() && it.isFile }
            if (fontFile != null && (fontFile.name.endsWith(".ttf", true) || fontFile.name.endsWith(".otf", true))) {
                FontFamily(PlatformFont(fontFile))
            } else {
                FontFamily.Default
            }
        }.getOrDefault(FontFamily.Default)
        fontCache[clean] = loaded
        return loaded
    }

    actual fun openUrl(url: String) {
        runCatching {
            if (isLinux() && commandExists("xdg-open")) {
                ProcessBuilder("xdg-open", url).start()
            } else if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
            }
        }
    }

    actual fun updateSystemBarsAppearance(isDark: Boolean) {
        // Desktop platforms use self-drawn window chrome; no Android system bars.
    }
}
