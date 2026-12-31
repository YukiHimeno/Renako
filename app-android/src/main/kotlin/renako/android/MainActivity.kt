package renako.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import renako.ui.RenakoApp
import renako.ui.platform.AndroidPlatformHost

class MainActivity : ComponentActivity() {
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        AndroidPlatformHost.onDocumentPicked(this, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AndroidPlatformHost.bind(
            context = applicationContext,
            launchPicker = { mimeTypes -> openDocumentLauncher.launch(mimeTypes) },
            activity = this,
        )
        setContent {
            RenakoApp()
        }
    }
}
