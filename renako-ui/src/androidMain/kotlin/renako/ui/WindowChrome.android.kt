package renako.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
actual fun RenakoTitleBar(
    chrome: DesktopWindowChrome?,
    modifier: Modifier,
) {
    // Android uses native edge-to-edge system bars; no desktop titlebar needed.
}
