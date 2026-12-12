package uz.droidxscript

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.ui.CodeEditorView
import uz.droidxscript.ui.theme.DroidXScriptTheme

class EditorCompletionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureReview") != "true") return
        val bitmap = rule.onNodeWithTag("panel").captureToImage().asAndroidBitmap()
        rule.activity.cacheDir.resolve("$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun completionAndChecksUseTheExistingRow() {
        val code = mutableStateOf("const level = await droidx.device.getB")
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(3f, 1f)) {
                DroidXScriptTheme {
                    Surface(Modifier.size(336.dp, 248.dp).testTag("panel")) {
                        CodeEditorView(code.value, "test", "main.js", true, null, { code.value = it })
                    }
                }
            }
        }
        val input = rule.onNodeWithTag("editor_code_input")
        input.performClick()
        input.performTextInputSelection(TextRange(code.value.length))
        val before = rule.onNodeWithTag("editor_code_viewport", true).fetchSemanticsNode().boundsInRoot.height
        rule.mainClock.advanceTimeBy(400)
        rule.waitUntil(5000) { rule.onAllNodesWithTag("complete_getBattery").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("complete_getBattery").assertIsDisplayed()
        assertEquals(before, rule.onNodeWithTag("editor_code_viewport", true).fetchSemanticsNode().boundsInRoot.height)
        capture("editor-assistance")
        rule.onNodeWithTag("complete_getBattery").performClick()
        rule.runOnIdle { assertEquals("const level = await droidx.device.getBattery()", code.value) }
        rule.onNodeWithTag("editor_undo_button").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(code.value.endsWith("getB")) }
        input.performTextInput("atery()")
        rule.onNodeWithTag("editor_checks").performClick()
        val offset = code.value.indexOf("getBatery")
        rule.waitUntil(5000) { rule.onAllNodesWithTag("issue_$offset").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("issue_$offset").performClick()
        rule.onNodeWithText("Ln 1:${offset + 1}").assertExists()
    }
}
