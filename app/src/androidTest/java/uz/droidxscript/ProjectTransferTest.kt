package uz.droidxscript

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.ui.MainViewModel
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProjectTransferTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun importFinishesBeforeDocumentStreamCloses() {
        val model = rule.runOnIdle { ViewModelProvider(rule.activity)[MainViewModel::class.java] }
        val state = model.workspaceState
        rule.waitUntil(15000) { state.value.projects.isNotEmpty() && !state.value.isSwitching }
        val original = state.value
        val tab = model.activeProjectTab.value
        val name = "TransferTest${System.nanoTime()}"
        check(original.projects.none { it.name == name })
        val zip = File.createTempFile("transfer", ".zip", rule.activity.cacheDir)
        val code = "console.log('Saved 🚀');"
        try {
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("src/main.js"))
                out.write(code.toByteArray())
                out.closeEntry()
            }
            // A file descriptor, unlike ByteArrayInputStream, stops working on close.
            runBlocking {
                zip.inputStream().use { model.importProjectArchive(it, name) }
            }
            rule.waitUntil(15000) {
                !state.value.isSwitching && (state.value.activeProjectName == name ||
                    state.value.feedbackMessage?.startsWith("Project import failed") == true)
            }
            assertEquals(state.value.feedbackMessage, name, state.value.activeProjectName)
            assertEquals(ProjectFileArea.SRC, state.value.activeFileArea)
            assertEquals(code, model.editorText.value)
            assertTrue(!state.value.isDirty)
        } finally {
            zip.delete()
            val imported = state.value.projects.singleOrNull { it.name == name }
            if (imported != null) {
                check(original.projects.none { it.id == imported.id })
                rule.runOnIdle {
                    check(state.value.activeProjectId == imported.id)
                    model.deleteActiveProject()
                }
                rule.waitUntil(15000) { state.value.projects.none { it.id == imported.id } && !state.value.isSwitching }
                rule.runOnIdle { model.selectProject(original.activeProjectId) }
                rule.waitUntil(15000) { state.value.activeProjectId == original.activeProjectId && !state.value.isSwitching }
                rule.runOnIdle { model.openProjectFile(original.activeFileArea, original.activeFilePath) }
                rule.waitUntil(15000) { state.value.activeFileArea == original.activeFileArea &&
                    state.value.activeFilePath == original.activeFilePath && !state.value.isSwitching }
            }
            rule.runOnIdle { model.selectProjectTab(tab) }
        }
    }
}
