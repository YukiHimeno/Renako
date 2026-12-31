package renako.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Desktop window chrome controller for self-drawn `MochiWindowTitleBar`.
 * Null on Android (where system bars handle windowing).
 */
class DesktopWindowChrome(
    val onMinimize: () -> Unit,
    val onToggleMaximize: () -> Unit,
    val onClose: () -> Unit,
    val onDragWindow: (dxPx: Int, dyPx: Int) -> Unit,
    val isMaximized: () -> Boolean,
    val isWindowActive: () -> Boolean,
)

@Composable
expect fun RenakoTitleBar(
    chrome: DesktopWindowChrome?,
    modifier: Modifier = Modifier,
)
