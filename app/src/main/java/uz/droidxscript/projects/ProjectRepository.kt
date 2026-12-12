package uz.droidxscript.projects

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uz.droidxscript.reflection.ReflectionAccessMode
import uz.droidxscript.storage.ScriptStorageStore
import uz.droidxscript.storage.WorkspaceFileStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages independent DroidXScript projects under `filesDir/projects/<projectId>/`:
 * - `project.json` (metadata, entryPoint, background flags)
 * - `policy.json` (reflection mode, capability toggles, custom strict allowlist)
 * - `src/` (JavaScript source files & project-scoped `require()` modules)
 * - `data/` (per-project isolated `droidx.fs` root via [WorkspaceFileStore])
 * - `logs/` (reserved for persistent project run logs)
 *
 * Automatically migrates legacy Phase 1–4 `scripts/`, `workspace/`, and `storage/main.json`
 * data into the `Default` project on first initialization without deleting legacy files.
 */
class ProjectRepository(
    private val baseDir: File,
    private val defaultReflectionModeProvider: () -> ReflectionAccessMode = { ReflectionAccessMode.FULL_HOST_ACCESS },
) {
    private val projectsRoot = File(baseDir, PROJECTS_DIR_NAME)
    private val indexFile = File(projectsRoot, INDEX_FILE_NAME)
    private val mutex = Mutex()
    private val fileStores = ConcurrentHashMap<String, WorkspaceFileStore>()

    suspend fun listProjects(): List<ProjectMetadata> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureInitializedLocked().sortedWith(PROJECT_COMPARATOR)
        }
    }

    suspend fun getProject(projectId: String): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireProjectLocked(projectId, ensureInitializedLocked())
        }
    }

    suspend fun createProject(
        name: String,
        initialPolicy: ProjectPolicy = ProjectPolicy.defaultWithMode(defaultReflectionModeProvider()),
        initialMainCode: String = DEFAULT_NEW_PROJECT_CODE,
        template: ProjectTemplate? = null,
    ): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val normalizedName = validateProjectNameLocked(name, existing = entries)
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val meta = ProjectMetadata(
                id = id,
                name = normalizedName,
                entryPoint = ProjectMetadata.DEFAULT_ENTRY_POINT,
                isDefault = false,
                createdAtMs = now,
                updatedAtMs = now,
                keepAlive = template?.keepAlive ?: false,
                restartOnCrash = template?.restartOnCrash ?: false,
            )
            val projectDir = resolveProjectDirLocked(id)
            ensureProjectStructureLocked(projectDir)
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), meta.toJson().toString(2))
            writeTextAtomicLocked(File(projectDir, POLICY_FILE), initialPolicy.toJson().toString(2))
            val mainContent = if (template != null && initialMainCode == DEFAULT_NEW_PROJECT_CODE) {
                template.mainCode
            } else {
                initialMainCode
            }
            val mainFile = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, meta.entryPoint)
            writeTextAtomicLocked(mainFile, mainContent)

            if (template != null) {
                for ((rel, content) in template.extraSrcFiles) {
                    val clean = normalizeRelativePath(rel)
                    if (!clean.equals(meta.entryPoint, ignoreCase = true)) {
                        writeTextAtomicLocked(resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, clean), content)
                    }
                }
                for ((rel, content) in template.extraDataFiles) {
                    val clean = normalizeRelativePath(rel)
                    writeTextAtomicLocked(resolveAreaFileLocked(projectDir, ProjectFileArea.DATA, clean), content)
                }
            }

            entries.add(meta)
            writeIndexLocked(entries)
            meta
        }
    }

    suspend fun renameProject(projectId: String, newName: String): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val current = entries[idx]
            val normalizedName = validateProjectNameLocked(newName, existing = entries, excludeId = projectId)
            val updated = current.copy(name = normalizedName, updatedAtMs = System.currentTimeMillis())
            entries[idx] = updated

            val projectDir = resolveProjectDirLocked(projectId)
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updated.toJson().toString(2))
            writeIndexLocked(entries)
            updated
        }
    }

    suspend fun duplicateProject(projectId: String): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val source = requireProjectLocked(projectId, entries)
            val sourceDir = resolveProjectDirLocked(projectId)
            val copyName = generateUniqueProjectNameLocked("${source.name} Copy", entries)

            val newId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val copyMeta = source.copy(
                id = newId,
                name = copyName,
                isDefault = false,
                createdAtMs = now,
                updatedAtMs = now,
            )
            val destDir = resolveProjectDirLocked(newId)
            ensureProjectStructureLocked(destDir)

            val sourcePolicy = readPolicyLocked(sourceDir)
            writeTextAtomicLocked(File(destDir, PROJECT_META_FILE), copyMeta.toJson().toString(2))
            writeTextAtomicLocked(File(destDir, POLICY_FILE), sourcePolicy.toJson().toString(2))
            copyDirectoryContentsLocked(
                File(sourceDir, ProjectFileArea.SRC.dirName),
                File(destDir, ProjectFileArea.SRC.dirName),
            )
            copyDirectoryContentsLocked(
                File(sourceDir, ProjectFileArea.DATA.dirName),
                File(destDir, ProjectFileArea.DATA.dirName),
            )

            entries.add(copyMeta)
            writeIndexLocked(entries)
            copyMeta
        }
    }

    suspend fun deleteProject(projectId: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val target = entries[idx]
            if (target.isDefault || target.id == DEFAULT_PROJECT_ID || entries.size <= 1) {
                throw IllegalArgumentException("Default project '${target.name}' cannot be deleted")
            }
            entries.removeAt(idx)
            writeIndexLocked(entries)
            fileStores.remove(projectId)
            val projectDir = resolveProjectDirLocked(projectId)
            projectDir.deleteRecursively()
        }
    }

    suspend fun setEntryPoint(projectId: String, relativePath: String): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val cleanPath = normalizeRelativePath(relativePath)
            val projectDir = resolveProjectDirLocked(projectId)
            val target = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, cleanPath)
            if (!target.exists() || !target.isFile) {
                throw NoSuchElementException("Entry point file does not exist in src/: $cleanPath")
            }
            val updated = entries[idx].copy(
                entryPoint = cleanPath,
                updatedAtMs = System.currentTimeMillis(),
            )
            entries[idx] = updated
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updated.toJson().toString(2))
            writeIndexLocked(entries)
            updated
        }
    }

    suspend fun updateBackgroundConfig(
        projectId: String,
        keepAlive: Boolean? = null,
        autoStartOnBoot: Boolean? = null,
        wakeLock: Boolean? = null,
        restartOnCrash: Boolean? = null,
    ): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val cur = entries[idx]
            val updated = cur.copy(
                keepAlive = keepAlive ?: cur.keepAlive,
                autoStartOnBoot = autoStartOnBoot ?: cur.autoStartOnBoot,
                wakeLock = wakeLock ?: cur.wakeLock,
                restartOnCrash = restartOnCrash ?: cur.restartOnCrash,
                updatedAtMs = System.currentTimeMillis(),
            )
            entries[idx] = updated
            val projectDir = resolveProjectDirLocked(projectId)
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updated.toJson().toString(2))
            writeIndexLocked(entries)
            updated
        }
    }

    suspend fun loadPolicy(projectId: String): ProjectPolicy = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked()
            requireProjectLocked(projectId, entries)
            readPolicyLocked(resolveProjectDirLocked(projectId))
        }
    }

    suspend fun savePolicy(projectId: String, policy: ProjectPolicy): ProjectPolicy = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)
            ensureProjectStructureLocked(projectDir)
            writeTextAtomicLocked(File(projectDir, POLICY_FILE), policy.toJson().toString(2))

            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)
            policy
        }
    }

    suspend fun listFiles(projectId: String, area: ProjectFileArea): List<ProjectFileEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked()
            requireProjectLocked(projectId, entries)
            val projectDir = resolveProjectDirLocked(projectId)
            listAreaFilesLocked(projectDir, area)
        }
    }

    suspend fun readFileText(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
    ): String = readFileBytes(projectId, area, relativePath).toString(Charsets.UTF_8)

    suspend fun readFileBytes(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
    ): ByteArray = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked()
            requireProjectLocked(projectId, entries)
            val projectDir = resolveProjectDirLocked(projectId)
            val target = resolveAreaFileLocked(projectDir, area, normalizeRelativePath(relativePath))
            if (!target.exists() || !target.isFile) {
                throw NoSuchElementException("File not found in ${area.dirName}/: $relativePath")
            }
            if (target.length() > MAX_PROJECT_FILE_BYTES) {
                throw IllegalStateException("File '$relativePath' exceeds $MAX_PROJECT_FILE_BYTES byte limit")
            }
            target.readBytes()
        }
    }

    suspend fun writeFileText(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
        content: String,
    ): ProjectFileEntry = writeFileBytes(projectId, area, relativePath, content.toByteArray(Charsets.UTF_8))

    suspend fun writeFileBytes(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
        bytes: ByteArray,
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        if (bytes.size > MAX_PROJECT_FILE_BYTES) {
            throw IllegalArgumentException(
                "File content (${bytes.size} bytes) exceeds ${MAX_PROJECT_FILE_BYTES / 1024} KiB limit"
            )
        }
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)
            val cleanPath = normalizeRelativePath(relativePath)
            val target = resolveAreaFileLocked(projectDir, area, cleanPath)
            writeBytesAtomicLocked(target, bytes)

            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = cleanPath,
                area = area,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = target.lastModified(),
                isTextEditable = ProjectFileEntry.isTextFileName(cleanPath),
            )
        }
    }

    suspend fun createSourceFile(
        projectId: String,
        relativePath: String,
        initialContent: String = DEFAULT_NEW_FILE_CODE,
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val cleanRaw = normalizeRelativePath(relativePath)
            val clean = when {
                cleanRaw.endsWith(".js", ignoreCase = true) -> cleanRaw.dropLast(3) + ".js"
                isJavaScriptExtension(cleanRaw) -> cleanRaw
                else -> "$cleanRaw.js"
            }
            require(clean.length <= MAX_RELATIVE_PATH_LENGTH) {
                "File path exceeds $MAX_RELATIVE_PATH_LENGTH characters"
            }
            val projectDir = resolveProjectDirLocked(projectId)
            val target = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, clean)
            val existingCaseMatch = listAreaFilesLocked(projectDir, ProjectFileArea.SRC)
                .any { it.relativePath.equals(clean, ignoreCase = true) }
            if (target.exists() || existingCaseMatch) {
                throw IllegalArgumentException("Source file '$clean' already exists in this project")
            }

            val bytes = initialContent.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_PROJECT_FILE_BYTES) { "Source file exceeds $MAX_PROJECT_FILE_BYTES bytes" }
            writeBytesAtomicLocked(target, bytes)
            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = clean,
                area = ProjectFileArea.SRC,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = target.lastModified(),
                isTextEditable = true,
            )
        }
    }

    suspend fun createDataFile(
        projectId: String,
        relativePath: String,
        initialContent: String = "",
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        val bytes = initialContent.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_PROJECT_FILE_BYTES) {
            throw IllegalArgumentException(
                "File content (${bytes.size} bytes) exceeds ${MAX_PROJECT_FILE_BYTES / 1024} KiB limit"
            )
        }
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val clean = normalizeRelativePath(relativePath)
            val projectDir = resolveProjectDirLocked(projectId)
            val target = resolveAreaFileLocked(projectDir, ProjectFileArea.DATA, clean)
            val existingCaseMatch = listAreaFilesLocked(projectDir, ProjectFileArea.DATA)
                .any { it.relativePath.equals(clean, ignoreCase = true) }
            if (target.exists() || existingCaseMatch) {
                throw IllegalArgumentException("Data file '$clean' already exists in this project")
            }

            writeBytesAtomicLocked(target, bytes)
            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = clean,
                area = ProjectFileArea.DATA,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = target.lastModified(),
                isTextEditable = ProjectFileEntry.isTextFileName(clean),
            )
        }
    }

    suspend fun duplicateFile(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)
            val clean = normalizeRelativePath(relativePath)
            val sourceFile = resolveAreaFileLocked(projectDir, area, clean)
            if (!sourceFile.exists() || !sourceFile.isFile) {
                throw NoSuchElementException("File not found in ${area.dirName}/: $relativePath")
            }
            val bytes = sourceFile.readBytes()
            val parentPrefix = if ('/' in clean) clean.substringBeforeLast('/') + "/" else ""
            val leaf = clean.substringAfterLast('/')
            val sameDirLeaves = listAreaFilesLocked(projectDir, area)
                .mapNotNull { entry ->
                    if (parentPrefix.isEmpty()) {
                        if ('/' !in entry.relativePath) entry.relativePath else null
                    } else {
                        if (entry.relativePath.startsWith(parentPrefix, ignoreCase = true)) {
                            val rem = entry.relativePath.substring(parentPrefix.length)
                            if ('/' !in rem) rem else null
                        } else {
                            null
                        }
                    }
                }
            val uniqueLeaf = deduplicateFileName(leaf, sameDirLeaves)
            val destRelPath = "$parentPrefix$uniqueLeaf"
            val destFile = resolveAreaFileLocked(projectDir, area, destRelPath)
            writeBytesAtomicLocked(destFile, bytes)

            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = destRelPath,
                area = area,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = destFile.lastModified(),
                isTextEditable = ProjectFileEntry.isTextFileName(destRelPath),
            )
        }
    }

    suspend fun renameFile(
        projectId: String,
        area: ProjectFileArea,
        oldPath: String,
        newPath: String,
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)
            val oldClean = normalizeRelativePath(oldPath)
            val newCleanRaw = normalizeRelativePath(newPath)
            val newClean = if (area == ProjectFileArea.SRC && !isJavaScriptExtension(newCleanRaw)) {
                "$newCleanRaw.js"
            } else {
                newCleanRaw
            }
            require(newClean.length <= MAX_RELATIVE_PATH_LENGTH) {
                "File path exceeds $MAX_RELATIVE_PATH_LENGTH characters"
            }
            val oldFile = resolveAreaFileLocked(projectDir, area, oldClean)
            if (!oldFile.exists() || !oldFile.isFile) {
                throw NoSuchElementException("File not found: $oldClean")
            }
            val newFile = resolveAreaFileLocked(projectDir, area, newClean)
            if (!oldClean.equals(newClean, ignoreCase = true)) {
                val clash = listAreaFilesLocked(projectDir, area).any { it.relativePath.equals(newClean, ignoreCase = true) }
                if (newFile.exists() || clash) {
                    throw IllegalArgumentException("File '$newClean' already exists")
                }
            }
            newFile.parentFile?.mkdirs()
            if (!oldFile.renameTo(newFile)) {
                throw IllegalStateException("Failed renaming '$oldClean' to '$newClean'")
            }

            var meta = entries[idx]
            if (area == ProjectFileArea.SRC && meta.entryPoint.equals(oldClean, ignoreCase = true)) {
                meta = meta.copy(entryPoint = newClean)
            }
            meta = meta.copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = meta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), meta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = newClean,
                area = area,
                sizeBytes = newFile.length(),
                lastModifiedMs = newFile.lastModified(),
                isTextEditable = ProjectFileEntry.isTextFileName(newClean),
            )
        }
    }

    suspend fun deleteFile(
        projectId: String,
        area: ProjectFileArea,
        relativePath: String,
    ): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)
            val clean = normalizeRelativePath(relativePath)
            val target = resolveAreaFileLocked(projectDir, area, clean)
            if (!target.exists() || !target.isFile) {
                throw NoSuchElementException("File not found: $clean")
            }

            var meta = entries[idx]
            if (area == ProjectFileArea.SRC) {
                val srcFiles = listAreaFilesLocked(projectDir, ProjectFileArea.SRC)
                if (srcFiles.size <= 1) {
                    throw IllegalArgumentException("Project must retain at least one source file in src/")
                }
                if (!target.delete()) {
                    throw IllegalStateException("Unable to delete '$clean'")
                }
                if (meta.entryPoint.equals(clean, ignoreCase = true)) {
                    val remaining = listAreaFilesLocked(projectDir, ProjectFileArea.SRC)
                    val fallbackEntry = remaining.firstOrNull { it.relativePath.equals("main.js", ignoreCase = true) }
                        ?.relativePath ?: remaining.first().relativePath
                    meta = meta.copy(entryPoint = fallbackEntry)
                }
            } else {
                if (!target.delete()) {
                    throw IllegalStateException("Unable to delete '$clean'")
                }
            }

            meta = meta.copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = meta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), meta.toJson().toString(2))
            writeIndexLocked(entries)
            meta
        }
    }

    suspend fun importArbitraryFile(
        projectId: String,
        suggestedName: String,
        bytes: ByteArray,
        targetArea: ProjectFileArea? = null,
    ): ProjectFileEntry = withContext(Dispatchers.IO) {
        if (bytes.size > MAX_PROJECT_FILE_BYTES) {
            throw IllegalArgumentException(
                "Imported file (${bytes.size} bytes) exceeds ${MAX_PROJECT_FILE_BYTES / 1024} KiB limit"
            )
        }
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val idx = entries.indexOfFirst { it.id == projectId }
            if (idx < 0) throw NoSuchElementException("Project not found: $projectId")
            val projectDir = resolveProjectDirLocked(projectId)

            val sanitizedLeaf = sanitizeImportedLeaf(suggestedName)
            val resolvedArea = targetArea ?: if (isJavaScriptExtension(sanitizedLeaf)) {
                ProjectFileArea.SRC
            } else {
                ProjectFileArea.DATA
            }
            val existingPaths = listAreaFilesLocked(projectDir, resolvedArea).map { it.relativePath }
            val uniqueName = deduplicateFileName(sanitizedLeaf, existingPaths)
            val target = resolveAreaFileLocked(projectDir, resolvedArea, uniqueName)
            writeBytesAtomicLocked(target, bytes)

            val updatedMeta = entries[idx].copy(updatedAtMs = System.currentTimeMillis())
            entries[idx] = updatedMeta
            writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), updatedMeta.toJson().toString(2))
            writeIndexLocked(entries)

            ProjectFileEntry(
                relativePath = uniqueName,
                area = resolvedArea,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = target.lastModified(),
                isTextEditable = ProjectFileEntry.isTextFileName(uniqueName),
            )
        }
    }

    suspend fun loadAllSourceFiles(projectId: String): Map<String, String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked()
            requireProjectLocked(projectId, entries)
            val projectDir = resolveProjectDirLocked(projectId)
            val srcFiles = listAreaFilesLocked(projectDir, ProjectFileArea.SRC)
            val out = LinkedHashMap<String, String>(srcFiles.size)
            for (entry in srcFiles) {
                val f = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, entry.relativePath)
                if (f.exists() && f.isFile && f.length() <= MAX_PROJECT_FILE_BYTES) {
                    out[entry.relativePath] = f.readText(Charsets.UTF_8)
                }
            }
            out
        }
    }

    suspend fun loadSourceFileByName(
        projectId: String,
        candidatePath: String,
    ): Pair<String, String>? = withContext(Dispatchers.IO) {
        val clean = runCatching { normalizeRelativePath(candidatePath) }.getOrNull() ?: return@withContext null
        mutex.withLock {
            val entries = ensureInitializedLocked()
            requireProjectLocked(projectId, entries)
            val projectDir = resolveProjectDirLocked(projectId)
            val match = listAreaFilesLocked(projectDir, ProjectFileArea.SRC)
                .firstOrNull { it.relativePath.equals(clean, ignoreCase = true) }
                ?: return@withContext null
            val f = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, match.relativePath)
            if (!f.exists() || !f.isFile) return@withContext null
            match.relativePath to f.readText(Charsets.UTF_8)
        }
    }

    fun fileStoreForProject(projectId: String): WorkspaceFileStore {
        return fileStores.computeIfAbsent(projectId) {
            val projectDir = resolveProjectDirLocked(projectId)
            WorkspaceFileStore(
                baseDir = projectDir,
                dirName = ProjectFileArea.DATA.dirName,
            )
        }
    }

    fun logsDirForProject(projectId: String): File {
        val projectDir = resolveProjectDirLocked(projectId)
        return File(projectDir, LOGS_DIR_NAME).apply { mkdirs() }
    }

    fun envFileForProject(projectId: String): File {
        val projectDir = resolveProjectDirLocked(projectId)
        projectDir.mkdirs()
        return File(projectDir, ENV_FILE)
    }

    internal suspend fun createImportedProject(
        preferredName: String,
        entryPoint: String,
        keepAlive: Boolean,
        autoStartOnBoot: Boolean,
        wakeLock: Boolean,
        restartOnCrash: Boolean = false,
        policy: ProjectPolicy,
        srcFiles: Map<String, ByteArray>,
        dataFiles: Map<String, ByteArray>,
    ): ProjectMetadata = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = ensureInitializedLocked().toMutableList()
            val uniqueName = generateUniqueProjectNameLocked(preferredName, entries)
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val sanitizedEntry = runCatching { normalizeRelativePath(entryPoint) }.getOrDefault(ProjectMetadata.DEFAULT_ENTRY_POINT)
            val finalSrcFiles = if (srcFiles.isEmpty()) {
                mapOf(ProjectMetadata.DEFAULT_ENTRY_POINT to DEFAULT_NEW_PROJECT_CODE.toByteArray(Charsets.UTF_8))
            } else {
                srcFiles
            }
            val resolvedEntry = finalSrcFiles.keys.firstOrNull { it.equals(sanitizedEntry, ignoreCase = true) }
                ?: finalSrcFiles.keys.firstOrNull { it.equals(ProjectMetadata.DEFAULT_ENTRY_POINT, ignoreCase = true) }
                ?: finalSrcFiles.keys.first()

            val meta = ProjectMetadata(
                id = id,
                name = uniqueName,
                entryPoint = resolvedEntry,
                isDefault = false,
                createdAtMs = now,
                updatedAtMs = now,
                keepAlive = keepAlive,
                autoStartOnBoot = autoStartOnBoot,
                wakeLock = wakeLock,
                restartOnCrash = restartOnCrash,
            )

            val projectDir = resolveProjectDirLocked(id)
            // Only roll back a directory created by this import.
            check(projectDir.mkdir()) { "Unable to create the imported project directory" }
            try {
                ensureProjectStructureLocked(projectDir)
                writeTextAtomicLocked(File(projectDir, PROJECT_META_FILE), meta.toJson().toString(2))
                writeTextAtomicLocked(File(projectDir, POLICY_FILE), policy.toJson().toString(2))

                for ((rel, bytes) in finalSrcFiles) {
                    val clean = normalizeRelativePath(rel)
                    val target = resolveAreaFileLocked(projectDir, ProjectFileArea.SRC, clean)
                    writeBytesAtomicLocked(target, bytes)
                }
                for ((rel, bytes) in dataFiles) {
                    val clean = normalizeRelativePath(rel)
                    val target = resolveAreaFileLocked(projectDir, ProjectFileArea.DATA, clean)
                    writeBytesAtomicLocked(target, bytes)
                }

                entries.add(meta)
                writeIndexLocked(entries)
            } catch (t: Throwable) {
                projectDir.deleteRecursively()
                throw t
            }
            meta
        }
    }

    internal suspend fun snapshotForArchive(projectId: String): ProjectArchiveSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            val meta = requireProjectLocked(projectId, ensureInitializedLocked())
            val dir = resolveProjectDirLocked(projectId)
            val snapshot = ProjectArchiveSnapshot(meta.name)
            snapshot.add(PROJECT_META_FILE, meta.toJson().toString(2).toByteArray())
            snapshot.add(POLICY_FILE, readPolicyLocked(dir).toJson().toString(2).toByteArray())
            // Read the index once. Do not call the public file APIs while holding the mutex.
            fun capture(area: ProjectFileArea) {
                for (entry in listAreaFilesLocked(dir, area, requireReadable = true)) {
                    ensureActive()
                    val path = normalizeRelativePath(entry.relativePath)
                    val file = resolveAreaFileLocked(dir, area, path)
                    require(file.length() <= MAX_PROJECT_FILE_BYTES) { "File too large for export: $path" }
                    snapshot.add("${area.dirName}/$path", file.readBytes())
                }
            }
            capture(ProjectFileArea.SRC)
            // droidx.fs writes through a separate store. Only hold its lock while reading data/.
            fileStoreForProject(projectId).withStableFiles { capture(ProjectFileArea.DATA) }
            snapshot
        }
    }

    private fun ensureInitializedLocked(): List<ProjectMetadata> {
        if (!projectsRoot.exists() && !projectsRoot.mkdirs() && !projectsRoot.isDirectory) {
            throw IllegalStateException("Unable to create projects directory: ${projectsRoot.absolutePath}")
        }
        if (!indexFile.exists()) {
            return migrateOrCreateDefaultLocked()
        }
        val parsed = readIndexLocked().toMutableList()
        if (parsed.isEmpty()) {
            return migrateOrCreateDefaultLocked()
        }
        if (parsed.none { it.isDefault || it.id == DEFAULT_PROJECT_ID }) {
            val first = parsed[0]
            parsed[0] = first.copy(isDefault = true)
            writeIndexLocked(parsed)
        }
        return parsed
    }

    private fun migrateOrCreateDefaultLocked(): List<ProjectMetadata> {
        val now = System.currentTimeMillis()
        val defaultDir = resolveProjectDirLocked(DEFAULT_PROJECT_ID)
        ensureProjectStructureLocked(defaultDir)

        var migratedMainContent: String? = null
        val legacyScriptsDir = File(baseDir, LEGACY_SCRIPTS_DIR_NAME)
        val legacyIndexFile = File(legacyScriptsDir, LEGACY_INDEX_FILE_NAME)

        if (legacyIndexFile.exists()) {
            runCatching {
                val root = JSONObject(legacyIndexFile.readText(Charsets.UTF_8))
                val arr = root.optJSONArray("scripts") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "").trim()
                    val fileName = obj.optString("fileName", "").trim()
                    if (name.isEmpty() || fileName.isEmpty() || '/' in fileName || '\\' in fileName || ".." in fileName) {
                        continue
                    }
                    val srcFile = File(legacyScriptsDir, fileName)
                    if (!srcFile.exists() || !srcFile.isFile) continue
                    val cleanTargetName = runCatching { normalizeRelativePath(name) }.getOrNull() ?: continue
                    val destFile = resolveAreaFileLocked(defaultDir, ProjectFileArea.SRC, cleanTargetName)
                    val content = srcFile.readText(Charsets.UTF_8)
                    writeTextAtomicLocked(destFile, content)
                    if (cleanTargetName.equals(ProjectMetadata.DEFAULT_ENTRY_POINT, ignoreCase = true)) {
                        migratedMainContent = content
                    }
                }
            }
        }

        if (migratedMainContent == null) {
            val legacyMain = File(legacyScriptsDir, LEGACY_MAIN_SCRIPT_FILE_NAME)
            val mainContent = if (legacyMain.exists() && legacyMain.isFile) {
                legacyMain.readText(Charsets.UTF_8)
            } else {
                ProjectTemplates.DEFAULT_STARTER_SCRIPT
            }
            val destMain = resolveAreaFileLocked(defaultDir, ProjectFileArea.SRC, ProjectMetadata.DEFAULT_ENTRY_POINT)
            if (!destMain.exists()) {
                writeTextAtomicLocked(destMain, mainContent)
            }
        }

        val legacyWorkspaceDir = File(baseDir, WorkspaceFileStore.WORKSPACE_DIR_NAME)
        if (legacyWorkspaceDir.exists() && legacyWorkspaceDir.isDirectory) {
            copyDirectoryContentsLocked(legacyWorkspaceDir, File(defaultDir, ProjectFileArea.DATA.dirName))
        }

        val storageDir = File(baseDir, ScriptStorageStore.STORAGE_DIR_NAME)
        val legacyMainStorage = File(storageDir, "$LEGACY_MAIN_SCRIPT_ID.json")
        val defaultStorage = File(storageDir, "$DEFAULT_PROJECT_ID.json")
        if (legacyMainStorage.exists() && legacyMainStorage.isFile && !defaultStorage.exists()) {
            runCatching {
                storageDir.mkdirs()
                writeBytesAtomicLocked(defaultStorage, legacyMainStorage.readBytes())
            }
        }

        val defaultMeta = ProjectMetadata(
            id = DEFAULT_PROJECT_ID,
            name = DEFAULT_PROJECT_NAME,
            entryPoint = ProjectMetadata.DEFAULT_ENTRY_POINT,
            isDefault = true,
            createdAtMs = now,
            updatedAtMs = now,
        )
        val defaultPolicy = ProjectPolicy.defaultWithMode(defaultReflectionModeProvider())
        writeTextAtomicLocked(File(defaultDir, PROJECT_META_FILE), defaultMeta.toJson().toString(2))
        writeTextAtomicLocked(File(defaultDir, POLICY_FILE), defaultPolicy.toJson().toString(2))

        val initial = listOf(defaultMeta)
        writeIndexLocked(initial)
        return initial
    }

    private fun readIndexLocked(): List<ProjectMetadata> {
        val raw = indexFile.readText(Charsets.UTF_8)
        if (raw.isBlank()) return emptyList()
        val root = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw IllegalStateException("Corrupt projects index.json", e)
        }
        val array = root.optJSONArray("projects") ?: JSONArray()
        val result = ArrayList<ProjectMetadata>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val meta = ProjectMetadata.fromJson(obj)
            require(SAFE_ID_REGEX.matches(meta.id)) { "Unsafe project id: ${meta.id}" }
            result.add(meta)
        }
        return result
    }

    private fun writeIndexLocked(projects: List<ProjectMetadata>) {
        val arr = JSONArray()
        for (item in projects) {
            arr.put(item.toJson())
        }
        val root = JSONObject()
            .put("version", INDEX_SCHEMA_VERSION)
            .put("projects", arr)
        writeTextAtomicLocked(indexFile, root.toString(2))
    }

    private fun readPolicyLocked(projectDir: File): ProjectPolicy {
        val file = File(projectDir, POLICY_FILE)
        if (!file.exists()) {
            return ProjectPolicy.defaultWithMode(defaultReflectionModeProvider())
        }
        return try {
            ProjectPolicy.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
        } catch (_: Throwable) {
            ProjectPolicy.defaultWithMode(defaultReflectionModeProvider())
        }
    }

    private fun requireProjectLocked(projectId: String, entries: List<ProjectMetadata>): ProjectMetadata {
        return entries.firstOrNull { it.id == projectId }
            ?: throw NoSuchElementException("Project not found: $projectId")
    }

    private fun validateProjectNameLocked(
        rawName: String,
        existing: List<ProjectMetadata>,
        excludeId: String? = null,
    ): String {
        val trimmed = rawName.trim()
        require(trimmed.isNotEmpty()) { "Project name cannot be blank" }
        require('/' !in trimmed && '\\' !in trimmed && '\u0000' !in trimmed && '\n' !in trimmed && '\r' !in trimmed) {
            "Project name contains invalid characters"
        }
        require(!trimmed.contains("..") && !trimmed.startsWith(".")) {
            "Invalid project name: '$trimmed'"
        }
        require(trimmed.length <= MAX_PROJECT_NAME_LENGTH) {
            "Project name cannot exceed $MAX_PROJECT_NAME_LENGTH characters"
        }
        val duplicate = existing.any { it.id != excludeId && it.name.equals(trimmed, ignoreCase = true) }
        require(!duplicate) { "A project named '$trimmed' already exists" }
        return trimmed
    }

    private fun generateUniqueProjectNameLocked(
        rawName: String,
        existing: List<ProjectMetadata>,
    ): String {
        val cleanBase = rawName
            .replace('/', ' ')
            .replace('\\', ' ')
            .replace("\u0000", "")
            .replace("\n", "")
            .replace("\r", "")
            .replace("..", "")
            .trim()
            .trimStart('.')
            .ifBlank { "Imported Project" }
            .take(MAX_PROJECT_NAME_LENGTH)

        if (existing.none { it.name.equals(cleanBase, ignoreCase = true) }) {
            return cleanBase
        }
        var n = 2
        while (true) {
            val suffix = " $n"
            val allowedLen = (MAX_PROJECT_NAME_LENGTH - suffix.length).coerceAtLeast(1)
            val candidate = "${cleanBase.take(allowedLen)}$suffix"
            if (existing.none { it.name.equals(candidate, ignoreCase = true) }) {
                return candidate
            }
            n++
        }
    }

    private fun ensureProjectStructureLocked(projectDir: File) {
        projectDir.mkdirs()
        File(projectDir, ProjectFileArea.SRC.dirName).mkdirs()
        File(projectDir, ProjectFileArea.DATA.dirName).mkdirs()
        File(projectDir, LOGS_DIR_NAME).mkdirs()
    }

    private fun resolveProjectDirLocked(projectId: String): File {
        require(SAFE_ID_REGEX.matches(projectId)) { "Invalid project id: '$projectId'" }
        val dir = File(projectsRoot, projectId)
        require(dir.canonicalFile.parentFile == projectsRoot.canonicalFile) {
            "Resolved project directory escapes projects root"
        }
        return dir
    }

    private fun resolveAreaFileLocked(projectDir: File, area: ProjectFileArea, cleanRelativePath: String): File {
        val areaRoot = File(projectDir, area.dirName).apply { mkdirs() }
        val target = File(areaRoot, cleanRelativePath)
        val rootPath = areaRoot.canonicalPath
        val targetPath = target.canonicalPath
        require(targetPath.startsWith("$rootPath${File.separator}")) {
            "Resolved file path escapes ${area.dirName}/ directory: $cleanRelativePath"
        }
        return target
    }

    private fun listAreaFilesLocked(
        projectDir: File,
        area: ProjectFileArea,
        requireReadable: Boolean = false,
    ): List<ProjectFileEntry> {
        val areaRoot = File(projectDir, area.dirName)
        if (!areaRoot.exists() || !areaRoot.isDirectory) return emptyList()
        val rootCanon = areaRoot.canonicalPath
        val out = ArrayList<ProjectFileEntry>()
        val stack = ArrayDeque<File>()
        stack.addLast(areaRoot)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = cur.listFiles()
            if (children == null) {
                check(!requireReadable) { "Cannot read project folder: ${cur.name}" }
                continue
            }
            for (child in children) {
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile && !child.name.endsWith(".droidx.tmp")) {
                    val rel = child.canonicalPath.removePrefix("$rootCanon${File.separator}")
                        .replace(File.separatorChar, '/')
                    out.add(
                        ProjectFileEntry(
                            relativePath = rel,
                            area = area,
                            sizeBytes = child.length(),
                            lastModifiedMs = child.lastModified(),
                            isTextEditable = ProjectFileEntry.isTextFileName(rel),
                        )
                    )
                }
            }
        }
        return out.sortedBy { it.relativePath.lowercase() }
    }

    private fun copyDirectoryContentsLocked(sourceRoot: File, destRoot: File) {
        if (!sourceRoot.exists() || !sourceRoot.isDirectory) return
        val sourceCanon = sourceRoot.canonicalPath
        destRoot.mkdirs()
        val stack = ArrayDeque<File>()
        stack.addLast(sourceRoot)
        var copiedBytes = 0L
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val children = cur.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile && !child.name.endsWith(".droidx.tmp")) {
                    val len = child.length()
                    if (len > MAX_PROJECT_FILE_BYTES || copiedBytes + len > MAX_COPY_TOTAL_BYTES) continue
                    val rel = child.canonicalPath.removePrefix("$sourceCanon${File.separator}")
                        .replace(File.separatorChar, '/')
                    val destFile = File(destRoot, rel)
                    writeBytesAtomicLocked(destFile, child.readBytes())
                    copiedBytes += len
                }
            }
        }
    }

    private fun normalizeRelativePath(rawPath: String): String {
        val trimmed = rawPath.trim()
        require(trimmed.isNotEmpty()) { "File path cannot be blank" }
        require('\u0000' !in trimmed && '\n' !in trimmed && '\r' !in trimmed && '\\' !in trimmed) {
            "File path contains invalid characters: $rawPath"
        }
        require(!trimmed.startsWith("/")) { "Absolute file paths are not allowed: $rawPath" }
        val segments = trimmed.split('/')
        val clean = ArrayList<String>(segments.size)
        for (seg in segments) {
            when {
                seg.isEmpty() || seg == "." -> throw IllegalArgumentException("Invalid path segment in '$rawPath'")
                seg == ".." -> throw IllegalArgumentException("Parent traversal ('..') is not allowed: $rawPath")
                seg.startsWith(".") -> throw IllegalArgumentException("Hidden dot-files are not allowed: $rawPath")
                else -> clean.add(seg)
            }
        }
        require(clean.isNotEmpty()) { "File path cannot be empty" }
        val joined = clean.joinToString("/")
        require(joined.length <= MAX_RELATIVE_PATH_LENGTH) {
            "File path exceeds $MAX_RELATIVE_PATH_LENGTH characters"
        }
        return joined
    }

    private fun sanitizeImportedLeaf(rawName: String): String {
        val leaf = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace("\u0000", "")
            .replace("\n", "")
            .replace("\r", "")
            .replace("..", "")
            .trim()
            .trimStart('.')
        return leaf.ifBlank { "imported.txt" }.take(MAX_RELATIVE_PATH_LENGTH)
    }

    private fun isJavaScriptExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")
    }

    private fun deduplicateFileName(leaf: String, existing: List<String>): String {
        if (existing.none { it.equals(leaf, ignoreCase = true) }) {
            return leaf
        }
        val dotIdx = leaf.lastIndexOf('.')
        val (base, ext) = if (dotIdx > 0) {
            leaf.substring(0, dotIdx) to leaf.substring(dotIdx)
        } else {
            leaf to ""
        }
        var n = 2
        while (true) {
            val suffix = "_$n"
            val maxBase = (MAX_RELATIVE_PATH_LENGTH - ext.length - suffix.length).coerceAtLeast(1)
            val candidate = "${base.take(maxBase)}$suffix$ext"
            if (existing.none { it.equals(candidate, ignoreCase = true) }) {
                return candidate
            }
            n++
        }
    }

    private fun writeTextAtomicLocked(targetFile: File, content: String) {
        writeBytesAtomicLocked(targetFile, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesAtomicLocked(targetFile: File, bytes: ByteArray) {
        targetFile.parentFile?.mkdirs()
        val tmpFile = File(targetFile.parentFile, ".${targetFile.name}.droidx.tmp")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    companion object {
        const val PROJECTS_DIR_NAME = "projects"
        const val INDEX_FILE_NAME = "index.json"
        const val PROJECT_META_FILE = "project.json"
        const val POLICY_FILE = "policy.json"
        const val ENV_FILE = "env.json"
        const val LOGS_DIR_NAME = "logs"
        const val INDEX_SCHEMA_VERSION = 1

        private const val LEGACY_SCRIPTS_DIR_NAME = "scripts"
        private const val LEGACY_INDEX_FILE_NAME = "index.json"
        private const val LEGACY_MAIN_SCRIPT_ID = "main"
        private const val LEGACY_MAIN_SCRIPT_FILE_NAME = "main.js"

        const val DEFAULT_PROJECT_ID = "default"
        const val DEFAULT_PROJECT_NAME = "Default"
        const val MAX_PROJECT_NAME_LENGTH = 64
        const val MAX_RELATIVE_PATH_LENGTH = 128
        const val MAX_PROJECT_FILE_BYTES = 512 * 1024
        const val MAX_COPY_TOTAL_BYTES = 16L * 1024 * 1024

        const val DEFAULT_NEW_PROJECT_CODE = "console.log(\"Hello from new project!\");\n"
        const val DEFAULT_NEW_FILE_CODE = "exports.hello = (name = \"DroidX\") => \"Hello, \" + name;\n"

        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

        private val PROJECT_COMPARATOR = Comparator<ProjectMetadata> { a, b ->
            when {
                a.isDefault != b.isDefault -> if (a.isDefault) -1 else 1
                a.createdAtMs != b.createdAtMs -> a.createdAtMs.compareTo(b.createdAtMs)
                else -> a.name.lowercase().compareTo(b.name.lowercase())
            }
        }
    }
}
