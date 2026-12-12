package uz.droidxscript

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import uz.droidxscript.projects.ProjectArchiveManager
import uz.droidxscript.projects.ProjectRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/** Opt-in measurement on a disposable project. No timing threshold in the regression suite. */
class ArchiveExportBenchmark {
    @Test fun exportManySmallModules() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmarkArchive") == "true")
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "archive-bench").toFile()
        try {
            val repo = ProjectRepository(root)
            val project = repo.createProject("Bench", initialMainCode = "42")
            val manager = ProjectArchiveManager(repo)
            val dir = File(root, "projects/${project.id}/src")
            val fixture = "console.log('Hello');\n".repeat(45).toByteArray()
            for (n in 1..200) File(dir, "m$n.js").writeBytes(fixture)
            val samples = mutableListOf<Long>()
            repeat(10) { trial ->
                val sink = ByteArrayOutputStream()
                val start = SystemClock.elapsedRealtimeNanos()
                manager.exportProjectToZip(project.id, sink)
                val elapsed = SystemClock.elapsedRealtimeNanos() - start
                if (trial >= 3) samples.add(elapsed)
                // Verify all modules and metadata outside the timed interval.
                ZipInputStream(sink.toByteArray().inputStream()).use { zip ->
                    var count = 0
                    while (zip.nextEntry != null) {
                        count++
                        zip.closeEntry()
                    }
                    assertEquals(203, count)
                }
            }
            Log.i("DroidXArchive", "samplesNs=$samples medianNs=${samples.sorted()[samples.size / 2]}")
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}
