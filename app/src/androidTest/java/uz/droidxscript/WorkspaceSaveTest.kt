package uz.droidxscript

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectRepository
import uz.droidxscript.ui.MainViewModel
import uz.droidxscript.ui.ProjectTab
import java.io.ByteArrayOutputStream

class WorkspaceSaveTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun withProject(checks: (MainViewModel, String) -> Unit) {
        val model = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val state = model.workspaceState
        rule.waitUntil(15000) { state.value.projects.isNotEmpty() && !state.value.isSwitching }
        val original = state.value
        val name = "SaveTest${System.nanoTime()}"
        rule.runOnIdle { model.createProject(name) }
        rule.waitUntil(15000) { state.value.activeProjectName == name && !state.value.isSwitching }
        val id = state.value.activeProjectId
        check(original.projects.none { it.id == id })
        try {
            checks(model, id)
        } finally {
            rule.runOnIdle {
                check(state.value.activeProjectId == id)
                model.deleteActiveProject()
            }
            rule.waitUntil(15000) { state.value.projects.none { it.id == id } && !state.value.isSwitching }
            rule.runOnIdle { model.selectProject(original.activeProjectId) }
            rule.waitUntil(15000) { state.value.activeProjectId == original.activeProjectId && !state.value.isSwitching }
            rule.runOnIdle { model.openProjectFile(original.activeFileArea, original.activeFilePath) }
        }
    }

    @Test fun deletingAnotherFilePreservesThePendingEdit() = withProject { model, id ->
        val area = ProjectFileArea.SRC
        val state = model.workspaceState
        val main = state.value.activeFilePath
        rule.runOnIdle { model.createProjectFile(area, "neighbor.js") }
        rule.waitUntil(10000) { state.value.activeFilePath == "neighbor.js" }
        rule.runOnIdle { model.openProjectFile(area, main) }
        rule.waitUntil(10000) { state.value.activeFilePath == main && !state.value.isSwitching }
        val edit = "console.log('unsaved edit 🚀');"
        rule.runOnIdle {
            model.onCodeChanged(edit)
            model.deleteProjectFile(area, "neighbor.js")
        }
        rule.waitUntil(10000) { state.value.srcFiles.none { it.relativePath == "neighbor.js" } }
        assertEquals(edit, model.editorText.value)
        rule.waitUntil(10000) { !state.value.isDirty }
        val repo = (rule.activity.application as MainApplication).projectRepository
        assertEquals(edit, runBlocking { repo.readFileText(id, area, main) })
    }

    @Test fun failedSaveBlocksExportWithoutDiscardingTheBuffer() = withProject { model, _ ->
        rule.runOnIdle { model.selectProjectTab(ProjectTab.FILES) }
        val edit = "x".repeat(ProjectRepository.MAX_PROJECT_FILE_BYTES + 1)
        rule.runOnIdle { model.onCodeChanged(edit) }
        val sink = ByteArrayOutputStream()
        var opened = false
        val failed = runCatching {
            runBlocking {
                model.exportProjectArchive {
                    opened = true
                    sink
                }
            }
        }.isFailure
        assertTrue("Destination must stay closed on save failure", !opened)
        assertTrue("The export should fail when the open file cannot be saved", failed)
        assertEquals(0, sink.size())
        assertTrue(model.workspaceState.value.isDirty)
        assertEquals(edit, model.editorText.value)
    }

    @Test fun stalePickerResultCannotExportTheCurrentProject() = withProject { model, id ->
        var opened = false
        val failed = runCatching {
            runBlocking {
                model.exportProjectArchive("previous-$id") {
                    opened = true
                    ByteArrayOutputStream()
                }
            }
        }.exceptionOrNull()
        assertTrue(failed is IllegalStateException)
        assertTrue("The destination was opened for the wrong project", !opened)
        assertEquals(id, model.workspaceState.value.activeProjectId)
    }

    @Test fun failedSaveBlocksShortcutReload() = withProject { model, id ->
        rule.runOnIdle { model.selectProjectTab(ProjectTab.FILES) }
        val draft = "y".repeat(ProjectRepository.MAX_PROJECT_FILE_BYTES + 1)
        rule.runOnIdle {
            model.onCodeChanged(draft)
            model.handleShortcutProjectLaunch(id, runInBackground = false)
        }
        // A second operation on the same workspace mutex waits for shortcut handling.
        runCatching { runBlocking { model.exportProjectArchiveToStream(ByteArrayOutputStream()) } }
        assertTrue("The shortcut replaced the unsaved draft", model.editorText.value == draft)
        assertTrue(model.workspaceState.value.isDirty)
    }
}
