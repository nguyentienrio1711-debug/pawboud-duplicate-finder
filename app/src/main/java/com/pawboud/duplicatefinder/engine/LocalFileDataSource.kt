package com.pawboud.duplicatefinder.engine

import com.pawboud.duplicatefinder.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Standard file data source using Java/Android file APIs.
 * Uses [Files.isSymbolicLink] to avoid symlink loops and attempts to read
 * Unix `(st_dev, st_ino)` via reflection/Android Os when available so hardlinks are not misclassified.
 */
class LocalFileDataSource : FileDataSource {

    override val isPrivileged: Boolean = false

    override suspend fun listFiles(
        roots: List<String>,
        minSizeBytes: Long,
        includeEmptyFiles: Boolean,
        includeHiddenFiles: Boolean,
        excludedDirNames: Set<String>,
        onFileVisited: (count: Int, currentPath: String) -> Unit
    ): TraversalResult = withContext(Dispatchers.IO) {
        val results = ArrayList<FileEntry>(1024)
        val visitedCanonicalDirs = HashSet<String>()
        val queue = ArrayDeque<File>()

        roots.forEach { rootPath ->
            val rootFile = File(rootPath)
            if (rootFile.exists() && rootFile.isDirectory) {
                queue.add(rootFile)
            }
        }

        var count = 0
        var dirsVisited = 0
        var dirsDenied = 0
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val dir = queue.removeFirst()

            val canonicalDir = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!visitedCanonicalDirs.add(canonicalDir)) continue

            val children = dir.listFiles()
            if (children == null) {
                dirsDenied++
                continue
            }
            dirsVisited++
            for (child in children) {
                currentCoroutineContext().ensureActive()
                val name = child.name
                if (!includeHiddenFiles && name.startsWith(".")) continue

                val isSymlink = runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                if (isSymlink) continue

                if (child.isDirectory) {
                    if (name !in excludedDirNames) {
                        queue.add(child)
                    }
                } else if (child.isFile) {
                    val size = child.length()
                    val validSize = if (includeEmptyFiles) size >= 0L else size >= minSizeBytes
                    if (validSize) {
                        val (dev, ino) = readDeviceAndInode(child)
                        results.add(
                            FileEntry(
                                path = child.absolutePath,
                                name = name,
                                size = size,
                                lastModified = child.lastModified(),
                                deviceId = dev,
                                inode = ino
                            )
                        )
                        count++
                        if (count == 1 || count % 10 == 0) {
                            onFileVisited(count, child.absolutePath)
                        }
                    }
                }
            }
        }
        onFileVisited(count, "")
        TraversalResult(files = results, dirsVisited = dirsVisited, dirsDenied = dirsDenied)
    }

    override suspend fun computePartialHash(path: String, size: Long): String? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching null
            HashingUtils.computePartialSha256(file, size)
        }.getOrNull()
    }

    override suspend fun computeFullHash(path: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching null
            HashingUtils.computeFullSha256(file)
        }.getOrNull()
    }

    override suspend fun areBytesEqual(pathA: String, pathB: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            HashingUtils.areFilesByteEqual(File(pathA), File(pathB))
        }.getOrDefault(false)
    }

    override suspend fun deleteFile(path: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            if (!file.exists()) return@runCatching "File không tồn tại"
            if (file.delete()) null else "Không có quyền xóa hoặc file đang bị khóa"
        }.getOrElse { it.message ?: "Lỗi không xác định" }
    }

    private fun readDeviceAndInode(file: File): Pair<Long, Long> {
        return runCatching {
            val osClass = Class.forName("android.system.Os")
            val lstatMethod = osClass.getMethod("lstat", String::class.java)
            val stat = lstatMethod.invoke(null, file.absolutePath)
            val dev = stat.javaClass.getField("st_dev").getLong(stat)
            val ino = stat.javaClass.getField("st_ino").getLong(stat)
            dev to ino
        }.getOrDefault(0L to 0L)
    }
}

object HashingUtils {
    private const val PARTIAL_SLICE_BYTES = 4096
    private const val FULL_BUFFER_BYTES = 64 * 1024

    fun computePartialSha256(file: File, size: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Mix exact size into partial hash so different-sized files never collide
        digest.update(longToBytes(size))

        if (size <= PARTIAL_SLICE_BYTES * 3L) {
            return computeFullSha256(file)
        }

        val buffer = ByteArray(PARTIAL_SLICE_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            // 1. Head slice
            raf.seek(0L)
            val headRead = raf.read(buffer)
            if (headRead > 0) digest.update(buffer, 0, headRead)

            // 2. Middle slice
            val midOffset = (size / 2L) - (PARTIAL_SLICE_BYTES / 2L)
            raf.seek(midOffset.coerceAtLeast(0L))
            val midRead = raf.read(buffer)
            if (midRead > 0) digest.update(buffer, 0, midRead)

            // 3. Tail slice
            val tailOffset = (size - PARTIAL_SLICE_BYTES).coerceAtLeast(0L)
            raf.seek(tailOffset)
            val tailRead = raf.read(buffer)
            if (tailRead > 0) digest.update(buffer, 0, tailRead)
        }

        return digest.digest().toHex()
    }

    fun computeFullSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(FULL_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    fun areFilesByteEqual(fileA: File, fileB: File): Boolean {
        if (!fileA.isFile || !fileB.isFile) return false
        if (fileA.length() != fileB.length()) return false
        val bufA = ByteArray(FULL_BUFFER_BYTES)
        val bufB = ByteArray(FULL_BUFFER_BYTES)
        FileInputStream(fileA).use { inA ->
            FileInputStream(fileB).use { inB ->
                while (true) {
                    val readA = readFullyChunk(inA, bufA)
                    val readB = readFullyChunk(inB, bufB)
                    if (readA != readB) return false
                    if (readA == 0) return true
                    for (i in 0 until readA) {
                        if (bufA[i] != bufB[i]) return false
                    }
                }
            }
        }
    }

    private fun readFullyChunk(input: FileInputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) break
            offset += read
        }
        return offset
    }

    private fun longToBytes(value: Long): ByteArray {
        return byteArrayOf(
            (value ushr 56).toByte(),
            (value ushr 48).toByte(),
            (value ushr 40).toByte(),
            (value ushr 32).toByte(),
            (value ushr 24).toByte(),
            (value ushr 16).toByte(),
            (value ushr 8).toByte(),
            value.toByte()
        )
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
