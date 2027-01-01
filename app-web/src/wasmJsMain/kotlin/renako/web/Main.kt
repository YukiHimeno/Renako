package renako.web

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document

@JsFun("() => { if (typeof window.__renakoHideLoader === 'function') window.__renakoHideLoader(); }")
private external fun notifyRenakoMounted()

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val root = document.getElementById("compose-root") ?: document.body ?: return
    ComposeViewport(root) {
        LaunchedEffect(Unit) {
            notifyRenakoMounted()
        }
        RenakoWebDemoApp()
    }
}
