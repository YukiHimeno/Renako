package renako.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val root = document.getElementById("compose-root") ?: document.body ?: return
    ComposeViewport(root) {
        RenakoWebDemoApp()
    }
}
