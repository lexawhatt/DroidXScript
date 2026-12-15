package uz.droidxscript.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

class WorkspaceInvalidArgumentException(message: String) : IllegalArgumentException(message)

class WorkspaceAccessDeniedException(message: String) : SecurityException(message)

class WorkspaceQuotaExceededException(message: String) : IllegalStateException(message)

class WorkspaceIoException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class WorkspaceFileStat(
    val exists: Boolean,
    val isFile: Boolean,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

data class WorkspaceDirEntry(
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Shared app-private sandboxed filesystem (`filesDir/workspace/`) for `droidx.fs.*`.
 * Strictly isolated from `filesDir/scripts/` and `filesDir/storage/`.
 */
class WorkspaceFileStore(
    baseDir: File,
    val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    val maxListEntries: Int = DEFAULT_MAX_LIST_ENTRIES,
    dirName: String = WORKSPACE_DIR_NAME,
) {
    private val workspaceDir = File(baseDir, dirName)
    private val mutex = Mutex()

    /** Keep the directory stable while the repository captures an archive. Never re-enter the store here. */
    internal suspend fun <T> withStableFiles(read: () -> T): T = mutex.withLock { read() }

    suspend fun readText(path: String): String = readBytes(path).toString(Charsets.UTF_8)

    suspend fun readBase64(path: String): String = Base64.getEncoder().encodeToString(readBytes(path))

    suspend fun readBytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val target = resolvePathLocked(path, allowRoot = false)
            if (!target.exists() || !target.isFile) {
                throw WorkspaceIoException("File does not exist: $path")
            }
            val len = target.length()
            if (len > maxFileBytes) {
                throw WorkspaceQuotaExceededException("File size ($len bytes) exceeds limit ($maxFileBytes bytes)")
            }
            try {
                target.readBytes()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                throw WorkspaceIoException("Failed reading file '$path': ${t.message}", t)
            }
        }
    }

    suspend fun writeText(path: String, content: String) {
        writeBytes(path, content.toByteArray(Charsets.UTF_8))
    }

    suspend fun writeBase64(path: String, base64: String) {
        val bytes = try {
            Base64.getDecoder().decode(base64)
        } catch (e: IllegalArgumentException) {
            throw WorkspaceInvalidArgumentException("Invalid base64 content: ${e.message}")
        }
        writeBytes(path, bytes)
    }

    suspend fun writeBytes(path: String, bytes: ByteArray): Unit = withContext(Dispatchers.IO) {
        if (bytes.size > maxFileBytes) {
            throw WorkspaceQuotaExceededException(
                "Content size (${bytes.size} bytes) exceeds per-file limit ($maxFileBytes bytes)"
            )
        }
        mutex.withLock {
            ensureRootLocked()
            val target = resolvePathLocked(path, allowRoot = false)
            if (target.exists() && target.isDirectory) {
                throw WorkspaceInvalidArgumentException("Cannot overwrite a directory with a file: $path")
            }
            val existingSize = if (target.exists() && target.isFile) target.length() else 0L
            val projectedTotal = totalBytesLocked() - existingSize + bytes.size
            if (projectedTotal > maxTotalBytes) {
                throw WorkspaceQuotaExceededException(
                    "Workspace quota exceeded ($projectedTotal > $maxTotalBytes bytes)"
                )
            }
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw WorkspaceIoException("Failed creating parent directory for '$path'")
            }
            writeBytesAtomicLocked(target, bytes)
        }
    }

    suspend fun appendText(path: String, content: String): Unit = withContext(Dispatchers.IO) {
        val appendBytes = content.toByteArray(Charsets.UTF_8)
        mutex.withLock {
            ensureRootLocked()
            val target = resolvePathLocked(path, allowRoot = false)
            if (target.exists() && target.isDirectory) {
                throw WorkspaceInvalidArgumentException("Cannot append to a directory: $path")
            }
            val existing = if (target.exists() && target.isFile) {
                if (target.length() > maxFileBytes) {
                    throw WorkspaceQuotaExceededException("Existing file exceeds per-file limit")
                }
                target.readBytes()
            } else {
                ByteArray(0)
            }
            val combinedSize = existing.size.toLong() + appendBytes.size.toLong()
            if (combinedSize > maxFileBytes) {
                throw WorkspaceQuotaExceededException(
                    "Appended file size ($combinedSize bytes) exceeds per-file limit ($maxFileBytes bytes)"
                )
            }
            val projectedTotal = totalBytesLocked() + appendBytes.size.toLong()
            if (projectedTotal > maxTotalBytes) {
                throw WorkspaceQuotaExceededException(
                    "Workspace quota exceeded ($projectedTotal > $maxTotalBytes bytes)"
                )
            }
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw WorkspaceIoException("Failed creating parent directory for '$path'")
            }
            val combined = ByteArray(existing.size + appendBytes.size)
            System.arraycopy(existing, 0, combined, 0, existing.size)
            System.arraycopy(appendBytes, 0, combined, existing.size, appendBytes.size)
            writeBytesAtomicLocked(target, combined)
        }
    }

    suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            resolvePathLocked(path, allowRoot = true).exists()
        }
    }

    suspend fun stat(path: String): WorkspaceFileStat = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val target = resolvePathLocked(path, allowRoot = true)
            if (!target.exists()) {
                WorkspaceFileStat(
                    exists = false,
                    isFile = false,
                    isDirectory = false,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L,
                )
            } else {
                WorkspaceFileStat(
                    exists = true,
                    isFile = target.isFile,
                    isDirectory = target.isDirectory,
                    sizeBytes = if (target.isFile) target.length() else 0L,
                    lastModifiedMs = target.lastModified(),
                )
            }
        }
    }

    suspend fun list(path: String = ""): List<WorkspaceDirEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val dir = resolvePathLocked(path, allowRoot = true)
            if (!dir.exists() || !dir.isDirectory) {
                throw WorkspaceIoException("Directory does not exist: $path")
            }
            val children = dir.listFiles() ?: emptyArray()
            children.asSequence()
                .filter { !it.name.endsWith(INTERNAL_TMP_SUFFIX) }
                .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                .take(maxListEntries)
                .map { child ->
                    WorkspaceDirEntry(
                        name = child.name,
                        isDirectory = child.isDirectory,
                        sizeBytes = if (child.isFile) child.length() else 0L,
                        lastModifiedMs = child.lastModified(),
                    )
                }
                .toList()
        }
    }

    suspend fun mkdir(path: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val dir = resolvePathLocked(path, allowRoot = false)
            if (dir.exists()) {
                if (!dir.isDirectory) {
                    throw WorkspaceIoException("A file already exists at '$path'")
                }
                return@withLock
            }
            if (!dir.mkdirs() && !dir.isDirectory) {
                throw WorkspaceIoException("Failed creating directory '$path'")
            }
        }
    }

    suspend fun remove(path: String, recursive: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val target = resolvePathLocked(path, allowRoot = false)
            if (!target.exists()) {
                return@withLock false
            }
            if (target.isDirectory) {
                val children = target.listFiles()
                if (!recursive && children != null && children.isNotEmpty()) {
                    throw WorkspaceIoException("Directory is not empty (pass recursive=true): $path")
                }
                target.deleteRecursively()
            } else {
                target.delete()
            }
        }
    }

    suspend fun copy(fromPath: String, toPath: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val src = resolvePathLocked(fromPath, allowRoot = false)
            val dst = resolvePathLocked(toPath, allowRoot = false)
            if (!src.exists() || !src.isFile) {
                throw WorkspaceIoException("Source file does not exist: $fromPath")
            }
            if (dst.exists() && dst.isDirectory) {
                throw WorkspaceInvalidArgumentException("Destination is a directory: $toPath")
            }
            if (src.canonicalFile == dst.canonicalFile) {
                return@withLock
            }
            if (src.length() > maxFileBytes) {
                throw WorkspaceQuotaExceededException("Source file exceeds per-file limit")
            }
            val srcBytes = src.readBytes()
            if (srcBytes.size > maxFileBytes) {
                throw WorkspaceQuotaExceededException("Source file exceeds per-file limit")
            }
            val existingDstSize = if (dst.exists() && dst.isFile) dst.length() else 0L
            val projected = totalBytesLocked() - existingDstSize + srcBytes.size
            if (projected > maxTotalBytes) {
                throw WorkspaceQuotaExceededException("Workspace quota exceeded ($projected > $maxTotalBytes bytes)")
            }
            val parent = dst.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw WorkspaceIoException("Failed creating destination parent directory")
            }
            writeBytesAtomicLocked(dst, srcBytes)
        }
    }

    suspend fun move(fromPath: String, toPath: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureRootLocked()
            val src = resolvePathLocked(fromPath, allowRoot = false)
            val dst = resolvePathLocked(toPath, allowRoot = false)
            if (!src.exists()) {
                throw WorkspaceIoException("Source path does not exist: $fromPath")
            }
            val srcCanon = src.canonicalFile
            val dstCanon = dst.canonicalFile
            if (srcCanon == dstCanon) {
                return@withLock
            }
            if (src.isDirectory && dstCanon.path.startsWith("${srcCanon.path}${File.separator}")) {
                throw WorkspaceInvalidArgumentException("Cannot move a directory into its own subdirectory: $toPath")
            }
            if (dst.exists() && dst.isDirectory) {
                throw WorkspaceInvalidArgumentException("Destination is a directory: $toPath")
            }
            val parent = dst.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw WorkspaceIoException("Failed creating destination parent directory")
            }
            try {
                Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (t: Throwable) {
                throw WorkspaceIoException("Failed moving '$fromPath' to '$toPath': ${t.message}", t)
            }
        }
    }

    private fun ensureRootLocked() {
        if (!workspaceDir.exists() && !workspaceDir.mkdirs() && !workspaceDir.isDirectory) {
            throw WorkspaceIoException("Unable to create workspace directory: ${workspaceDir.absolutePath}")
        }
    }

    private fun resolvePathLocked(rawPath: String, allowRoot: Boolean): File {
        if ('\u0000' in rawPath || '\n' in rawPath || '\r' in rawPath) {
            throw WorkspaceInvalidArgumentException("Path contains invalid control characters")
        }
        val normalized = rawPath.trim().trimStart('/')
        if (normalized.isEmpty()) {
            if (allowRoot) return workspaceDir
            throw WorkspaceInvalidArgumentException("Path must not be empty")
        }
        val rootCanonical = workspaceDir.canonicalFile
        val candidate = File(rootCanonical, normalized).canonicalFile
        val rootPath = rootCanonical.path
        val candidatePath = candidate.path
        val isRoot = candidatePath == rootPath
        val isInside = candidatePath.startsWith("$rootPath${File.separator}")
        if (!isRoot && !isInside) {
            throw WorkspaceAccessDeniedException("Path escapes workspace directory: $rawPath")
        }
        if (isRoot && !allowRoot) {
            throw WorkspaceInvalidArgumentException("Operation cannot target the workspace root directly")
        }
        return candidate
    }

    private fun totalBytesLocked(): Long {
        if (!workspaceDir.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(workspaceDir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val files = cur.listFiles() ?: continue
            for (child in files) {
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile && !child.name.endsWith(INTERNAL_TMP_SUFFIX)) {
                    total += child.length()
                }
            }
        }
        return total
    }

    private fun writeBytesAtomicLocked(targetFile: File, bytes: ByteArray) {
        val tmpFile = File(targetFile.parentFile, ".${targetFile.name}$INTERNAL_TMP_SUFFIX")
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
            if (t is WorkspaceIoException) throw t
            throw WorkspaceIoException("Failed writing file '${targetFile.name}': ${t.message}", t)
        }
    }

    companion object {
        const val WORKSPACE_DIR_NAME = "workspace"
        const val DEFAULT_MAX_FILE_BYTES = 512L * 1024
        const val DEFAULT_MAX_TOTAL_BYTES = 16L * 1024 * 1024
        const val DEFAULT_MAX_LIST_ENTRIES = 512
        private const val INTERNAL_TMP_SUFFIX = ".droidx.tmp"
    }
}
