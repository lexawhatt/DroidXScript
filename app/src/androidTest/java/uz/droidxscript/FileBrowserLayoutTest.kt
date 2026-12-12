package uz.droidxscript

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry
import uz.droidxscript.ui.ProjectFilesTab
import uz.droidxscript.ui.ProjectWorkspaceUiState
import uz.droidxscript.ui.WorkspaceDialogHost
import uz.droidxscript.ui.WorkspaceDialogState
import uz.droidxscript.ui.theme.DroidXScriptTheme

class FileBrowserLayoutTest {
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
