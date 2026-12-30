package com.pawboud.duplicatefinder.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pawboud.duplicatefinder.model.DuplicateGroup
import com.pawboud.duplicatefinder.model.KeepStrategy
import com.pawboud.duplicatefinder.model.PrivilegeMode
import com.pawboud.duplicatefinder.model.ScanPhase
import com.pawboud.duplicatefinder.shizuku.ShizukuUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    onRequestAllFilesPermission: () -> Unit,
    onOpenShizukuApp: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val shizukuState by viewModel.shizukuState.collectAsState()
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Pawboud Duplicate Finder",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Android 15 • ${shizukuState.privilegeMode.labelVi}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshStoragePermission() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Làm mới trạng thái quyền")
                    }
                }
            )
        },
        bottomBar = {
            val selectedCount = uiState.totalSelectedCount
            if (uiState.scanResult != null && selectedCount > 0) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Đã chọn $selectedCount file",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Giải phóng: ${formatBytes(uiState.totalSelectedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Button(
                            onClick = { showDeleteConfirm = true },
                            enabled = !uiState.isDeleting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (uiState.isDeleting) "Đang xóa..." else "Xóa đã chọn")
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Dedicated Shizuku Privilege & Deep System Access Hub
            item {
                ShizukuControlCard(
                    shizukuState = shizukuState,
                    hasAllFilesPermission = uiState.hasAllFilesPermission,
                    onRequestShizukuPermission = { viewModel.shizukuManager.requestPermission() },
                    onBindService = { viewModel.shizukuManager.bindPrivilegedService() },
                    onOpenShizukuApp = onOpenShizukuApp,
                    onRequestAllFilesPermission = onRequestAllFilesPermission
                )
            }

            // 2. Scan Scope & Algorithm Settings
            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Phạm vi quét & Thuật toán phân biệt",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ScanScopePreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = uiState.selectedPreset == preset,
                                    onClick = { viewModel.selectPreset(preset) },
                                    label = { Text(preset.labelVi) }
                                )
                            }
                        }

                        if (uiState.selectedPreset == ScanScopePreset.CUSTOM) {
                            OutlinedTextField(
                                value = uiState.customPath,
                                onValueChange = { viewModel.updateCustomPath(it) },
                                label = { Text("Đường dẫn thư mục (cách nhau bởi dấu phẩy)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Text(
                            text = "Kích thước tối thiểu",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                1L to ">= 1 B",
                                10 * 1024L to ">= 10 KB",
                                100 * 1024L to ">= 100 KB",
                                1024 * 1024L to ">= 1 MB"
                            ).forEach { (bytes, label) ->
                                FilterChip(
                                    selected = uiState.minSizeBytes == bytes,
                                    onClick = { viewModel.updateMinSizeBytes(bytes) },
                                    label = { Text(label) }
                                )
                            }
                        }

                        Text(
                            text = "Chiến lược giữ lại bản gốc",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KeepStrategy.entries.forEach { strategy ->
                                FilterChip(
                                    selected = uiState.keepStrategy == strategy,
                                    onClick = { viewModel.updateKeepStrategy(strategy) },
                                    label = { Text(strategy.labelVi) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Đối chiếu từng byte (Byte-by-byte)", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Kiểm tra lại từng byte sau SHA-256 để đảm bảo chính xác 100%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = uiState.verifyByteByByte,
                                onCheckedChange = { viewModel.toggleVerifyByteByByte(it) }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Bao gồm file/thư mục ẩn (.)", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = uiState.includeHiddenFiles,
                                onCheckedChange = { viewModel.toggleIncludeHidden(it) }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { viewModel.startScan() },
                                enabled = !uiState.isScanning,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (uiState.isScanning) "Đang quét..." else "Bắt đầu quét")
                            }
                            if (uiState.isScanning) {
                                OutlinedButton(onClick = { viewModel.cancelScan() }) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Dừng")
                                }
                            }
                        }
                    }
                }
            }

            // 3. Error banner
            if (uiState.errorMessage != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = uiState.errorMessage ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.dismissError() }) {
                                Text("Đóng")
                            }
                        }
                    }
                }
            }

            // 4. Live Scan Progress
            if (uiState.isScanning || uiState.progress.phase == ScanPhase.CANCELLED) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = uiState.progress.phase.labelVi,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            val total = uiState.progress.totalFilesToHash
                            if (total > 0) {
                                LinearProgressIndicator(
                                    progress = { (uiState.progress.processedFiles.toFloat() / total).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "${uiState.progress.processedFiles} / $total file (${uiState.progress.candidateGroups} nhóm nghi ngờ)",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else if (uiState.isScanning) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = "Đã tìm thấy ${uiState.progress.filesScanned} file...",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (uiState.progress.currentPath.isNotEmpty()) {
                                Text(
                                    text = uiState.progress.currentPath,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // 5. Scan Result Summary
            uiState.scanResult?.let { result ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = when {
                                    result.totalFilesScanned == 0 ->
                                        "Không đọc được file nào (0 file)"
                                    result.groups.isEmpty() ->
                                        "Không phát hiện file trùng lặp nào!"
                                    else ->
                                        "Tìm thấy ${result.groups.size} nhóm trùng lặp"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Đã quét ${result.totalFilesScanned} file (${result.dirsVisited} thư mục) trong ${result.durationMs} ms • " +
                                    "Lãng phí: ${formatBytes(result.totalWastedBytes)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (result.dirsDenied > 0 || result.skippedErrors > 0) {
                                Text(
                                    text = "Bị từ chối quyền: ${result.dirsDenied} thư mục, ${result.skippedErrors} file (bật Shizuku để quét sâu hơn)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Text(
                                text = if (result.usedShizuku) "Chế độ: Shizuku hệ thống" else "Chế độ: Bộ nhớ thông thường (All Files)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (result.groups.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { viewModel.selectRecommendedDuplicates() }) {
                                        Text("Chọn bản trùng gợi ý")
                                    }
                                    TextButton(onClick = { viewModel.deselectAll() }) {
                                        Text("Bỏ chọn tất cả")
                                    }
                                }
                            }
                        }
                    }
                }

                items(result.groups, key = { it.id }) { group ->
                    DuplicateGroupCard(
                        group = group,
                        onToggleItem = { path -> viewModel.toggleItemSelection(group.id, path) }
                    )
                }
            }
        }
    }

    if (uiState.showPermissionRequiredDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissPermissionDialog() },
            title = { Text("Cần cấp quyền truy cập file") },
            text = {
                Text(
                    "Trên Android 15, ứng dụng cần quyền \"Truy cập tất cả tệp (All Files)\" hoặc \"Shizuku\" thì mới đọc và quét được dữ liệu trong bộ nhớ."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissPermissionDialog()
                        onRequestAllFilesPermission()
                    }
                ) {
                    Text("Cấp quyền bộ nhớ")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (shizukuState.isBinderAlive && !shizukuState.isPermissionGranted) {
                        TextButton(
                            onClick = {
                                viewModel.dismissPermissionDialog()
                                viewModel.shizukuManager.requestPermission()
                            }
                        ) {
                            Text("Cấp Shizuku")
                        }
                    }
                    TextButton(onClick = { viewModel.dismissPermissionDialog() }) {
                        Text("Đóng")
                    }
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Xác nhận xóa file trùng lặp") },
            text = {
                Text(
                    "Bạn sắp xóa ${uiState.totalSelectedCount} file trùng lặp, " +
                        "giải phóng ${formatBytes(uiState.totalSelectedBytes)}. Hành động này không thể hoàn tác."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteSelectedFiles()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Xóa ngay")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Hủy")
                }
            }
        )
    }

    uiState.lastDeleteResult?.let { del ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteResult() },
            title = { Text("Kết quả dọn dẹp") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Đã xóa thành công: ${del.deletedPaths.size} file")
                    Text("Dung lượng đã giải phóng: ${formatBytes(del.freedBytes)}")
                    if (del.failedPaths.isNotEmpty()) {
                        Text(
                            "Không thể xóa ${del.failedPaths.size} file (thiếu quyền hoặc đang bị khóa).",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissDeleteResult() }) {
                    Text("Đóng")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShizukuControlCard(
    shizukuState: ShizukuUiState,
    hasAllFilesPermission: Boolean,
    onRequestShizukuPermission: () -> Unit,
    onBindService: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onRequestAllFilesPermission: () -> Unit
) {
    val isReady = shizukuState.isServiceBound
    val containerColor = when (shizukuState.privilegeMode) {
        PrivilegeMode.SHIZUKU_ROOT, PrivilegeMode.SHIZUKU_SHELL -> MaterialTheme.colorScheme.primaryContainer
        PrivilegeMode.NORMAL -> MaterialTheme.colorScheme.surfaceVariant
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isReady) Icons.Default.CheckCircle else Icons.Default.AdminPanelSettings,
                    contentDescription = null,
                    tint = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Trung tâm quyền Shizuku & Hệ thống",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = shizukuState.statusMessage,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (shizukuState.privilegedUid != null) {
                Text(
                    text = "Process UID: ${shizukuState.privilegedUid} • Binder: Đang kết nối",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!shizukuState.isShizukuInstalled || !shizukuState.isBinderAlive) {
                    OutlinedButton(onClick = onOpenShizukuApp) {
                        Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Mở / Cài Shizuku")
                    }
                } else if (!shizukuState.isPermissionGranted) {
                    Button(onClick = onRequestShizukuPermission) {
                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Cấp quyền Shizuku")
                    }
                } else if (!shizukuState.isServiceBound) {
                    Button(onClick = onBindService) {
                        Text("Kết nối dịch vụ hệ thống")
                    }
                }

                if (!hasAllFilesPermission) {
                    OutlinedButton(onClick = onRequestAllFilesPermission) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Cấp quyền bộ nhớ (All Files)")
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    onToggleItem: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(true) }
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${group.items.size} bản giống nhau • ${formatBytes(group.fileSize)}/file",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "SHA-256: ${group.sha256.take(16)}… • Lãng phí: ${formatBytes(group.wastedBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Thu gọn" else "Mở rộng")
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    group.items.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = item.selectedForDeletion,
                                onCheckedChange = { onToggleItem(item.entry.path) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = item.entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    AssistChip(
                                        onClick = { onToggleItem(item.entry.path) },
                                        label = {
                                            Text(
                                                text = if (item.selectedForDeletion) "XÓA" else "GIỮ LẠI",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    )
                                }
                                Text(
                                    text = item.entry.path,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Sửa đổi: ${dateFormat.format(Date(item.entry.lastModified))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}
