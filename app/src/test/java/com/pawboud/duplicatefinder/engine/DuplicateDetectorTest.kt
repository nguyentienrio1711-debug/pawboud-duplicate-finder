package com.pawboud.duplicatefinder.engine

import com.pawboud.duplicatefinder.model.FileEntry
import com.pawboud.duplicatefinder.model.KeepStrategy
import com.pawboud.duplicatefinder.model.ScanConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DuplicateDetectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `finds exact duplicates across nested directories and ignores unique files`() = runTest {
        val dirA = tempFolder.newFolder("dirA")
        val dirB = tempFolder.newFolder("dirB")

        val content = "Pawboud exact duplicate payload 1234567890".repeat(50).toByteArray()
        File(dirA, "report.pdf").writeBytes(content)
        File(dirB, "report (1).pdf").writeBytes(content)
        File(dirB, "unique.pdf").writeBytes("Different content".toByteArray())

        val detector = DuplicateDetector(LocalFileDataSource())
        val result = detector.scan(
            ScanConfig(
                roots = listOf(tempFolder.root.absolutePath),
                minSizeBytes = 1L,
                keepStrategy = KeepStrategy.CLEANEST_NAME
            )
        )

        assertEquals(3, result.totalFilesScanned)
        assertEquals(1, result.groups.size)

        val group = result.groups.first()
        assertEquals(2, group.items.size)
        assertEquals(content.size.toLong(), group.fileSize)
        assertEquals(content.size.toLong(), group.wastedBytes)

        // Cleanest name "report.pdf" should be kept; "report (1).pdf" should be marked for deletion
        val kept = group.items.first { !it.selectedForDeletion }
        val deleted = group.items.first { it.selectedForDeletion }
        assertEquals("report.pdf", kept.entry.name)
        assertEquals("report (1).pdf", deleted.entry.name)
    }

    @Test
    fun `distinguishes large files with identical head middle and tail but different byte in between`() = runTest {
        val size = 64 * 1024 // 64 KB (> 3 * 4 KB partial slices)
        val bytesA = ByteArray(size) { 0x41 }
        val bytesB = bytesA.copyOf()
        // Mutate a byte at offset 8192 (between head 0..4096 and middle 30720..34816)
        bytesB[8192] = 0x42

        val dir = tempFolder.newFolder("large")
        File(dir, "a.bin").writeBytes(bytesA)
        File(dir, "b.bin").writeBytes(bytesB)

        val detector = DuplicateDetector(LocalFileDataSource())
        val result = detector.scan(
            ScanConfig(
                roots = listOf(dir.absolutePath),
                minSizeBytes = 1L,
                verifyByteByByte = true
            )
        )

        assertEquals(0, result.groups.size)
    }

    @Test
    fun `skips empty files by default and includes them when configured`() = runTest {
        val dir = tempFolder.newFolder("empty")
        File(dir, "empty1.txt").writeBytes(ByteArray(0))
        File(dir, "empty2.txt").writeBytes(ByteArray(0))

        val detector = DuplicateDetector(LocalFileDataSource())

        val defaultResult = detector.scan(
            ScanConfig(roots = listOf(dir.absolutePath), minSizeBytes = 1L, includeEmptyFiles = false)
        )
        assertEquals(0, defaultResult.groups.size)

        val includedResult = detector.scan(
            ScanConfig(roots = listOf(dir.absolutePath), minSizeBytes = 0L, includeEmptyFiles = true)
        )
        assertEquals(1, includedResult.groups.size)
        assertEquals(2, includedResult.groups.first().items.size)
    }

    @Test
    fun `deduplicates hardlinked entries sharing same deviceId and inode`() {
        val detector = DuplicateDetector(LocalFileDataSource())
        val entries = listOf(
            FileEntry("/storage/a.dat", "a.dat", 1024L, 1000L, deviceId = 42L, inode = 999L),
            FileEntry("/storage/b.dat", "b.dat", 1024L, 1000L, deviceId = 42L, inode = 999L),
            FileEntry("/storage/c.dat", "c.dat", 1024L, 1000L, deviceId = 42L, inode = 1000L)
        )

        val deduped = detector.deduplicatePhysicalEntries(entries)
        assertEquals(2, deduped.size)
        assertTrue(deduped.any { it.path == "/storage/a.dat" })
        assertFalse(deduped.any { it.path == "/storage/b.dat" })
        assertTrue(deduped.any { it.path == "/storage/c.dat" })
    }

    @Test
    fun `keep strategy respects oldest and newest timestamps`() {
        val detector = DuplicateDetector(LocalFileDataSource())
        val oldFile = FileEntry("/dir/old.jpg", "old.jpg", 5000L, 1000L)
        val newFile = FileEntry("/dir/new.jpg", "new.jpg", 5000L, 9000L)

        val oldestFirst = detector.sortByKeepPreference(listOf(newFile, oldFile), KeepStrategy.OLDEST)
        assertEquals("old.jpg", oldestFirst.first().name)

        val newestFirst = detector.sortByKeepPreference(listOf(oldFile, newFile), KeepStrategy.NEWEST)
        assertEquals("new.jpg", newestFirst.first().name)
    }

    @Test
    fun `scans and deletes via ShizukuFileDataSource IPC pipeline`() = runTest {
        val dir = tempFolder.newFolder("shizuku_sim")
        val payload = "Shizuku privileged scan test payload".repeat(40).toByteArray()
        val f1 = File(dir, "original.apk").apply { writeBytes(payload) }
        val f2 = File(dir, "original (1).apk").apply { writeBytes(payload) }

        val fakeService = object : com.pawboud.duplicatefinder.IPrivilegedFileService {
            override fun asBinder(): android.os.IBinder? = null
            private var returned = false
            override fun getUid(): Int = 2000
            override fun getPid(): Int = 1234
            override fun startTraversal(
                roots: MutableList<String>?,
                minSizeBytes: Long,
                includeEmptyFiles: Boolean,
                includeHiddenFiles: Boolean,
                excludedDirNames: MutableList<String>?
            ): Long {
                returned = false
                return 1L
            }

            override fun nextBatch(sessionId: Long, maxItems: Int): MutableList<String> {
                if (returned) return mutableListOf()
                returned = true
                return mutableListOf(
                    "${f1.absolutePath}\t${f1.name}\t${f1.length()}\t${f1.lastModified()}\t1\t101",
                    "${f2.absolutePath}\t${f2.name}\t${f2.length()}\t${f2.lastModified()}\t1\t102"
                )
            }

            override fun closeSession(sessionId: Long) {}
            override fun computePartialHash(path: String, size: Long): String =
                HashingUtils.computePartialSha256(File(path), size)
            override fun computeFullHash(path: String): String =
                HashingUtils.computeFullSha256(File(path))
            override fun areBytesEqual(pathA: String, pathB: String): Boolean =
                HashingUtils.areFilesByteEqual(File(pathA), File(pathB))
            override fun deleteFile(path: String): String =
                if (File(path).delete()) "" else "Failed"
            override fun destroy() {}
        }

        val shizukuSource = com.pawboud.duplicatefinder.shizuku.ShizukuFileDataSource(fakeService)
        val detector = DuplicateDetector(shizukuSource)
        val result = detector.scan(
            ScanConfig(
                roots = listOf(dir.absolutePath),
                minSizeBytes = 1L,
                verifyByteByByte = true
            )
        )

        assertTrue(result.usedShizuku)
        assertEquals(2, result.totalFilesScanned)
        assertEquals(1, result.groups.size)

        val toDelete = result.groups.first().items.first { it.selectedForDeletion }
        assertEquals("original (1).apk", toDelete.entry.name)
        assertEquals(null, shizukuSource.deleteFile(toDelete.entry.path))
        assertFalse(f2.exists())
        assertTrue(f1.exists())
    }

    @Test
    fun `paginates 1200 files in single directory in bounded batches`() = runTest {
        val dir = tempFolder.newFolder("many_files")
        val allEntries = (1..1200).map { i ->
            val path = "${dir.absolutePath}/file_$i.txt"
            "$path\tfile_$i.txt\t100\t1000\t1\t$i"
        }

        val observedBatchSizes = mutableListOf<Int>()
        val fakeService = object : com.pawboud.duplicatefinder.IPrivilegedFileService {
            override fun asBinder(): android.os.IBinder? = null
            private var cursor = 0
            override fun getUid(): Int = 2000
            override fun getPid(): Int = 1234
            override fun startTraversal(
                roots: MutableList<String>?,
                minSizeBytes: Long,
                includeEmptyFiles: Boolean,
                includeHiddenFiles: Boolean,
                excludedDirNames: MutableList<String>?
            ): Long {
                cursor = 0
                return 1L
            }

            override fun nextBatch(sessionId: Long, maxItems: Int): MutableList<String> {
                val end = (cursor + maxItems).coerceAtMost(allEntries.size)
                val slice = allEntries.subList(cursor, end).toMutableList()
                cursor = end
                if (slice.isNotEmpty()) observedBatchSizes.add(slice.size)
                return slice
            }

            override fun closeSession(sessionId: Long) {}
            override fun computePartialHash(path: String, size: Long): String? = null
            override fun computeFullHash(path: String): String? = null
            override fun areBytesEqual(pathA: String, pathB: String): Boolean = false
            override fun deleteFile(path: String): String = ""
            override fun destroy() {}
        }

        val shizukuSource = com.pawboud.duplicatefinder.shizuku.ShizukuFileDataSource(fakeService)
        val traversal = shizukuSource.listFiles(
            roots = listOf(dir.absolutePath),
            minSizeBytes = 1L,
            includeEmptyFiles = false,
            includeHiddenFiles = false,
            excludedDirNames = emptySet()
        ) { _, _ -> }

        assertEquals(1200, traversal.files.size)
        assertTrue(observedBatchSizes.isNotEmpty())
        assertTrue(observedBatchSizes.all { it <= 150 })
    }
}
