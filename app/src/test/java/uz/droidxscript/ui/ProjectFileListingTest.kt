package uz.droidxscript.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry

class ProjectFileListingTest {
    private fun src(path: String, size: Long = 1, time: Long = 1) =
        ProjectFileEntry(path, ProjectFileArea.SRC, size, time, true)

    private val entries = listOf(
        src("main.js"), src("lib/z.js", 10, 2), src("lib/A.js", 1, 4),
        src("library/a.js"), src("lib/nested/test.js"), src("lib/nested/more/x.js"),
    )

    @Test fun foldersAreGroupedBySegmentAndSearchIsRecursive() {
        val root = listProjectFolder(entries, "", "", FileOrder.NAME)
        assertEquals(listOf(ProjectFolder("lib", 4), ProjectFolder("library", 1)), root.folders)
        assertEquals(listOf(src("main.js")), root.files)
        val nested = listProjectFolder(entries, "lib", "", FileOrder.NAME)
        assertEquals(listOf(ProjectFolder("nested", 2)), nested.folders)
        assertEquals(listOf("lib/A.js", "lib/z.js"), nested.files.map { it.relativePath })
        val search = listProjectFolder(entries, "lib", "NESTED/test", FileOrder.NAME)
        assertEquals(listOf(src("lib/nested/test.js")), search.files)
        assertTrue(listProjectFolder(entries, "lib", "library", FileOrder.NAME).isEmpty)
    }

    @Test fun sortingOrdersFilesAndBreaksTiesByName() {
        fun paths(order: FileOrder) = listProjectFolder(entries, "lib", "", order).files.map { it.relativePath }
        assertEquals(listOf("lib/z.js", "lib/A.js"), paths(FileOrder.SIZE))
        assertEquals(listOf("lib/A.js", "lib/z.js"), paths(FileOrder.MODIFIED))
        val tied = listProjectFolder(listOf(src("z.js"), src("a.js")), "", "", FileOrder.SIZE)
        assertEquals(listOf(src("a.js"), src("z.js")), tied.files)
    }

    @Test fun snippetsQuotePathsAndReadBinaryAsBase64() {
        assertEquals("""require("lib/a\"b.js")""", fileSnippet(src("lib/a\"b.js")))
        val data = src("hello.txt").copy(area = ProjectFileArea.DATA)
        assertEquals("""await droidx.fs.readText("hello.txt")""", fileSnippet(data))
        val binary = data.copy(relativePath = "sample.bin", isTextEditable = false)
        assertEquals("""await droidx.fs.readBase64("sample.bin")""", fileSnippet(binary))
    }
}
