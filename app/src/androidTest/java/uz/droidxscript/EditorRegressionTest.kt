package uz.droidxscript

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ConsoleLevel
import uz.droidxscript.ui.CodeEditorView
import uz.droidxscript.ui.ConsoleOutputPane

class EditorRegressionTest {
    @get:Rule val rule = createComposeRule()

    private fun scroll() = rule.onNodeWithTag("editor_code_viewport", useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun shrinkViewportAndJumpBackWithoutEditing() {
        val height = mutableStateOf(360.dp)
        val code = (1..20).joinToString("\n") { "line $it" }
        rule.setContent {
            Box(Modifier.height(height.value)) {
                CodeEditorView(code, "a", "a.js", true, 19, {})
            }
        }
        val field = rule.onNodeWithTag("editor_code_input")
        field.performTextInputSelection(TextRange(code.indexOf("line 7") + 5))
        rule.onNodeWithTag("editor_go_to_line").assertTextEquals("Ln 7:6")
        val before = scroll()
        rule.runOnIdle { height.value = 164.dp }
        rule.waitForIdle()
        val after = scroll()
        assertTrue("Expected the viewport to follow line 7, got $before -> $after", after > before)
        rule.onNodeWithTag("editor_jump_error").performScrollTo().performClick()
        rule.onNodeWithTag("editor_go_to_line").assertTextEquals("Ln 19:1")
        assertTrue(scroll() > after)
        rule.onNodeWithTag("editor_go_to_line").assertIsDisplayed().performClick()
        rule.onNodeWithTag("editor_line_input").performTextInput("1")
        rule.onNodeWithText("Go").performClick()
        rule.onNodeWithTag("editor_go_to_line").assertTextEquals("Ln 1:1")
        assertEquals(0f, scroll(), 1f)
    }

    @Test fun replaceAllIsOneUndoStep() {
        val code = mutableStateOf("a".repeat(750))
        rule.setContent {
            CodeEditorView(code.value, "a", "a.js", true, null, { code.value = it })
        }
        rule.onNodeWithTag("editor_find_toggle").performScrollTo().performClick()
        rule.onNodeWithTag("editor_find_input").performTextInput("a")
        rule.onNodeWithTag("editor_replace_input").performTextInput("b")
        rule.waitUntil(timeoutMillis = 5000) {
            rule.onAllNodesWithText("1/750").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Replace All").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("b".repeat(750), code.value) }
        rule.onNodeWithTag("editor_undo_button").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("a".repeat(750), code.value) }
    }

    @Test fun hidingSearchRestoresConsoleAndFollowCanBePaused() {
        val entries = listOf(
            ConsoleEntry(1, ConsoleLevel.LOG, "one"),
            ConsoleEntry(2, ConsoleLevel.LOG, "two"),
        )
        rule.setContent { ConsoleOutputPane(entries) }
        rule.onNodeWithTag("console_follow").performScrollTo().performClick().assertIsNotSelected()
        rule.onNodeWithText("Search").performScrollTo().performClick()
        rule.onNodeWithTag("console_search_input").performTextInput("two")
        rule.onNodeWithText("[LOG] one").assertDoesNotExist()
        rule.onNodeWithText("Hide Find").performScrollTo().performClick()
        rule.onNodeWithText("[LOG] one").assertExists()
    }
}
