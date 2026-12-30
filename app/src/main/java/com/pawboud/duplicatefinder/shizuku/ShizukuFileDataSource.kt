package com.pawboud.duplicatefinder.shizuku

import com.pawboud.duplicatefinder.IPrivilegedFileService
import com.pawboud.duplicatefinder.engine.FileDataSource
import com.pawboud.duplicatefinder.engine.TraversalResult
import com.pawboud.duplicatefinder.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * [FileDataSource] backed by [IPrivilegedFileService] over Shizuku Binder IPC.
 */
class ShizukuFileDataSource(
    private val service: IPrivilegedFileService
) : FileDataSource {

    override val isPrivileged: Boolean = true

    override suspend fun listFiles(
        roots: List<String>,
        minSizeBytes: Long,
        includeEmptyFiles: Boolean,
        includeHiddenFiles: Boolean,
        excludedDirNames: Set<String>,
        onFileVisited: (count: Int, currentPath: String) -> Unit
    ): TraversalResult = withContext(Dispatchers.IO) {
        val results = ArrayList<FileEntry>(1024)
        val sessionId = service.startTraversal(
            roots,
            minSizeBytes,
            includeEmptyFiles,
            includeHiddenFiles,
            excludedDirNames.toList()
        )
        if (sessionId < 0L) {
            return@withContext TraversalResult(files = results)
        }
        try {
            var count = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val batch = service.nextBatch(sessionId, 150)
                if (batch.isEmpty()) break

                for (row in batch) {
                    val parts = row.split('\t')
                    if (parts.size >= 6) {
                        val entry = FileEntry(
                            path = parts[0],
                            name = parts[1],
                            size = parts[2].toLongOrNull() ?: 0L,
                            lastModified = parts[3].toLongOrNull() ?: 0L,
                            deviceId = parts[4].toLongOrNull() ?: 0L,
                            inode = parts[5].toLongOrNull() ?: 0L
                        )
                        results.add(entry)
                        count++
                    }
                }
                if (results.isNotEmpty()) {
                    onFileVisited(count, results.last().path)
                }
            }
            onFileVisited(count, "")
        } finally {
            runCatching { service.closeSession(sessionId) }
        }
        TraversalResult(files = results)
    }

    override suspend fun computePartialHash(path: String, size: Long): String? = withContext(Dispatchers.IO) {
        runCatching { service.computePartialHash(path, size) }.getOrNull()
    }

    override suspend fun computeFullHash(path: String): String? = withContext(Dispatchers.IO) {
        runCatching { service.computeFullHash(path) }.getOrNull()
    }

    override suspend fun areBytesEqual(pathA: String, pathB: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { service.areBytesEqual(pathA, pathB) }.getOrDefault(false)
    }

    override suspend fun deleteFile(path: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val result = service.deleteFile(path)
            if (result.isNullOrEmpty()) null else result
        }.getOrElse { it.message ?: "Lỗi Shizuku IPC" }
    }
}
