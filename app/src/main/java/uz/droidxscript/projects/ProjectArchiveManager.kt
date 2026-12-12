package uz.droidxscript.projects

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Imports, exports, and prepares shareable `.zip` archives for complete DroidXScript projects
 * (`project.json`, `policy.json`, `src/`, and `data/`), with zip-slip and size-bomb guards.
 */
class ProjectArchiveManager(
    private val projectRepository: ProjectRepository,
    private val envStore: ProjectEnvStore = ProjectEnvStore(projectRepository),
) {
    suspend fun exportProjectToZip(
        projectId: String,
        outputStream: OutputStream,
        includeSecrets: Boolean = false,
    ) = exportProjectToZip(projectId, includeSecrets) { outputStream }

    internal suspend fun exportProjectToZip(
        projectId: String,
        includeSecrets: Boolean = false,
        openDestination: () -> OutputStream,
    ) = withContext(Dispatchers.IO) {
        val snapshot = projectRepository.snapshotForArchive(projectId)
        if (includeSecrets) {
            val entries = envStore.listEntries(projectId)
            if (entries.isNotEmpty()) {
                val arr = JSONArray()
                for (entry in entries) {
                    arr.put(
                        JSONObject()
                            .put("key", entry.key)
                            .put("value", entry.value)
                            .put("isSecret", entry.isSecret)
                    )
                }
                val env = JSONObject()
                    .put("version", ProjectEnvStore.ENV_SCHEMA_VERSION)
                    .put("entries", arr)
                snapshot.add(ProjectRepository.ENV_FILE, env.toString(2).toByteArray())
            }
        }
        // Opening a document provider in truncate mode can destroy an existing backup.
        // Complete all project reads and quota checks first.
        writeArchive(snapshot, openDestination())
    }

    private fun writeArchive(snapshot: ProjectArchiveSnapshot, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            for ((path, bytes) in snapshot.entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    suspend fun exportProjectToCacheFile(
        projectId: String,
        cacheDir: File,
    ): File = withContext(Dispatchers.IO) {
        val snapshot = projectRepository.snapshotForArchive(projectId)
        val shareDir = File(cacheDir, SHARED_PROJECTS_CACHE_DIR).apply { mkdirs() }
        // A recipient may still be reading an older URI, even for the same project.
        val cutoff = System.currentTimeMillis() - SHARE_RETENTION_MS
        shareDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { old ->
            when {
                old.isDirectory && old.name.startsWith("share-") -> old.deleteRecursively()
                old.isFile && old.name.endsWith(".droidx.zip") -> old.delete()
            }
        }
        val dir = Files.createTempDirectory(shareDir.toPath(), "share-").toFile()
        val safeName = snapshot.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "project" }
        val outFile = File(dir, "$safeName.droidx.zip")
        try {
            writeArchive(snapshot, outFile.outputStream())
            outFile
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    suspend fun importProjectFromZip(
        inputStream: InputStream,
        fallbackName: String = "Imported Project",
    ): ProjectMetadata = withContext(Dispatchers.IO) {
        var metaJson: JSONObject? = null
        var policyJson: JSONObject? = null
        var envJson: JSONObject? = null
        val srcFiles = LinkedHashMap<String, ByteArray>()
        val dataFiles = LinkedHashMap<String, ByteArray>()

        val names = mutableSetOf<String>()
        var totalExtractedBytes = 0L

        ZipInputStream(inputStream.buffered()).use { zip ->
            while (true) {
                ensureActive()
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                require(names.size < MAX_ARCHIVE_ENTRIES) {
                    "Archive exceeds maximum entry count ($MAX_ARCHIVE_ENTRIES)"
                }

                val normalizedName = sanitizeArchivePath(entry.name)
                require(names.add(normalizedName)) { "Duplicate archive entry: $normalizedName" }
                val bytes = readBoundedZipEntryBytes(
                    zip = zip,
                    maxFileBytes = ProjectRepository.MAX_PROJECT_FILE_BYTES,
                    remainingTotal = MAX_ARCHIVE_TOTAL_BYTES - totalExtractedBytes,
                )
                totalExtractedBytes += bytes.size

                when {
                    normalizedName == ProjectRepository.PROJECT_META_FILE -> {
                        metaJson = JSONObject(bytes.toString(Charsets.UTF_8))
                    }
                    normalizedName == ProjectRepository.POLICY_FILE -> {
                        policyJson = JSONObject(bytes.toString(Charsets.UTF_8))
                    }
                    normalizedName == ProjectRepository.ENV_FILE -> {
                        envJson = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrNull()
                    }
                    normalizedName.startsWith("${ProjectFileArea.SRC.dirName}/") -> {
                        val rel = normalizedName.removePrefix("${ProjectFileArea.SRC.dirName}/")
                        srcFiles[rel] = bytes
                    }
                    normalizedName.startsWith("${ProjectFileArea.DATA.dirName}/") -> {
                        val rel = normalizedName.removePrefix("${ProjectFileArea.DATA.dirName}/")
                        dataFiles[rel] = bytes
                    }
                }
            }
        }

        require(names.isNotEmpty()) { "Selected ZIP archive is empty" }
        val parsedName = metaJson?.optString("name", "")?.takeIf { it.isNotBlank() }
            ?: fallbackName.removeSuffix(".droidx.zip").removeSuffix(".zip").ifBlank { "Imported Project" }
        val entryPoint = metaJson?.optString("entryPoint", ProjectMetadata.DEFAULT_ENTRY_POINT)
            ?.takeIf { it.isNotBlank() } ?: ProjectMetadata.DEFAULT_ENTRY_POINT
        val keepAlive = metaJson?.optBoolean("keepAlive", false) ?: false
        val autoStartOnBoot = metaJson?.optBoolean("autoStartOnBoot", false) ?: false
        val wakeLock = metaJson?.optBoolean("wakeLock", false) ?: false
        val restartOnCrash = metaJson?.optBoolean("restartOnCrash", false) ?: false
        val policy = ProjectPolicy.fromJson(policyJson)

        val imported = projectRepository.createImportedProject(
            preferredName = parsedName,
            entryPoint = entryPoint,
            keepAlive = keepAlive,
            autoStartOnBoot = autoStartOnBoot,
            wakeLock = wakeLock,
            restartOnCrash = restartOnCrash,
            policy = policy,
            srcFiles = srcFiles,
            dataFiles = dataFiles,
        )
        val envArray = envJson?.optJSONArray("entries")
        if (envArray != null) {
            for (i in 0 until envArray.length()) {
                val item = envArray.optJSONObject(i) ?: continue
                val key = item.optString("key", "").trim()
                if (key.isEmpty()) continue
                val value = item.optString("value", "")
                val isSecret = item.optBoolean("isSecret", true)
                runCatching { envStore.set(imported.id, key, value, isSecret = isSecret) }
            }
        }
        imported
    }

    private fun sanitizeArchivePath(raw: String): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Empty archive entry name" }
        require('\u0000' !in trimmed && '\\' !in trimmed && !trimmed.startsWith("/")) {
            "Unsafe archive entry path: $raw"
        }
        val segments = trimmed.split('/')
        val clean = ArrayList<String>(segments.size)
        for (seg in segments) {
            when {
                seg.isEmpty() || seg == "." -> throw IllegalArgumentException("Invalid archive path: $raw")
                seg == ".." -> throw IllegalArgumentException("Zip-slip path traversal blocked: $raw")
                seg.startsWith(".") -> throw IllegalArgumentException("Hidden dot entry blocked: $raw")
                else -> clean.add(seg)
            }
        }
        require(clean.isNotEmpty()) { "Invalid archive path: $raw" }
        // Project file paths are trimmed relative to the source or data root.
        // Reject ambiguous names before two archive entries can map to the same file.
        if (clean.size > 1 && (clean[0] == "src" || clean[0] == "data")) {
            require(clean[1] == clean[1].trimStart()) { "Ambiguous archive path: $raw" }
        }
        return clean.joinToString("/")
    }

    private fun readBoundedZipEntryBytes(
        zip: InputStream,
        maxFileBytes: Int,
        remainingTotal: Long,
    ): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var entryTotal = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read <= 0) break
            entryTotal += read
            require(entryTotal <= maxFileBytes) {
                "Archive entry exceeds ${maxFileBytes / 1024} KiB limit"
            }
            require(entryTotal <= remainingTotal) {
                "Archive extracted content exceeds ${MAX_ARCHIVE_TOTAL_BYTES / (1024 * 1024)} MiB limit"
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private const val SHARE_RETENTION_MS = 24L * 60 * 60 * 1000
        const val SHARED_PROJECTS_CACHE_DIR = "shared_projects"
        const val MAX_ARCHIVE_ENTRIES = 256
        const val MAX_ARCHIVE_TOTAL_BYTES = 16L * 1024 * 1024
    }
}

/** Captured under the repository lock, compressed after releasing it. */
internal class ProjectArchiveSnapshot(val name: String) {
    private val files = linkedMapOf<String, ByteArray>()
    val entries: Map<String, ByteArray> get() = files
    private var totalBytes = 0L

    fun add(path: String, bytes: ByteArray) {
        require(files.size < ProjectArchiveManager.MAX_ARCHIVE_ENTRIES) {
            "Project archive exceeds ${ProjectArchiveManager.MAX_ARCHIVE_ENTRIES} entries"
        }
        require(bytes.size <= ProjectRepository.MAX_PROJECT_FILE_BYTES) { "File too large for export: $path" }
        require(totalBytes + bytes.size <= ProjectArchiveManager.MAX_ARCHIVE_TOTAL_BYTES) {
            "Project archive exceeds ${ProjectArchiveManager.MAX_ARCHIVE_TOTAL_BYTES / (1024 * 1024)} MiB"
        }
        require(path !in files) { "Duplicate archive entry: $path" }
        files[path] = bytes
        totalBytes += bytes.size
    }
}
