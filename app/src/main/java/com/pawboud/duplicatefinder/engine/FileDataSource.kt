package com.pawboud.duplicatefinder.engine

import com.pawboud.duplicatefinder.model.FileEntry

data class TraversalResult(
    val files: List<FileEntry>,
    val dirsVisited: Int = 0,
    val dirsDenied: Int = 0
)

/**
 * Abstraction over file system operations so the duplicate detection engine
 * can run identically over normal storage, Shizuku privileged IPC, or JVM unit tests.
 */
interface FileDataSource {
    val isPrivileged: Boolean

    /**
     * Recursively collects regular files under [roots], skipping symlinks and [excludedDirNames].
     */
    suspend fun listFiles(
        roots: List<String>,
        minSizeBytes: Long,
        includeEmptyFiles: Boolean,
        includeHiddenFiles: Boolean,
        excludedDirNames: Set<String>,
        onFileVisited: (count: Int, currentPath: String) -> Unit
    ): TraversalResult

    /**
     * Computes a fast partial SHA-256 hash using head + middle + tail slices + file size.
     * Returns null if the file cannot be read.
     */
    suspend fun computePartialHash(path: String, size: Long): String?

    /**
     * Computes the full SHA-256 hash of the file.
     * Returns null if the file cannot be read.
     */
    suspend fun computeFullHash(path: String): String?

    /**
     * Verifies whether two files are 100% identical byte-for-byte.
     */
    suspend fun areBytesEqual(pathA: String, pathB: String): Boolean

    /**
     * Deletes the file at [path]. Returns null on success, or an error message on failure.
     */
    suspend fun deleteFile(path: String): String?
}
