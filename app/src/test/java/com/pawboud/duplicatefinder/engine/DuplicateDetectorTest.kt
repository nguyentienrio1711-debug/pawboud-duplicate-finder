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
}
