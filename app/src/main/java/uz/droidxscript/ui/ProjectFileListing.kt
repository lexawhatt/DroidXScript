package uz.droidxscript.ui

import org.json.JSONObject
import uz.droidxscript.projects.ProjectFileArea
import uz.droidxscript.projects.ProjectFileEntry

internal enum class FileOrder(val title: String, val option: String) {
    NAME("Name", "Name (A–Z)"),
    MODIFIED("Recent", "Recently modified"),
    SIZE("Size", "Largest first"),
}

internal data class ProjectFolder(val name: String, val fileCount: Int)

internal data class ProjectFileListing(
    val folders: List<ProjectFolder>,
    val files: List<ProjectFileEntry>,
) {
    val isEmpty get() = folders.isEmpty() && files.isEmpty()
}

/** One level of a single area. A non-empty query searches descendants by path. */
internal fun listProjectFolder(
    entries: List<ProjectFileEntry>,
    folder: String,
    query: String,
    order: FileOrder,
): ProjectFileListing {
    val prefix = if (folder.isEmpty()) "" else "$folder/"
    val folders = mutableMapOf<String, Int>()
    val files = mutableListOf<ProjectFileEntry>()
    for (file in entries) {
        if (!file.relativePath.startsWith(prefix)) continue
        val child = file.relativePath.substring(prefix.length)
        if (query.isNotEmpty()) {
            if (child.contains(query, ignoreCase = true)) files.add(file)
        } else if ('/' in child) {
            val name = child.substringBefore('/')
            folders[name] = (folders[name] ?: 0) + 1
        } else {
            files.add(file)
        }
    }
    val byName = compareBy<ProjectFileEntry, String>(String.CASE_INSENSITIVE_ORDER) {
        it.relativePath.substringAfterLast('/')
    }.thenBy { it.relativePath }
    files.sortWith(when (order) {
        FileOrder.NAME -> byName
        FileOrder.MODIFIED -> compareByDescending<ProjectFileEntry> { it.lastModifiedMs }.then(byName)
        FileOrder.SIZE -> compareByDescending<ProjectFileEntry> { it.sizeBytes }.then(byName)
    })
    return ProjectFileListing(
        folders.entries.sortedBy { it.key.lowercase() }.map { ProjectFolder(it.key, it.value) },
        files,
    )
}

internal fun fileSnippet(entry: ProjectFileEntry): String {
    val path = JSONObject.quote(entry.relativePath)
    return when {
        // A bare specifier resolves from src/ regardless of the calling module's directory.
        entry.area == ProjectFileArea.SRC -> "require($path)"
        entry.isTextEditable -> "await droidx.fs.readText($path)"
        else -> "await droidx.fs.readBase64($path)"
    }
}
