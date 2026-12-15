package uz.droidxscript.projects

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveTransferTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun repeatedSharesKeepBothVersionsAvailable() = runTest {
        val repo = ProjectRepository(temp.newFolder())
        val cache = temp.newFolder()
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("My example", initialMainCode = "first")
        val first = manager.exportProjectToCacheFile(project.id, cache)
        val original = first.readBytes()
        repo.writeFileText(project.id, ProjectFileArea.SRC, "main.js", "second")
        val second = manager.exportProjectToCacheFile(project.id, cache)
        assertNotEquals(first, second)
        assertArrayEquals(original, first.readBytes())
        val copy = manager.importProjectFromZip(second.inputStream())
        assertEquals("second", repo.readFileText(copy.id, ProjectFileArea.SRC, "main.js"))
    }

    @Test fun exportAccountsForMetadataWithinTheEntryLimit() = runTest {
        val base = temp.newFolder()
        val repo = ProjectRepository(base)
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("Many files")
        val dir = File(base, "projects/${project.id}/data")
        // Project metadata, policy and main.js occupy three entries.
        repeat(ProjectArchiveManager.MAX_ARCHIVE_ENTRIES - 3) { File(dir, "$it.txt").writeText("a") }
        manager.exportProjectToZip(project.id, ByteArrayOutputStream())
        File(dir, "one-more.txt").writeText("b")
        val sink = ByteArrayOutputStream()
        val result = runCatching { manager.exportProjectToZip(project.id, sink) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, sink.size())
    }

    @Test fun exportCountsMetadataBytesBeforeWriting() = runTest {
        val base = temp.newFolder()
        val repo = ProjectRepository(base)
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("Large", initialMainCode = "")
        val dir = File(base, "projects/${project.id}/data")
        val chunk = ByteArray(ProjectRepository.MAX_PROJECT_FILE_BYTES)
        repeat((ProjectArchiveManager.MAX_ARCHIVE_TOTAL_BYTES / chunk.size).toInt()) {
            File(dir, "$it.bin").writeBytes(chunk)
        }
        val sink = ByteArrayOutputStream()
        val result = runCatching { manager.exportProjectToZip(project.id, sink) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, sink.size())
    }

    @Test fun projectDataWithTmpExtensionSurvivesRoundTrip() = runTest {
        val base = temp.newFolder()
        val repo = ProjectRepository(base)
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("Files")
        repo.writeFileText(project.id, ProjectFileArea.DATA, "scratch.tmp", "useful")
        File(base, "projects/${project.id}/data/.scratch.tmp.droidx.tmp").writeText("internal")
        val zip = ByteArrayOutputStream()
        manager.exportProjectToZip(project.id, zip)
        val copy = manager.importProjectFromZip(zip.toByteArray().inputStream())
        val listing = repo.listFiles(copy.id, ProjectFileArea.DATA)
        assertEquals(listOf("scratch.tmp"), listing.map { it.relativePath })
        assertEquals("useful", repo.readFileText(copy.id, ProjectFileArea.DATA, "scratch.tmp"))
    }

    @Test fun failedImportLeavesNoNewProjectOrFiles() = runTest {
        val base = temp.newFolder()
        val repo = ProjectRepository(base)
        val manager = ProjectArchiveManager(repo)
        val existing = repo.listProjects()
        val root = File(base, ProjectRepository.PROJECTS_DIR_NAME)
        val before = root.list()!!.toSet()
        val sink = ByteArrayOutputStream()
        ZipOutputStream(sink).use { zip ->
            for (name in listOf("src/main.js", "data/note", "data/note/child.txt")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(42)
                zip.closeEntry()
            }
        }
        val result = runCatching { manager.importProjectFromZip(sink.toByteArray().inputStream()) }
        assertFalse(result.isSuccess)
        assertEquals(existing, repo.listProjects())
        assertEquals(before, root.list()!!.toSet())
    }

    @Test fun destinationOpensOnlyAfterCapturingTheSourceFiles() = runTest {
        val base = temp.newFolder()
        val repo = ProjectRepository(base)
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("Snapshot", initialMainCode = "before")
        val sink = ByteArrayOutputStream()
        manager.exportProjectToZip(project.id) {
            File(base, "projects/${project.id}/src/main.js").writeText("after")
            sink
        }
        val copy = manager.importProjectFromZip(sink.toByteArray().inputStream())
        assertEquals("before", repo.readFileText(copy.id, ProjectFileArea.SRC, "main.js"))
        assertEquals("after", repo.readFileText(project.id, ProjectFileArea.SRC, "main.js"))
    }

    @Test fun expiredSharesAreRemovedWithoutTouchingRecentVersions() = runTest {
        val repo = ProjectRepository(temp.newFolder())
        val cache = temp.newFolder()
        val manager = ProjectArchiveManager(repo)
        val project = repo.createProject("Share")
        val old = manager.exportProjectToCacheFile(project.id, cache)
        check(old.parentFile!!.setLastModified(System.currentTimeMillis() - 48L * 60 * 60 * 1000))
        val fresh = manager.exportProjectToCacheFile(project.id, cache)
        assertFalse(old.exists())
        assertTrue(fresh.isFile)
    }

    @Test fun duplicateNormalizedNamesFailBeforeCreatingAProject() = runTest {
        val repo = ProjectRepository(temp.newFolder())
        val manager = ProjectArchiveManager(repo)
        val before = repo.listProjects()
        val sink = ByteArrayOutputStream()
        ZipOutputStream(sink).use { zip ->
            for (name in listOf("src/main.js", "src/main.js ")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(42)
                zip.closeEntry()
            }
        }
        val result = runCatching { manager.importProjectFromZip(sink.toByteArray().inputStream()) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(before, repo.listProjects())
    }
}
