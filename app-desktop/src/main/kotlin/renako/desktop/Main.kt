package renako.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import renako.ui.DesktopWindowChrome
import renako.ui.RenakoApp
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

private fun configureDisplayBackend(): Boolean {
    val osName = System.getProperty("os.name").orEmpty().lowercase()
    if (!osName.contains("linux")) return false

    if (System.getenv("RENAKO_FORCE_X11") == "1") return false

    val waylandDisplay = System.getenv("WAYLAND_DISPLAY")
    val javaHome = System.getProperty("java.home").orEmpty()
    val hasWlAwt = File(javaHome, "lib/libawt_wlawt.so").exists()

    val useWayland = !waylandDisplay.isNullOrBlank() && hasWlAwt
    if (useWayland) {
        System.setProperty("awt.toolkit.name", "WLToolkit")
        System.setProperty("compose.swing.render.on.graphics", "true")
        if (System.getProperty("skiko.renderApi").isNullOrBlank()) {
            System.setProperty("skiko.renderApi", "SOFTWARE_FAST")
        }
    }
    return useWayland
}

/**
 * Installs edge/corner drag-to-resize on an undecorated JFrame so floating windows can be
 * resized smoothly on all edges & corners (while tiling WMs like niri also resize freely).
 */
private fun installEdgeResizer(frame: JFrame, target: java.awt.Component) {
    val border = 6
    var edge = 0
    var startScreen: Point? = null
    var startBounds = frame.bounds

    fun detectEdge(x: Int, y: Int, w: Int, h: Int): Int {
        var mask = 0
        if (x <= border) mask = mask or 1 // W
        if (x >= w - border) mask = mask or 2 // E
        if (y <= border) mask = mask or 4 // N
        if (y >= h - border) mask = mask or 8 // S
        return mask
    }

    fun cursorFor(mask: Int): Int = when (mask) {
        1 -> Cursor.W_RESIZE_CURSOR
        2 -> Cursor.E_RESIZE_CURSOR
        4 -> Cursor.N_RESIZE_CURSOR
        8 -> Cursor.S_RESIZE_CURSOR
        5 -> Cursor.NW_RESIZE_CURSOR
        6 -> Cursor.NE_RESIZE_CURSOR
        9 -> Cursor.SW_RESIZE_CURSOR
        10 -> Cursor.SE_RESIZE_CURSOR
        else -> Cursor.DEFAULT_CURSOR
    }

    val listener = object : MouseAdapter() {
        override fun mouseMoved(e: MouseEvent) {
            if (frame.extendedState and Frame.MAXIMIZED_BOTH != 0) return
            val m = detectEdge(e.x, e.y, target.width, target.height)
            target.cursor = Cursor.getPredefinedCursor(cursorFor(m))
        }

        override fun mousePressed(e: MouseEvent) {
            if (frame.extendedState and Frame.MAXIMIZED_BOTH != 0) return
            edge = detectEdge(e.x, e.y, target.width, target.height)
            if (edge != 0) {
                startScreen = MouseInfo.getPointerInfo()?.location ?: e.locationOnScreen
                startBounds = frame.bounds
            }
        }

        override fun mouseDragged(e: MouseEvent) {
            val s0 = startScreen ?: return
            if (edge == 0) return
            val s1 = MouseInfo.getPointerInfo()?.location ?: e.locationOnScreen
            val dx = s1.x - s0.x
            val dy = s1.y - s0.y
            val minW = frame.minimumSize.width
            val minH = frame.minimumSize.height
            var nx = startBounds.x
            var ny = startBounds.y
            var nw = startBounds.width
            var nh = startBounds.height

            if ((edge and 2) != 0) nw = (startBounds.width + dx).coerceAtLeast(minW)
            if ((edge and 8) != 0) nh = (startBounds.height + dy).coerceAtLeast(minH)
            if ((edge and 1) != 0) {
                val candW = (startBounds.width - dx).coerceAtLeast(minW)
                nx = startBounds.x + (startBounds.width - candW)
                nw = candW
            }
            if ((edge and 4) != 0) {
                val candH = (startBounds.height - dy).coerceAtLeast(minH)
                ny = startBounds.y + (startBounds.height - candH)
                nh = candH
            }
            frame.setBounds(nx, ny, nw, nh)
            frame.revalidate()
        }

        override fun mouseReleased(e: MouseEvent) {
            edge = 0
            startScreen = null
        }
    }
    target.addMouseListener(listener)
    target.addMouseMotionListener(listener)
}

fun main() {
    val isWaylandNative = configureDisplayBackend()

    if (isWaylandNative) {
        SwingUtilities.invokeLater {
            var isMaximized by mutableStateOf(false)
            var isWindowActive by mutableStateOf(true)

            val frame = JFrame("Renako").apply {
                isUndecorated = true
                isResizable = true
                defaultCloseOperation = WindowConstants.EXIT_ON_CLOSE
                minimumSize = Dimension(360, 520)
                setSize(1280, 820)
                layout = BorderLayout()
                runCatching {
                    Thread.currentThread().contextClassLoader?.getResourceAsStream("icon.png")?.use { ImageIO.read(it) }
                }.getOrNull()?.let { iconImage = it }
            }

            val chrome = DesktopWindowChrome(
                onMinimize = { frame.extendedState = frame.extendedState or Frame.ICONIFIED },
                onToggleMaximize = {
                    val nowMax = (frame.extendedState and Frame.MAXIMIZED_BOTH) == 0
                    frame.extendedState = if (nowMax) Frame.MAXIMIZED_BOTH else Frame.NORMAL
                    isMaximized = nowMax
                },
                onClose = {
                    frame.dispatchEvent(WindowEvent(frame, WindowEvent.WINDOW_CLOSING))
                },
                onDragWindow = { dx, dy ->
                    if ((frame.extendedState and Frame.MAXIMIZED_BOTH) == 0) {
                        val loc = frame.location
                        frame.setLocation(loc.x + dx, loc.y + dy)
                    }
                },
                isMaximized = { isMaximized },
                isWindowActive = { isWindowActive },
            )

            val panel = ComposePanel().apply {
                setContent {
                    RenakoApp(windowChrome = chrome)
                }
            }
            installEdgeResizer(frame, panel)

            frame.addWindowListener(object : WindowAdapter() {
                override fun windowActivated(e: WindowEvent?) {
                    isWindowActive = true
                    SwingUtilities.invokeLater { panel.requestFocusInWindow() }
                }
                override fun windowDeactivated(e: WindowEvent?) { isWindowActive = false }
            })
            frame.addWindowStateListener {
                isMaximized = (frame.extendedState and Frame.MAXIMIZED_BOTH) != 0
            }

            frame.contentPane.add(panel, BorderLayout.CENTER)
            frame.setLocationRelativeTo(null)
            frame.isVisible = true
            SwingUtilities.invokeLater { panel.requestFocusInWindow() }
        }
    } else {
        application {
            val windowState = rememberWindowState(width = 1280.dp, height = 820.dp)
            var isActive by mutableStateOf(true)
            Window(
                onCloseRequest = ::exitApplication,
                title = "Renako",
                undecorated = true,
                resizable = true,
                state = windowState,
            ) {
                window.minimumSize = Dimension(360, 520)
                runCatching {
                    Thread.currentThread().contextClassLoader?.getResourceAsStream("icon.png")?.use { ImageIO.read(it) }
                }.getOrNull()?.let { window.iconImage = it }
                val chrome = DesktopWindowChrome(
                    onMinimize = { windowState.isMinimized = true },
                    onToggleMaximize = {
                        windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Maximized
                        }
                    },
                    onClose = ::exitApplication,
                    onDragWindow = { dx, dy ->
                        val loc = window.location
                        window.setLocation(loc.x + dx, loc.y + dy)
                    },
                    isMaximized = { windowState.placement == WindowPlacement.Maximized },
                    isWindowActive = { isActive },
                )
                RenakoApp(windowChrome = chrome)
            }
        }
    }
}
