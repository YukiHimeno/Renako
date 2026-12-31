package renako.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.window.MochiWindowTitleBar
import kotlin.math.roundToInt

@Composable
actual fun RenakoTitleBar(
    chrome: DesktopWindowChrome?,
    modifier: Modifier,
) {
    if (chrome == null) return
    val dragMod = Modifier.pointerInput(chrome) {
        detectDragGestures { change, dragAmount ->
            change.consume()
            chrome.onDragWindow(dragAmount.x.roundToInt(), dragAmount.y.roundToInt())
        }
    }
    MochiWindowTitleBar(
        title = "Renako",
        onMinimize = chrome.onMinimize,
        onToggleMaximize = chrome.onToggleMaximize,
        onClose = chrome.onClose,
        maximized = chrome.isMaximized(),
        windowActive = chrome.isWindowActive(),
        modifier = modifier.background(MochiTheme.colorScheme.surfaceContainerLow),
        dragModifier = dragMod,
    )
}
