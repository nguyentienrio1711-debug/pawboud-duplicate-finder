package com.pawboud.duplicatefinder.engine

import com.pawboud.duplicatefinder.model.DuplicateGroup
import com.pawboud.duplicatefinder.model.DuplicateItem
import com.pawboud.duplicatefinder.model.FileEntry
import com.pawboud.duplicatefinder.model.KeepStrategy
import com.pawboud.duplicatefinder.model.ScanConfig
import com.pawboud.duplicatefinder.model.ScanPhase
import com.pawboud.duplicatefinder.model.ScanProgress
import com.pawboud.duplicatefinder.model.ScanResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Multi-stage duplicate file detection engine:
 * 1. Traversal & symlink/hidden filtering
 * 2. Hardlink / same-inode & duplicate-path deduplication
 * 3. Exact file size grouping (eliminates all unique-size files in O(n))
 * 4. Partial SHA-256 hash (head + middle + tail + size) to eliminate mismatches without full I/O
 * 5. Full cryptographic SHA-256 hash over entire file contents
 * 6. Optional byte-for-byte verification for 100% mathematical certainty
 * 7. Smart "keep best" selection based on [KeepStrategy]
 */
class DuplicateDetector(
    private val dataSource: FileDataSource
) {
    suspend fun scan(
        config: ScanConfig,
        onProgress: (ScanProgress) -> Unit = {}
    ): ScanResult {
        val startTime = System.currentTimeMillis()
        var skippedErrors = 0

        // Stage 1: Traverse filesystem
        onProgress(ScanProgress(phase = ScanPhase.TRAVERSING))
        val traversal = dataSource.listFiles(
            roots = config.roots,
            minSizeBytes = config.minSizeBytes,
            includeEmptyFiles = config.includeEmptyFiles,
            includeHiddenFiles = config.includeHiddenFiles,
            excludedDirNames = config.excludedDirNames
        ) { count, currentPath ->
            onProgress(
                ScanProgress(
                    phase = ScanPhase.TRAVERSING,
                    filesScanned = count,
                    currentPath = currentPath
                )
            )
        }

        // Stage 2: Deduplicate same-path and hardlinked entries (same st_dev + st_ino)
        val uniqueEntries = deduplicatePhysicalEntries(traversal.files)

        // Stage 3: Group by exact file size
        onProgress(
            ScanProgress(
                phase = ScanPhase.GROUPING_BY_SIZE,
                filesScanned = uniqueEntries.size
            )
        )
        val sizeGroups = uniqueEntries
            .groupBy { it.size }
            .values
            .filter { it.size >= 2 }

        val partialCandidatesCount = sizeGroups.sumOf { it.size }

        // Stage 4: Partial hash (head + middle + tail + size)
        var processedPartial = 0
        val partialGroups = ArrayList<List<FileEntry>>()
        for (group in sizeGroups) {
            currentCoroutineContext().ensureActive()
            val byPartial = HashMap<String, MutableList<FileEntry>>()
            for (entry in group) {
                currentCoroutineContext().ensureActive()
                val partialHash = dataSource.computePartialHash(entry.path, entry.size)
                processedPartial++
                onProgress(
                    ScanProgress(
                        phase = ScanPhase.PARTIAL_HASHING,
                        filesScanned = uniqueEntries.size,
                        candidateGroups = sizeGroups.size,
                        processedFiles = processedPartial,
                        totalFilesToHash = partialCandidatesCount,
                        currentPath = entry.path
                    )
                )
                if (partialHash != null) {
                    byPartial.getOrPut(partialHash) { ArrayList() }.add(entry)
                } else {
                    skippedErrors++
                }
            }
            byPartial.values.filter { it.size >= 2 }.forEach { partialGroups.add(it) }
        }

        // Stage 5: Full SHA-256 hash
        val fullCandidatesCount = partialGroups.sumOf { it.size }
        var processedFull = 0
        val fullHashGroups = ArrayList<Pair<String, List<FileEntry>>>()

        for (group in partialGroups) {
            currentCoroutineContext().ensureActive()
            val byFullHash = HashMap<String, MutableList<FileEntry>>()
            for (entry in group) {
                currentCoroutineContext().ensureActive()
                val fullHash = dataSource.computeFullHash(entry.path)
                processedFull++
                onProgress(
                    ScanProgress(
                        phase = ScanPhase.FULL_HASHING,
                        filesScanned = uniqueEntries.size,
                        candidateGroups = partialGroups.size,
                        processedFiles = processedFull,
                        totalFilesToHash = fullCandidatesCount,
                        currentPath = entry.path
                    )
                )
                if (fullHash != null) {
                    byFullHash.getOrPut(fullHash) { ArrayList() }.add(entry)
                } else {
                    skippedErrors++
                }
            }
            byFullHash.entries
                .filter { it.value.size >= 2 }
                .forEach { (hash, entries) -> fullHashGroups.add(hash to entries) }
        }

        // Stage 6 (Optional): Byte-by-byte verification against the anchor file in each group
        val verifiedGroups = if (config.verifyByteByByte) {
            val verified = ArrayList<Pair<String, List<FileEntry>>>()
            var processedVerify = 0
            val totalVerify = fullHashGroups.sumOf { it.second.size }
            for ((hash, entries) in fullHashGroups) {
                currentCoroutineContext().ensureActive()
                val anchor = entries.first()
                val confirmed = mutableListOf(anchor)
                for (i in 1 until entries.size) {
                    currentCoroutineContext().ensureActive()
                    val candidate = entries[i]
                    processedVerify++
                    onProgress(
                        ScanProgress(
                            phase = ScanPhase.BYTE_VERIFYING,
                            filesScanned = uniqueEntries.size,
                            candidateGroups = fullHashGroups.size,
                            processedFiles = processedVerify,
                            totalFilesToHash = totalVerify,
                            currentPath = candidate.path
                        )
                    )
                    if (dataSource.areBytesEqual(anchor.path, candidate.path)) {
                        confirmed.add(candidate)
                    }
                }
                if (confirmed.size >= 2) {
                    verified.add(hash to confirmed)
                }
            }
            verified
        } else {
            fullHashGroups
        }

        // Stage 7: Rank & select keep-best candidate per group
        val duplicateGroups = verifiedGroups
            .map { (sha256, entries) ->
                val sorted = sortByKeepPreference(entries, config.keepStrategy)
                val items = sorted.mapIndexed { index, entry ->
                    val keep = index == 0
                    DuplicateItem(
                        entry = entry,
                        keepRecommended = keep,
                        selectedForDeletion = !keep
                    )
                }
                DuplicateGroup(
                    id = "${entries.first().size}_$sha256",
                    sha256 = sha256,
                    fileSize = entries.first().size,
                    items = items
                )
            }
            .sortedByDescending { it.wastedBytes }

        val totalWasted = duplicateGroups.sumOf { it.wastedBytes }
        val durationMs = System.currentTimeMillis() - startTime

        onProgress(
            ScanProgress(
                phase = ScanPhase.COMPLETED,
                filesScanned = uniqueEntries.size,
                candidateGroups = duplicateGroups.size
            )
        )

        return ScanResult(
            groups = duplicateGroups,
            totalFilesScanned = uniqueEntries.size,
            totalWastedBytes = totalWasted,
            durationMs = durationMs,
            usedShizuku = dataSource.isPrivileged,
            skippedErrors = skippedErrors,
            dirsVisited = traversal.dirsVisited,
            dirsDenied = traversal.dirsDenied
        )
    }

    /**
     * Prevents hardlinks (same st_dev & st_ino) and duplicate paths from being counted as separate duplicates.
     */
    internal fun deduplicatePhysicalEntries(entries: List<FileEntry>): List<FileEntry> {
        val seenPaths = HashSet<String>(entries.size)
        val seenInodes = HashSet<Pair<Long, Long>>(entries.size)
        val result = ArrayList<FileEntry>(entries.size)

        for (entry in entries) {
            val normalizedPath = runCatching { File(entry.path).canonicalPath }.getOrDefault(entry.path)
            if (!seenPaths.add(normalizedPath)) continue

            if (entry.inode != 0L && entry.deviceId != 0L) {
                val devIno = entry.deviceId to entry.inode
                if (!seenInodes.add(devIno)) continue
            }
            result.add(entry)
        }
        return result
    }

    internal fun sortByKeepPreference(
        entries: List<FileEntry>,
        strategy: KeepStrategy
    ): List<FileEntry> {
        return when (strategy) {
            KeepStrategy.OLDEST -> entries.sortedWith(
                compareBy<FileEntry> { it.lastModified }
                    .thenBy { copyPenaltyScore(it) }
                    .thenBy { it.name.length }
            )
            KeepStrategy.NEWEST -> entries.sortedWith(
                compareByDescending<FileEntry> { it.lastModified }
                    .thenBy { copyPenaltyScore(it) }
                    .thenBy { it.name.length }
            )
            KeepStrategy.CLEANEST_NAME -> entries.sortedWith(
                compareBy<FileEntry> { copyPenaltyScore(it) }
                    .thenBy { it.name.length }
                    .thenBy { it.lastModified }
                    .thenBy { it.path.length }
            )
        }
    }

    private fun copyPenaltyScore(entry: FileEntry): Int {
        var score = 0
        val lowerName = entry.name.lowercase()
        val lowerPath = entry.path.lowercase()

        // Penalize "(1)", "(2)", "- copy", "_copy", "copy of"
        if (COPY_SUFFIX_REGEX.containsMatchIn(lowerName)) score += 10
        if (lowerName.contains("copy") || lowerName.contains("bản sao")) score += 8

        // Penalize transient/cache/trash folders
        if (lowerPath.contains("/.trash") || lowerPath.contains("/trash")) score += 20
        if (lowerPath.contains("/cache") || lowerPath.contains("/temp")) score += 15
        if (lowerPath.contains("/download")) score += 3

        return score
    }

    companion object {
        private val COPY_SUFFIX_REGEX = Regex("""(\(\d+\)|-\s?copy|_\d+)(\.[^.]+)?$""")
    }
}
