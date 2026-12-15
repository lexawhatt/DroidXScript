package uz.droidxscript

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uz.droidxscript.projects.BridgeCapability
import uz.droidxscript.projects.CustomStrictAllowlist
import uz.droidxscript.projects.ProjectArchiveManager
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectPolicy
import uz.droidxscript.projects.ProjectRepository
import uz.droidxscript.projects.StrictAllowlistCategory
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.runtime.ExecutionResult
import uz.droidxscript.runtime.ProjectRuntimeManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Physical-device instrumentation tests for independent Projects, per-project console/fs/storage/
 * module isolation, custom STRICT allowlists & capability toggles, dedicated REPL, and ZIP archives.
 */
@RunWith(AndroidJUnit4::class)
class ProjectAndReplIntegrationTest {

    private lateinit var app: MainApplication
    private lateinit var projectRepository: ProjectRepository
    private lateinit var projectArchiveManager: ProjectArchiveManager
    private lateinit var projectRuntimeManager: ProjectRuntimeManager

    private val createdProjectIds = mutableListOf<String>()

    @Before
    fun setUp() {
        app = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .applicationContext as MainApplication
        projectRepository = app.projectRepository
        projectArchiveManager = app.projectArchiveManager
        projectRuntimeManager = app.projectRuntimeManager
    }

    @After
    fun tearDown() = runBlocking {
        for (id in createdProjectIds.reversed()) {
            projectRuntimeManager.closeProjectSession(id)
            runCatching { app.scriptStorageStore.deleteStorage(id) }
            runCatching { projectRepository.deleteProject(id) }
        }
        createdProjectIds.clear()
        projectRuntimeManager.replSession.clearConsole()
        projectRuntimeManager.replSession.reset()
        Unit
    }

    @Test
    fun stoppedEvaluationDoesNotPolluteReplacementConsole() = runBlocking {
        val project = projectRepository.createProject("StopFixture").also { createdProjectIds += it.id }
        val session = projectRuntimeManager.ensureProjectLoaded(project.id, project.name)
        val caps = session.initialize().capabilities
        org.junit.Assume.assumeTrue(caps.canStopIsolate && caps.bridgeAvailable)
        val pending = async { session.execute("console.log('pending fixture'); await droidx.time.sleep(20000);") }
        withTimeout(5000) {
            while (session.consoleEntries.value.none { it.message.contains("pending fixture") }) delay(25)
        }
        session.stopExecution()
        withTimeout(5000) { pending.await() }
        assertFalse(session.consoleEntries.value.any { it.message.contains("IsolateTerminated") })
        session.execute("throw new Error('current fixture failure');")
        assertTrue(session.consoleEntries.value.any { it.message.contains("current fixture failure") })
    }

    @Test
    fun test1_multiProjectCompleteIsolationOnSharedSandbox() = runBlocking {
        val alpha = projectRepository.createProject("AlphaProject").also { createdProjectIds += it.id }
        val beta = projectRepository.createProject("BetaProject").also { createdProjectIds += it.id }

        projectRepository.createSourceFile(alpha.id, "helper.js", "exports.tag = 'ALPHA_MOD';")
        projectRepository.createSourceFile(beta.id, "helper.js", "exports.tag = 'BETA_MOD';")

        val sessionA = projectRuntimeManager.ensureProjectLoaded(alpha.id, alpha.name)
        val sessionB = projectRuntimeManager.ensureProjectLoaded(beta.id, beta.name)
        sessionA.clearConsole()
        sessionB.clearConsole()

        val resA = sessionA.execute(
            """
            console.log("ONLY_ALPHA_LOG");
            const mod = require("./helper.js");
            await droidx.storage.set("who", "alpha");
            await droidx.fs.writeText("shared_name.txt", "alpha-data");
            ({ modTag: mod.tag, store: await droidx.storage.get("who"), fs: await droidx.fs.readText("shared_name.txt") });
            """.trimIndent()
        )
        assertTrue("Expected Alpha Success, got $resA", resA is ExecutionResult.Success)
        val jsonA = JSONObject(requireNotNull((resA as ExecutionResult.Success).value))
        assertEquals("ALPHA_MOD", jsonA.getString("modTag"))
        assertEquals("alpha", jsonA.getString("store"))
        assertEquals("alpha-data", jsonA.getString("fs"))

        val resB = sessionB.execute(
            """
            console.log("ONLY_BETA_LOG");
            const mod = require("./helper.js");
            const leakedStore = await droidx.storage.get("who", "MISSING");
            const leakedFs = await droidx.fs.exists("shared_name.txt");
            await droidx.storage.set("who", "beta");
            await droidx.fs.writeText("shared_name.txt", "beta-data");
            ({ modTag: mod.tag, leakedStore, leakedFs, ownStore: await droidx.storage.get("who") });
            """.trimIndent()
        )
        assertTrue("Expected Beta Success, got $resB", resB is ExecutionResult.Success)
        val jsonB = JSONObject(requireNotNull((resB as ExecutionResult.Success).value))
        assertEquals("BETA_MOD", jsonB.getString("modTag"))
        assertEquals("MISSING", jsonB.getString("leakedStore"))
        assertFalse(jsonB.getBoolean("leakedFs"))
        assertEquals("beta", jsonB.getString("ownStore"))

        // Alpha still reads its own fs/storage untouched & consoles are strictly separated
        val verifyAlpha = sessionA.execute("""({ fs: await droidx.fs.readText("shared_name.txt"), store: await droidx.storage.get("who") });""")
        val jsonA2 = JSONObject(requireNotNull((verifyAlpha as ExecutionResult.Success).value))
        assertEquals("alpha-data", jsonA2.getString("fs"))
        assertEquals("alpha", jsonA2.getString("store"))

        val alphaMessages = sessionA.consoleEntries.value.map { it.message }
        val betaMessages = sessionB.consoleEntries.value.map { it.message }
        assertTrue(alphaMessages.any { it.contains("ONLY_ALPHA_LOG") })
        assertFalse(alphaMessages.any { it.contains("ONLY_BETA_LOG") })
        assertTrue(betaMessages.any { it.contains("ONLY_BETA_LOG") })
        assertFalse(betaMessages.any { it.contains("ONLY_ALPHA_LOG") })
    }

    @Test
    fun test2_perProjectCustomStrictAllowlistAndCapabilityPolicy() = runBlocking {
        val strictProj = projectRepository.createProject("StrictCustom").also { createdProjectIds += it.id }
        val fullProj = projectRepository.createProject("FullOpen").also { createdProjectIds += it.id }

        val customPolicy = ProjectPolicy(
            reflectionMode = ReflectionAccessMode.STRICT,
            enabledCapabilities = BridgeCapability.entries.toSet() - BridgeCapability.HTTP,
            strictAllowlist = CustomStrictAllowlist().addItem(StrictAllowlistCategory.CLASSES, "java.net.URI"),
        )
        projectRepository.savePolicy(strictProj.id, customPolicy)

        val sessionStrict = projectRuntimeManager.ensureProjectLoaded(strictProj.id, strictProj.name)
        val sessionFull = projectRuntimeManager.ensureProjectLoaded(fullProj.id, fullProj.name)
        projectRuntimeManager.applyProjectPolicy(strictProj.id, customPolicy)

        val strictRes = sessionStrict.execute(
            """
            const mode = await droidx.android.getAccessMode();
            let httpErr = null;
            try {
              await droidx.http.get("https://127.0.0.1:1/nope");
            } catch (e) {
              httpErr = e.code;
            }
            let runtimeErr = null;
            try {
              await droidx.android.invokeStatic("java.lang.Runtime", "getRuntime", []);
            } catch (e) {
              runtimeErr = e.code;
            }
            const uri = await droidx.android.invokeStatic("java.net.URI", "create", ["https://droidx.uz/p"]);
            const host = await uri.getHost();
            ({ mode, httpErr, runtimeErr, host });
            """.trimIndent()
        )
        assertTrue("Expected Strict Success, got $strictRes", strictRes is ExecutionResult.Success)
        val sJson = JSONObject(requireNotNull((strictRes as ExecutionResult.Success).value))
        assertEquals("STRICT", sJson.getString("mode"))
        assertEquals("ACCESS_DENIED", sJson.getString("httpErr"))
        assertEquals("ACCESS_DENIED", sJson.getString("runtimeErr"))
        assertEquals("droidx.uz", sJson.getString("host"))

        // Concurrent full project remains FULL_HOST_ACCESS
        val fullRes = sessionFull.execute(
            """
            const mode = await droidx.android.getAccessMode();
            const rt = await droidx.android.invokeStatic("java.lang.Runtime", "getRuntime", []);
            const cpus = await rt.availableProcessors();
            ({ mode, cpus });
            """.trimIndent()
        )
        assertTrue("Expected Full Success, got $fullRes", fullRes is ExecutionResult.Success)
        val fJson = JSONObject(requireNotNull((fullRes as ExecutionResult.Success).value))
        assertEquals("FULL_HOST_ACCESS", fJson.getString("mode"))
        assertTrue(fJson.getInt("cpus") >= 1)
    }

    @Test
    fun test3_dedicatedReplSessionIsolatedFromProjects() = runBlocking {
        val proj = projectRepository.createProject("ProjSeparate").also { createdProjectIds += it.id }
        val projSession = projectRuntimeManager.ensureProjectLoaded(proj.id, proj.name)
        val replSession = projectRuntimeManager.replSession

        val r1 = replSession.execute("let replOnlyVar = 77;", echoInput = true)
        assertTrue("Expected REPL Success, got $r1", r1 is ExecutionResult.Success)
        val r2 = replSession.execute("replOnlyVar + 23;", echoInput = true)
        assertEquals("100", (r2 as ExecutionResult.Success).value)
        val r3 = replSession.execute("await droidx.device.getLocale();", echoInput = true)
        assertTrue(r3 is ExecutionResult.Success)
        assertTrue(JSONObject((r3 as ExecutionResult.Success).value!!).getString("timezoneId").isNotBlank())

        // Project isolate does not see REPL variables
        val checkProj = projSession.execute("typeof replOnlyVar;")
        assertEquals("undefined", (checkProj as ExecutionResult.Success).value)
    }

    @Test
    fun test4_projectZipArchiveExportAndImportOnDevice() = runBlocking {
        val orig = projectRepository.createProject(
            name = "PackMe",
            initialMainCode = """
                const lib = require('./utils/lib.js');
                ({ msg: lib.msg, cfg: await droidx.fs.readText('cfg.txt') });
            """.trimIndent(),
        ).also { createdProjectIds += it.id }
        projectRepository.createSourceFile(orig.id, "utils/lib.js", "exports.msg = 'packed-ok';")
        projectRepository.writeFileText(orig.id, ProjectFileArea.DATA, "cfg.txt", "cfg-value")
        projectRepository.savePolicy(
            orig.id,
            ProjectPolicy(
                reflectionMode = ReflectionAccessMode.STRICT,
                enabledCapabilities = BridgeCapability.entries.toSet() - BridgeCapability.CLIPBOARD,
            ),
        )

        val baos = ByteArrayOutputStream()
        projectArchiveManager.exportProjectToZip(orig.id, baos)

        val imported = projectArchiveManager.importProjectFromZip(ByteArrayInputStream(baos.toByteArray()), "fallback")
            .also { createdProjectIds += it.id }
        assertEquals("PackMe 2", imported.name)

        val importedPolicy = projectRepository.loadPolicy(imported.id)
        assertEquals(ReflectionAccessMode.STRICT, importedPolicy.reflectionMode)
        assertFalse(importedPolicy.isNamespaceAllowed("clipboard"))

        val sessionImported = projectRuntimeManager.ensureProjectLoaded(imported.id, imported.name)
        val mainSource = projectRepository.readFileText(imported.id, ProjectFileArea.SRC, imported.entryPoint)
        val execRes = sessionImported.execute(mainSource)
        assertTrue("Expected Imported Exec Success, got $execRes", execRes is ExecutionResult.Success)
        val json = JSONObject(requireNotNull((execRes as ExecutionResult.Success).value))
        assertEquals("packed-ok", json.getString("msg"))
        assertEquals("cfg-value", json.getString("cfg"))
    }
}
