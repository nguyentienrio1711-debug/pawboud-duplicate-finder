package com.pawboud.duplicatefinder.ui

import android.app.Application
import android.os.Build
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pawboud.duplicatefinder.engine.DuplicateDetector
import com.pawboud.duplicatefinder.engine.FileDataSource
import com.pawboud.duplicatefinder.engine.LocalFileDataSource
import com.pawboud.duplicatefinder.model.DeleteResult
import com.pawboud.duplicatefinder.model.KeepStrategy
import com.pawboud.duplicatefinder.model.ScanConfig
import com.pawboud.duplicatefinder.model.ScanPhase
import com.pawboud.duplicatefinder.model.ScanProgress
import com.pawboud.duplicatefinder.model.ScanResult
import com.pawboud.duplicatefinder.shizuku.ShizukuFileDataSource
import com.pawboud.duplicatefinder.shizuku.ShizukuManager
import com.pawboud.duplicatefinder.shizuku.ShizukuUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ScanScopePreset(val labelVi: String, val requiresShizukuHint: Boolean = false) {
    STORAGE_ROOT("Toàn bộ bộ nhớ"),
    ANDROID_DATA("Android/data & obb (Shizuku)", requiresShizukuHint = true),
    DOWNLOAD("Download"),
    MEDIA("DCIM & Pictures"),
    CUSTOM("Tùy chỉnh");

    fun resolvePaths(externalRoot: String): List<String> = when (this) {
        STORAGE_ROOT -> listOf(externalRoot)
        ANDROID_DATA -> listOf("$externalRoot/Android/data", "$externalRoot/Android/obb")
        DOWNLOAD -> listOf("$externalRoot/Download")
        MEDIA -> listOf("$externalRoot/DCIM", "$externalRoot/Pictures")
        CUSTOM -> emptyList()
    }
}

data class MainUiState(
    val selectedPreset: ScanScopePreset = ScanScopePreset.STORAGE_ROOT,
    val customPath: String = Environment.getExternalStorageDirectory().absolutePath,
    val minSizeBytes: Long = 1L,
    val includeHiddenFiles: Boolean = false,
    val verifyByteByByte: Boolean = false,
    val keepStrategy: KeepStrategy = KeepStrategy.CLEANEST_NAME,
    val hasAllFilesPermission: Boolean = false,
    val showPermissionRequiredDialog: Boolean = false,
    val isScanning: Boolean = false,
    val isDeleting: Boolean = false,
    val progress: ScanProgress = ScanProgress(),
    val scanResult: ScanResult? = null,
    val lastDeleteResult: DeleteResult? = null,
    val errorMessage: String? = null
) {
    val totalSelectedCount: Int
        get() = scanResult?.groups?.sumOf { group ->
            group.items.count { it.selectedForDeletion }
        } ?: 0

    val totalSelectedBytes: Long
        get() = scanResult?.groups?.sumOf { it.selectedBytes } ?: 0L
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val shizukuManager = ShizukuManager(application)
    val shizukuState: StateFlow<ShizukuUiState> = shizukuManager.state

    private val externalRoot: String =
        runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")

    private val _uiState = MutableStateFlow(MainUiState(customPath = externalRoot))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null

    init {
        shizukuManager.register()
        refreshStoragePermission()
    }

    override fun onCleared() {
        super.onCleared()
        shizukuManager.unregister()
    }

    fun refreshStoragePermission() {
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        _uiState.value = _uiState.value.copy(hasAllFilesPermission = hasAllFiles)
        shizukuManager.refreshStatus()
        if (shizukuState.value.isPermissionGranted && !shizukuState.value.isServiceBound) {
            shizukuManager.bindPrivilegedService()
        }
    }

    fun selectPreset(preset: ScanScopePreset) {
        _uiState.value = _uiState.value.copy(selectedPreset = preset, errorMessage = null)
    }

    fun updateCustomPath(path: String) {
        _uiState.value = _uiState.value.copy(customPath = path)
    }

    fun updateMinSizeBytes(bytes: Long) {
        _uiState.value = _uiState.value.copy(minSizeBytes = bytes)
    }

    fun toggleIncludeHidden(include: Boolean) {
        _uiState.value = _uiState.value.copy(includeHiddenFiles = include)
    }

    fun toggleVerifyByteByByte(verify: Boolean) {
        _uiState.value = _uiState.value.copy(verifyByteByByte = verify)
    }

    fun updateKeepStrategy(strategy: KeepStrategy) {
        _uiState.value = _uiState.value.copy(keepStrategy = strategy)
    }

    fun dismissError() {
        _uiState.value = _uiState.value.copy(errorMessage = null)
    }

    fun dismissPermissionDialog() {
        _uiState.value = _uiState.value.copy(showPermissionRequiredDialog = false)
    }

    fun dismissDeleteResult() {
        _uiState.value = _uiState.value.copy(lastDeleteResult = null)
    }

    fun startScan() {
        if (_uiState.value.isScanning) return

        refreshStoragePermission()

        val roots = when (_uiState.value.selectedPreset) {
            ScanScopePreset.CUSTOM -> _uiState.value.customPath
                .split(",", ";")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            else -> _uiState.value.selectedPreset.resolvePaths(externalRoot)
        }

        if (roots.isEmpty()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Vui lòng nhập ít nhất một đường dẫn hợp lệ.")
            return
        }

        val dataSource = resolveDataSource()
        if (!dataSource.isPrivileged && !_uiState.value.hasAllFilesPermission) {
            _uiState.value = _uiState.value.copy(showPermissionRequiredDialog = true)
            return
        }

        if (_uiState.value.selectedPreset.requiresShizukuHint && !dataSource.isPrivileged) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Thư mục Android/data & obb trên Android 15 cần quyền Shizuku. Hãy cấp quyền Shizuku ở thẻ phía trên."
            )
            return
        }

        val config = ScanConfig(
            roots = roots,
            minSizeBytes = _uiState.value.minSizeBytes,
            includeEmptyFiles = false,
            includeHiddenFiles = _uiState.value.includeHiddenFiles,
            verifyByteByByte = _uiState.value.verifyByteByByte,
            keepStrategy = _uiState.value.keepStrategy
        )

        scanJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isScanning = true,
                showPermissionRequiredDialog = false,
                scanResult = null,
                lastDeleteResult = null,
                errorMessage = null,
                progress = ScanProgress(phase = ScanPhase.TRAVERSING)
            )
            try {
                val detector = DuplicateDetector(dataSource)
                val result = detector.scan(config) { progress ->
                    _uiState.value = _uiState.value.copy(progress = progress)
                }
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    scanResult = result
                )
            } catch (_: CancellationException) {
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    progress = _uiState.value.progress.copy(phase = ScanPhase.CANCELLED)
                )
            } catch (remoteEx: android.os.RemoteException) {
                shizukuManager.refreshStatus()
                if (shizukuState.value.isPermissionGranted) {
                    shizukuManager.bindPrivilegedService()
                }
                if (_uiState.value.hasAllFilesPermission && !_uiState.value.selectedPreset.requiresShizukuHint) {
                    runCatching {
                        val fallbackDetector = DuplicateDetector(LocalFileDataSource())
                        val fallbackResult = fallbackDetector.scan(config) { progress ->
                            _uiState.value = _uiState.value.copy(progress = progress)
                        }
                        _uiState.value = _uiState.value.copy(
                            isScanning = false,
                            scanResult = fallbackResult
                        )
                    }.onFailure { fallbackEx ->
                        _uiState.value = _uiState.value.copy(
                            isScanning = false,
                            progress = _uiState.value.progress.copy(phase = ScanPhase.ERROR),
                            errorMessage = "Lỗi Shizuku Binder (${remoteEx.message}); fallback cũng lỗi: ${fallbackEx.message}"
                        )
                    }
                } else {
                    _uiState.value = _uiState.value.copy(
                        isScanning = false,
                        progress = _uiState.value.progress.copy(phase = ScanPhase.ERROR),
                        errorMessage = "Dịch vụ Shizuku bị ngắt kết nối (${remoteEx.message}). Hãy nhấn 'Kết nối dịch vụ hệ thống' rồi thử lại."
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isScanning = false,
                    progress = _uiState.value.progress.copy(phase = ScanPhase.ERROR),
                    errorMessage = "Lỗi khi quét: ${e.message ?: "Không xác định"}"
                )
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
    }

    fun toggleItemSelection(groupId: String, path: String) {
        val currentResult = _uiState.value.scanResult ?: return
        val updatedGroups = currentResult.groups.map { group ->
            if (group.id != groupId) {
                group
            } else {
                group.copy(
                    items = group.items.map { item ->
                        if (item.entry.path == path) {
                            item.copy(selectedForDeletion = !item.selectedForDeletion)
                        } else {
                            item
                        }
                    }
                )
            }
        }
        _uiState.value = _uiState.value.copy(
            scanResult = currentResult.copy(groups = updatedGroups)
        )
    }

    fun selectRecommendedDuplicates() {
        val currentResult = _uiState.value.scanResult ?: return
        val updatedGroups = currentResult.groups.map { group ->
            group.copy(
                items = group.items.map { item ->
                    item.copy(selectedForDeletion = !item.keepRecommended)
                }
            )
        }
        _uiState.value = _uiState.value.copy(
            scanResult = currentResult.copy(groups = updatedGroups)
        )
    }

    fun deselectAll() {
        val currentResult = _uiState.value.scanResult ?: return
        val updatedGroups = currentResult.groups.map { group ->
            group.copy(
                items = group.items.map { item ->
                    item.copy(selectedForDeletion = false)
                }
            )
        }
        _uiState.value = _uiState.value.copy(
            scanResult = currentResult.copy(groups = updatedGroups)
        )
    }

    fun deleteSelectedFiles() {
        val currentResult = _uiState.value.scanResult ?: return
        if (_uiState.value.isDeleting) return

        val targets = currentResult.groups.flatMap { group ->
            group.items.filter { it.selectedForDeletion }.map { it.entry }
        }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isDeleting = true)
            val dataSource = resolveDataSource()
            val deleted = ArrayList<String>()
            val failed = LinkedHashMap<String, String>()
            var freedBytes = 0L

            for (entry in targets) {
                val error = dataSource.deleteFile(entry.path)
                if (error == null) {
                    deleted.add(entry.path)
                    freedBytes += entry.size
                } else {
                    failed[entry.path] = error
                }
            }

            val deletedSet = deleted.toHashSet()
            val remainingGroups = currentResult.groups
                .mapNotNull { group ->
                    val remainingItems = group.items.filter { it.entry.path !in deletedSet }
                    if (remainingItems.size >= 2) {
                        group.copy(items = remainingItems)
                    } else {
                        null
                    }
                }

            val newWasted = remainingGroups.sumOf { it.wastedBytes }
            _uiState.value = _uiState.value.copy(
                isDeleting = false,
                scanResult = currentResult.copy(
                    groups = remainingGroups,
                    totalWastedBytes = newWasted
                ),
                lastDeleteResult = DeleteResult(
                    deletedPaths = deleted,
                    failedPaths = failed,
                    freedBytes = freedBytes
                )
            )
        }
    }

    private fun resolveDataSource(): FileDataSource {
        val service = shizukuManager.getServiceOrNull()
        return if (service != null) {
            ShizukuFileDataSource(service)
        } else {
            LocalFileDataSource()
        }
    }
}
