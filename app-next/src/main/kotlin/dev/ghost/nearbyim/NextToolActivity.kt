package dev.ghost.nearbyim

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import dev.ghost.nearbyim.next.NextAccent
import dev.ghost.nearbyim.next.NextTheme

/** A full-screen Next tool with the same appearance and fold-safe area as the main app. */
abstract class NextToolActivity : ComponentActivity() {
    private var foldArea: FoldWindow.SafeArea? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppAppearance.wrap(AppLanguage.wrap(base)))

    protected fun setToolContent(content: @Composable () -> Unit) {
        enableEdgeToEdge()
        val root = ComposeView(this)
        val safeArea = FoldWindow.SafeArea(this, root)
        foldArea = safeArea
        root.setOnApplyWindowInsetsListener { _, insets -> safeArea.windowInsets(insets, 0, 0, 0, 0) }
        root.setContent {
            NextTheme(NextAccent.read(this)) {
                val background = MaterialTheme.colorScheme.surface.toArgb()
                SideEffect { root.setBackgroundColor(background) }
                Surface(Modifier.fillMaxSize(), content = content)
            }
        }
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        foldArea?.start()
    }

    override fun onStop() {
        foldArea?.stop()
        super.onStop()
    }
}
