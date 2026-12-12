package uz.droidxscript.projects

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.scripts.ScriptRepository
import uz.droidxscript.storage.ScriptStorageStore
import uz.droidxscript.storage.WorkspaceFileStore
import java.io.File

class ProjectRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun firstInit_migratesLegacyScriptsWorkspaceAndStorageIntoDefaultProject() = runTest {
        val baseDir = tempFolder.newFolder("legacy_root")
        val scriptsDir = File(baseDir, ScriptRepository.SCRIPTS_DIR_NAME).apply { mkdirs() }
        File(scriptsDir, "main.js").writeText("console.log('migrated-main');", Charsets.UTF_8)
        File(scriptsDir, "h1.js").writeText("exports.n = 7;", Charsets.UTF_8)
        val index = JSONObject().put(
            "scripts",
            JSONArray()
                .put(JSONObject().put("id", "main").put("name", "main.js").put("fileName", "main.js").put("isDefault", true))
                .put(JSONObject().put("id", "h1").put("name", "helper.js").put("fileName", "h1.js").put("isDefault", false)),
        )
        File(scriptsDir, ScriptRepository.INDEX_FILE_NAME).writeText(index.toString(), Charsets.UTF_8)

        val wsDir = File(baseDir, WorkspaceFileStore.WORKSPACE_DIR_NAME).apply { mkdirs() }
        File(wsDir, "notes.txt").writeText("hello ws", Charsets.UTF_8)

        val storageDir = File(baseDir, ScriptStorageStore.STORAGE_DIR_NAME).apply { mkdirs() }
        File(storageDir, "main.json").writeText("""{"version":1,"entries":{"k":"v"}}""", Charsets.UTF_8)

        val repo = ProjectRepository(baseDir)
        val projects = repo.listProjects()
        assertEquals(1, projects.size)
        val def = projects.first()
        assertEquals(ProjectRepository.DEFAULT_PROJECT_ID, def.id)
        assertTrue(def.isDefault)
        assertEquals("console.log('migrated-main');", repo.readFileText(def.id, ProjectFileArea.SRC, "main.js"))
        assertEquals("exports.n = 7;", repo.readFileText(def.id, ProjectFileArea.SRC, "helper.js"))
        assertEquals("hello ws", repo.readFileText(def.id, ProjectFileArea.DATA, "notes.txt"))
        assertTrue(File(storageDir, "${ProjectRepository.DEFAULT_PROJECT_ID}.json").exists())
        // Legacy files are preserved untouched
        assertTrue(File(scriptsDir, "main.js").exists())
    }

    @Test
    fun projectAndFileCrud_duplicateEntryPointImportAndPolicyPersistence() = runTest {
        val baseDir = tempFolder.newFolder("projects_root")
        val repo = ProjectRepository(baseDir)

        val proj = repo.createProject("SensorBot")
        assertEquals("SensorBot", proj.name)
        assertFalse(proj.isDefault)
        assertEquals("main.js", proj.entryPoint)

        // Nested source file creation, rename, entryPoint update, and last-file guard
        val util = repo.createSourceFile(proj.id, "utils/math", "exports.sq = (x) => x * x;")
        assertEquals("utils/math.js", util.relativePath)

        val renamed = repo.renameFile(proj.id, ProjectFileArea.SRC, "main.js", "boot.js")
        assertEquals("boot.js", renamed.relativePath)
        assertEquals("boot.js", repo.getProject(proj.id).entryPoint)

        val entryUpdated = repo.setEntryPoint(proj.id, "utils/math.js")
        assertEquals("utils/math.js", entryUpdated.entryPoint)

        repo.deleteFile(proj.id, ProjectFileArea.SRC, "boot.js")
        // Cannot delete last remaining file in src/
        assertTrue(runCatching { repo.deleteFile(proj.id, ProjectFileArea.SRC, "utils/math.js") }.isFailure)

        // Arbitrary file import routes .js -> src/ and non-JS -> data/, deduplicating collisions
        val importedJs = repo.importArbitraryFile(proj.id, "plugin.js", "// p1".toByteArray(Charsets.UTF_8))
        assertEquals(ProjectFileArea.SRC, importedJs.area)
        assertEquals("plugin.js", importedJs.relativePath)
        val importedJsDup = repo.importArbitraryFile(proj.id, "plugin.js", "// p2".toByteArray(Charsets.UTF_8))
        assertEquals("plugin_2.js", importedJsDup.relativePath)

        val importedJson = repo.importArbitraryFile(proj.id, "cfg.json", """{"ok":true}""".toByteArray(Charsets.UTF_8))
        assertEquals(ProjectFileArea.DATA, importedJson.area)
        assertEquals("""{"ok":true}""", repo.readFileText(proj.id, ProjectFileArea.DATA, "cfg.json"))

        // createDataFile and duplicateFile (preserving subfolder)
        val createdData = repo.createDataFile(proj.id, "nested/info.json", """{"v":1}""")
        assertEquals("nested/info.json", createdData.relativePath)
        assertTrue(runCatching { repo.createDataFile(proj.id, "nested/info.json", "dup") }.isFailure)
        val dupData = repo.duplicateFile(proj.id, ProjectFileArea.DATA, "nested/info.json")
        assertEquals("nested/info_2.json", dupData.relativePath)
        assertEquals("""{"v":1}""", repo.readFileText(proj.id, ProjectFileArea.DATA, "nested/info_2.json"))
        val dupSrc = repo.duplicateFile(proj.id, ProjectFileArea.SRC, "utils/math.js")
        assertEquals("utils/math_2.js", dupSrc.relativePath)

        // Policy persistence including custom STRICT allowlist and disabled capability
        val customPolicy = ProjectPolicy(
            reflectionMode = ReflectionAccessMode.STRICT,
            enabledCapabilities = setOf(BridgeCapability.DEVICE, BridgeCapability.ANDROID_REFLECTION),
            strictAllowlist = CustomStrictAllowlist().addItem(StrictAllowlistCategory.CLASSES, "java.net.URI"),
        )
        repo.savePolicy(proj.id, customPolicy)
        val loadedPolicy = repo.loadPolicy(proj.id)
        assertEquals(ReflectionAccessMode.STRICT, loadedPolicy.reflectionMode)
        assertFalse(loadedPolicy.isNamespaceAllowed("http"))
        assertTrue(loadedPolicy.isNamespaceAllowed("device"))
        assertTrue("java.net.URI" in loadedPolicy.strictAllowlist.allowedClasses)

        // Duplicate project copies files + policy cleanly
        val dup = repo.duplicateProject(proj.id)
        assertEquals("SensorBot Copy", dup.name)
        assertEquals(ReflectionAccessMode.STRICT, repo.loadPolicy(dup.id).reflectionMode)
        assertEquals("""{"ok":true}""", repo.readFileText(dup.id, ProjectFileArea.DATA, "cfg.json"))

        // Default project protected from deletion; custom projects can be deleted
        assertTrue(runCatching { repo.deleteProject(ProjectRepository.DEFAULT_PROJECT_ID) }.isFailure)
        repo.deleteProject(dup.id)
        repo.deleteProject(proj.id)
        assertEquals(1, repo.listProjects().size)

        // Background config persistence including restartOnCrash
        val bgUpdated = repo.updateBackgroundConfig(
            projectId = ProjectRepository.DEFAULT_PROJECT_ID,
            keepAlive = true,
            autoStartOnBoot = true,
            wakeLock = true,
            restartOnCrash = true,
        )
        assertTrue(bgUpdated.keepAlive)
        assertTrue(bgUpdated.autoStartOnBoot)
        assertTrue(bgUpdated.wakeLock)
        assertTrue(bgUpdated.restartOnCrash)
        val reloaded = repo.getProject(ProjectRepository.DEFAULT_PROJECT_ID)
        assertTrue(reloaded.keepAlive && reloaded.autoStartOnBoot && reloaded.wakeLock && reloaded.restartOnCrash)

        // Starter template creation applies code and flags
        val tplProj = repo.createProject("SrvTpl", template = ProjectTemplates.LOCAL_HTTP_SERVER)
        assertTrue(tplProj.keepAlive)
        assertTrue(tplProj.restartOnCrash)
        assertTrue(repo.readFileText(tplProj.id, ProjectFileArea.SRC, tplProj.entryPoint).contains("droidx.server.create()"))
        repo.deleteProject(tplProj.id)

        // Policy v1/v2 -> v3 upgrade enables newly introduced capabilities automatically
        val v1Json = JSONObject()
            .put("version", 1)
            .put("reflectionMode", ReflectionAccessMode.STRICT.name)
            .put("enabledCapabilities", JSONArray(listOf(BridgeCapability.DEVICE.name)))
        val upgraded = ProjectPolicy.fromJson(v1Json)
        assertTrue(upgraded.isNamespaceAllowed("device"))
        assertTrue(upgraded.isNamespaceAllowed("notifications"))
        assertTrue(upgraded.isNamespaceAllowed("lifecycle"))
        assertTrue(upgraded.isNamespaceAllowed("scheduler"))
        assertTrue(upgraded.isNamespaceAllowed("env"))
        assertTrue(upgraded.isNamespaceAllowed("server"))
        assertTrue(upgraded.isNamespaceAllowed("intents"))
        assertTrue(upgraded.isNamespaceAllowed("events"))
        assertFalse(upgraded.isNamespaceAllowed("http"))
    }

    @Test
    fun sourceExtensionsAndLimitsSurviveCreateAndRename() = runTest {
        val repo = ProjectRepository(tempFolder.newFolder("module_files"))
        val id = repo.createProject("Modules").id
        val created = repo.createSourceFile(id, "lib/start.mjs")
        assertEquals("lib/start.mjs", created.relativePath)
        val moved = repo.renameFile(id, ProjectFileArea.SRC, created.relativePath, "boot.cjs")
        assertEquals("boot.cjs", moved.relativePath)
        assertTrue(runCatching {
            repo.renameFile(id, ProjectFileArea.SRC, "boot.cjs", "a".repeat(ProjectRepository.MAX_RELATIVE_PATH_LENGTH))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            repo.createSourceFile(id, "large.js", "a".repeat(ProjectRepository.MAX_PROJECT_FILE_BYTES + 1))
        }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listOf("boot.cjs", "main.js"), repo.listFiles(id, ProjectFileArea.SRC).map { it.relativePath })
    }
}
