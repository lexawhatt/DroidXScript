package uz.droidxscript

import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry
import uz.droidxscript.runtime.ConsoleEntry
import uz.droidxscript.runtime.ConsoleLevel
import uz.droidxscript.runtime.RuntimeCapabilities
import uz.droidxscript.runtime.RuntimeSnapshot
import uz.droidxscript.runtime.RuntimeStatus
import uz.droidxscript.ui.CodeEditorView
import uz.droidxscript.ui.ProjectEditorTab
import uz.droidxscript.ui.ProjectFilesTab
import uz.droidxscript.ui.ProjectWorkspaceUiState
import uz.droidxscript.ui.WorkspaceDialogHost
import uz.droidxscript.ui.WorkspaceDialogState
import uz.droidxscript.ui.theme.DroidXScriptTheme

class CompactLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val workspace = ProjectWorkspaceUiState(
        srcFiles = listOf(
            ProjectFileEntry("main.js", ProjectFileArea.SRC, 194, 1, true),
            ProjectFileEntry("meh/test.js", ProjectFileArea.SRC, 53, 2, true),
        ),
    )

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
        rule.onNodeWithTag("editor_go_to_line").assertTextEquals("Ln 1:${offset + 1}")
    }

    @Test fun caretIsFullyVisibleAtCompactSizes() {
        // Panel after subtracting header, tabs, system insets and outer padding.
        val panel = mutableStateOf(Triple(336, 361, 1f))
        val code = """
            (async () => {
              console.log("DroidXScript initialized");
              const info = await droidx.device.getInfo();
              console.log("Device", info);
              console.log("SDK", info.sdkLevel);
              const battery = await droidx.device.getBattery();
              console.log("Battery", battery);
            })();
        """.trimIndent()
        val offset = code.indexOf("  console.log(\"Battery") + 5
        rule.setContent {
            val (width, height, scale) = panel.value
            CompositionLocalProvider(LocalDensity provides Density(3f, scale)) {
                DroidXScriptTheme {
                    Surface(Modifier.size(width.dp, height.dp).testTag("panel")) {
                        ProjectEditorTab(
                            code, workspace,
                            RuntimeSnapshot(RuntimeStatus.READY, RuntimeCapabilities(isolateTermination = true)),
                            isRunningInBackground = false,
                            latestConsoleEntry = ConsoleEntry(1, ConsoleLevel.LOG, "Session ready"),
                            showLatestOutputPreview = true,
                            onCodeChanged = {}, onOpenFile = { _, _ -> }, onNewFileClick = {},
                            onSaveClick = {}, onRunFileClick = {}, onRunEntryClick = {},
                            onRunBackgroundClick = {}, onStopBackgroundClick = {},
                            onStopClick = {}, onResetClick = {}, onOpenConsoleClick = {},
                        )
                    }
                }
            }
        }
        val input = rule.onNodeWithTag("editor_code_input")
        input.performClick()
        rule.runOnUiThread {
            val window = rule.activity.window
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.ime())
        }
        rule.waitUntil(timeoutMillis = 7000) {
            rule.onAllNodesWithTag("editor_add_file_button").fetchSemanticsNodes().isEmpty()
        }
        input.performTextInputSelection(TextRange(offset))
        for (size in listOf(panel.value, Triple(296, 235, 1.3f))) {
            rule.runOnIdle { panel.value = size }
            rule.waitForIdle()
            rule.onNodeWithTag("editor_go_to_line").assertIsDisplayed().assertTextEquals("Ln 7:6")
            val field = input.fetchSemanticsNode()
            val view = rule.onNodeWithTag("editor_code_viewport", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(field.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            assertEquals(offset, field.config[SemanticsProperties.TextSelectionRange].end)
            val caret = layouts.single().getCursorRect(offset).translate(field.positionInRoot)
            // The text decoration adds 10 dp horizontally and 8 dp vertically at density 3.
            val top = caret.top + 24
            val bottom = caret.bottom + 24
            val x = caret.left + 30
            val detail = "panel=$size viewport=$view caret=($x, $top..$bottom)"
            Log.i("DroidXLayout", detail)
            assertTrue(detail, top >= view.top && bottom <= view.bottom && x in view.left..view.right)
            rule.onNodeWithContentDescription("More editor actions").assertIsDisplayed()
            capture("editor-${size.first}")
        }
    }

    @Test fun browseAndSearchProjectFolders() {
        var createdIn: Pair<ProjectFileArea, String>? = null
        var opened: String? = null
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(3f, 1f)) {
                DroidXScriptTheme {
                    Surface(Modifier.size(336.dp, 470.dp).testTag("panel")) {
                        ProjectFilesTab(
                            workspace, onOpenFile = { _, path -> opened = path },
                            onNewFileClick = { area, folder -> createdIn = area to folder },
                            onImportFileClick = {}, onExportFileClick = { _, _ -> },
                            onDuplicateFileClick = { _, _ -> }, onRenameFileClick = { _, _ -> },
                            onDeleteFileClick = { _, _ -> }, onSetEntryPoint = {},
                            onExportProjectZipClick = {}, onShareProjectClick = {},
                            onRefreshFilesClick = {}, onFeedback = {},
                        )
                    }
                }
            }
        }
        rule.onNodeWithText("main.js").assertIsDisplayed()
        rule.onNodeWithText("test.js").assertDoesNotExist()
        capture("files-root")
        rule.onNodeWithText("meh").performClick()
        rule.onNodeWithText("test.js").assertIsDisplayed()
        capture("files-folder")
        rule.onNodeWithTag("files_new_button").performClick()
        rule.runOnIdle { assertEquals(ProjectFileArea.SRC to "meh", createdIn) }
        rule.onNodeWithTag("files_up").performClick()
        rule.onNodeWithTag("files_sort").performClick()
        rule.onNodeWithText("Largest first").performClick()
        rule.onNodeWithTag("files_search_input").performTextInput("MEH/test")
        rule.onNodeWithText("main.js").assertDoesNotExist()
        rule.onNodeWithText("test.js").performClick()
        rule.runOnIdle { assertEquals("meh/test.js", opened) }
    }

    @Test fun newFileAppendsToFolderPrefix() {
        var created: Pair<ProjectFileArea, String>? = null
        rule.setContent {
            WorkspaceDialogHost(
                dialogState = WorkspaceDialogState.CreateFile(ProjectFileArea.SRC, "meh"),
                onDismiss = {}, onConfirmCreateProject = { _, _ -> }, onConfirmRenameProject = {},
                onConfirmDeleteProject = {}, onConfirmCreateFile = { area, path -> created = area to path },
                onConfirmRenameFile = { _, _, _ -> }, onConfirmDeleteFile = { _, _ -> },
            )
        }
        rule.onNodeWithTag("create_file_path_input").performTextInput("child.mjs")
        rule.onNodeWithText("Create").performClick()
        rule.runOnIdle { assertEquals(ProjectFileArea.SRC to "meh/child.mjs", created) }
    }
}
