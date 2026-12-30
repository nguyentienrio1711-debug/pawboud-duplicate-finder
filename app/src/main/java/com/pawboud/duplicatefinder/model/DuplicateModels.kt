package com.pawboud.duplicatefinder.model

enum class KeepStrategy(val labelVi: String) {
    CLEANEST_NAME("Ưu tiên tên gốc (ít hậu tố copy)"),
    OLDEST("Giữ bản cũ nhất"),
    NEWEST("Giữ bản mới nhất")
}

enum class ScanPhase(val labelVi: String) {
    IDLE("Sẵn sàng"),
    TRAVERSING("Đang quét danh sách file"),
    GROUPING_BY_SIZE("Đang nhóm theo kích thước"),
    PARTIAL_HASHING("Đang hash nhanh (Đầu / Giữa / Cuối)"),
    FULL_HASHING("Đang tính SHA-256 toàn phần"),
    BYTE_VERIFYING("Đang đối chiếu từng byte"),
    COMPLETED("Hoàn tất"),
    CANCELLED("Đã hủy"),
    ERROR("Có lỗi xảy ra")
}

enum class PrivilegeMode(val labelVi: String) {
    NORMAL("Quyền lưu trữ thông thường"),
    SHIZUKU_SHELL("Shizuku (ADB Shell - UID 2000)"),
    SHIZUKU_ROOT("Shizuku (Root - UID 0)")
}

data class FileEntry(
    val path: String,
    val name: String,
    val size: Long,
    val lastModified: Long,
    val deviceId: Long = 0L,
    val inode: Long = 0L
)

data class DuplicateItem(
    val entry: FileEntry,
    val keepRecommended: Boolean,
    val selectedForDeletion: Boolean
)

data class DuplicateGroup(
    val id: String,
    val sha256: String,
    val fileSize: Long,
    val items: List<DuplicateItem>
) {
    val wastedBytes: Long
        get() = fileSize * (items.size - 1).coerceAtLeast(0)

    val selectedBytes: Long
        get() = fileSize * items.count { it.selectedForDeletion }
}

data class ScanConfig(
    val roots: List<String>,
    val minSizeBytes: Long = 1L,
    val includeEmptyFiles: Boolean = false,
    val includeHiddenFiles: Boolean = false,
    val verifyByteByByte: Boolean = false,
    val keepStrategy: KeepStrategy = KeepStrategy.CLEANEST_NAME,
    val excludedDirNames: Set<String> = setOf("proc", "sys", "dev", "acct", "lost+found", ".git")
)

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val filesScanned: Int = 0,
    val candidateGroups: Int = 0,
    val processedFiles: Int = 0,
    val totalFilesToHash: Int = 0,
    val currentPath: String = ""
)

data class ScanResult(
    val groups: List<DuplicateGroup>,
    val totalFilesScanned: Int,
    val totalWastedBytes: Long,
    val durationMs: Long,
    val usedShizuku: Boolean,
    val skippedErrors: Int = 0,
    val dirsVisited: Int = 0,
    val dirsDenied: Int = 0
)

data class DeleteResult(
    val deletedPaths: List<String>,
    val failedPaths: Map<String, String>,
    val freedBytes: Long
)
