package com.pawboud.duplicatefinder.shizuku

import android.system.Os
import android.system.OsConstants
import com.pawboud.duplicatefinder.IPrivilegedFileService
import com.pawboud.duplicatefinder.engine.HashingUtils
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged process (ADB Shell UID 2000 or Root UID 0).
 * Strictly caps every Binder IPC response by both item count and byte/char budget
 * to prevent TransactionTooLargeException / Binder buffer exhaustion on large directories.
 */
class PrivilegedFileService : IPrivilegedFileService.Stub() {

    private class TraversalSession(
        val dirQueue: ArrayDeque<File>,
        val pendingEncoded: ArrayDeque<String>,
        val visitedCanonicalDirs: HashSet<String>,
        val minSizeBytes: Long,
        val includeEmptyFiles: Boolean,
        val includeHiddenFiles: Boolean,
        val excludedDirNames: Set<String>
    )

    private val sessionCounter = AtomicLong(1L)
    private val sessions = ConcurrentHashMap<Long, TraversalSession>()

    override fun getUid(): Int = Os.getuid()

    override fun getPid(): Int = Os.getpid()

    override fun startTraversal(
        roots: List<String>,
        minSizeBytes: Long,
        includeEmptyFiles: Boolean,
        includeHiddenFiles: Boolean,
        excludedDirNames: List<String>
    ): Long {
        return runCatching {
            val dirQueue = ArrayDeque<File>()
            roots.forEach { rootPath ->
                val file = File(rootPath)
                if (file.exists() && file.isDirectory) {
                    dirQueue.add(file)
                }
            }
            val sessionId = sessionCounter.getAndIncrement()
            sessions[sessionId] = TraversalSession(
                dirQueue = dirQueue,
                pendingEncoded = ArrayDeque(512),
                visitedCanonicalDirs = HashSet(),
                minSizeBytes = minSizeBytes,
                includeEmptyFiles = includeEmptyFiles,
                includeHiddenFiles = includeHiddenFiles,
                excludedDirNames = excludedDirNames.toSet()
            )
            sessionId
        }.getOrDefault(-1L)
    }

    override fun nextBatch(sessionId: Long, maxItems: Int): List<String> {
        val session = sessions[sessionId] ?: return emptyList()
        val effectiveMaxItems = maxItems.coerceIn(1, 200)
        val batch = ArrayList<String>(effectiveMaxItems)
        var currentChars = 0

        return runCatching {
            while (batch.size < effectiveMaxItems && currentChars < MAX_BATCH_CHARS) {
                // Drain buffered items first so even a 100,000-file directory is safely paginated
                while (session.pendingEncoded.isNotEmpty() &&
                    batch.size < effectiveMaxItems &&
                    currentChars < MAX_BATCH_CHARS
                ) {
                    val item = session.pendingEncoded.removeFirst()
                    batch.add(item)
                    currentChars += item.length
                }

                if (batch.size >= effectiveMaxItems || currentChars >= MAX_BATCH_CHARS) {
                    break
                }

                if (session.dirQueue.isEmpty()) {
                    break
                }

                val dir = session.dirQueue.removeFirst()
                val canonicalDir = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                if (!session.visitedCanonicalDirs.add(canonicalDir)) continue

                val children = dir.listFiles() ?: continue
                for (child in children) {
                    val name = child.name
                    if (!session.includeHiddenFiles && name.startsWith(".")) continue

                    val stat = runCatching { Os.lstat(child.absolutePath) }.getOrNull() ?: continue
                    if (OsConstants.S_ISLNK(stat.st_mode)) continue

                    if (OsConstants.S_ISDIR(stat.st_mode)) {
                        if (name !in session.excludedDirNames) {
                            session.dirQueue.add(child)
                        }
                    } else if (OsConstants.S_ISREG(stat.st_mode)) {
                        val size = stat.st_size
                        val validSize = if (session.includeEmptyFiles) size >= 0L else size >= session.minSizeBytes
                        if (validSize) {
                            val encoded = buildString(128) {
                                append(child.absolutePath.replace('\t', ' '))
                                append('\t')
                                append(name.replace('\t', ' '))
                                append('\t')
                                append(size)
                                append('\t')
                                append(child.lastModified())
                                append('\t')
                                append(stat.st_dev)
                                append('\t')
                                append(stat.st_ino)
                            }
                            session.pendingEncoded.addLast(encoded)
                        }
                    }
                }
            }
            batch
        }.getOrElse {
            batch
        }
    }

    override fun closeSession(sessionId: Long) {
        sessions.remove(sessionId)
    }

    override fun computePartialHash(path: String, size: Long): String? {
        return runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching null
            HashingUtils.computePartialSha256(file, size)
        }.getOrNull()
    }

    override fun computeFullHash(path: String): String? {
        return runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching null
            HashingUtils.computeFullSha256(file)
        }.getOrNull()
    }

    override fun areBytesEqual(pathA: String, pathB: String): Boolean {
        return runCatching {
            HashingUtils.areFilesByteEqual(File(pathA), File(pathB))
        }.getOrDefault(false)
    }

    override fun deleteFile(path: String): String {
        return runCatching {
            val file = File(path)
            if (!file.exists()) return@runCatching "File không tồn tại"
            if (file.delete()) "" else "Không thể xóa file (có thể filesystem read-only)"
        }.getOrElse { it.message ?: "Lỗi không xác định" }
    }

    override fun destroy() {
        sessions.clear()
        exitProcess(0)
    }

    companion object {
        // Keep each Binder parcel well below Android's 1 MB transaction limit (~180 KB of UTF-16 chars)
        private const val MAX_BATCH_CHARS = 180_000
    }
}
