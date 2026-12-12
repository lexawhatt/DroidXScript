package uz.droidxscript

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class EditorKeyboardTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun softKeyboardReclaimsFileStripAndRestoresItOnDismiss() {
        val view = rule.activity.window.decorView
        val ime = WindowInsetsCompat.Type.ime()
        fun hasStrip() = rule.onAllNodesWithTag("editor_add_file_button").fetchSemanticsNodes().isNotEmpty()
        rule.waitUntil(timeoutMillis = 10000) { hasStrip() }
        rule.onNodeWithTag("editor_code_input").performClick()
        rule.runOnUiThread { WindowCompat.getInsetsController(rule.activity.window, view).show(ime) }
        // Hardware-only keyboards and devices with no configured IME cannot exercise this case.
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        fun visible() = rule.runOnUiThread { ViewCompat.getRootWindowInsets(view)?.isVisible(ime) == true }
        rule.waitUntil(timeoutMillis = 7000) { visible() || android.os.SystemClock.uptimeMillis() >= deadline }
        assumeTrue("Requires a software keyboard", visible())
        rule.waitUntil(timeoutMillis = 5000) { !hasStrip() }
        rule.onNodeWithTag("editor_code_input").assertExists()
        rule.runOnUiThread { WindowCompat.getInsetsController(rule.activity.window, view).hide(ime) }
        rule.waitUntil(timeoutMillis = 5000) { !visible() && hasStrip() }
    }
}
