package com.pawboud.duplicatefinder.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.pawboud.duplicatefinder.BuildConfig
import com.pawboud.duplicatefinder.IPrivilegedFileService
import com.pawboud.duplicatefinder.model.PrivilegeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

data class ShizukuUiState(
    val isShizukuInstalled: Boolean = false,
    val isBinderAlive: Boolean = false,
    val isPermissionGranted: Boolean = false,
    val isServiceBound: Boolean = false,
    val privilegedUid: Int? = null,
    val privilegeMode: PrivilegeMode = PrivilegeMode.NORMAL,
    val statusMessage: String = "Đang kiểm tra Shizuku..."
)

/**
 * Central coordinator for Shizuku permission requests, binder lifecycle,
 * and binding [PrivilegedFileService] for deep system access on Android 15.
 */
class ShizukuManager(private val context: Context) {

    private val _state = MutableStateFlow(ShizukuUiState())
    val state: StateFlow<ShizukuUiState> = _state.asStateFlow()

    @Volatile
    private var privilegedService: IPrivilegedFileService? = null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, PrivilegedFileService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shizuku_file_service")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = IPrivilegedFileService.Stub.asInterface(service)
            privilegedService = bound
            val uid = runCatching { bound.uid }.getOrNull()
            val mode = when (uid) {
                0 -> PrivilegeMode.SHIZUKU_ROOT
                2000 -> PrivilegeMode.SHIZUKU_SHELL
                else -> if (uid != null) PrivilegeMode.SHIZUKU_SHELL else PrivilegeMode.NORMAL
            }
            _state.value = _state.value.copy(
                isServiceBound = bound != null,
                privilegedUid = uid,
                privilegeMode = mode,
                statusMessage = when (mode) {
                    PrivilegeMode.SHIZUKU_ROOT -> "Đã kết nối Shizuku (Root UID 0) - Toàn quyền hệ thống"
                    PrivilegeMode.SHIZUKU_SHELL -> "Đã kết nối Shizuku (Shell UID 2000) - Truy cập Android/data & hệ thống"
                    PrivilegeMode.NORMAL -> "Đã kết nối dịch vụ Shizuku"
                }
            )
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            privilegedService = null
            refreshStatus()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
        if (_state.value.isPermissionGranted && !_state.value.isServiceBound) {
            bindPrivilegedService()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        privilegedService = null
        refreshStatus()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            refreshStatus()
            if (granted) {
                bindPrivilegedService()
            }
        }
    }

    fun register() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshStatus()
    }

    fun unregister() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        unbindPrivilegedService()
    }

    fun refreshStatus() {
        val installed = isPackageInstalled("moe.shizuku.privileged.api")
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val permissionGranted = if (binderAlive) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else {
            false
        }

        val bound = privilegedService != null && binderAlive && permissionGranted
        val uid = if (bound) runCatching { privilegedService?.uid }.getOrNull() else null
        val mode = when {
            !bound -> PrivilegeMode.NORMAL
            uid == 0 -> PrivilegeMode.SHIZUKU_ROOT
            else -> PrivilegeMode.SHIZUKU_SHELL
        }

        val message = when {
            !installed -> "Chưa cài đặt ứng dụng Shizuku"
            !binderAlive -> "Shizuku chưa chạy (hãy mở Shizuku và khởi động dịch vụ)"
            !permissionGranted -> "Shizuku đang chạy — Nhấn 'Cấp quyền Shizuku' để kích hoạt"
            !bound -> "Đã cấp quyền Shizuku — Đang kết nối dịch vụ hệ thống..."
            mode == PrivilegeMode.SHIZUKU_ROOT -> "Đã kết nối Shizuku (Root UID 0) - Toàn quyền hệ thống"
            else -> "Đã kết nối Shizuku (Shell UID 2000) - Truy cập sâu Android/data & hệ thống"
        }

        _state.value = ShizukuUiState(
            isShizukuInstalled = installed,
            isBinderAlive = binderAlive,
            isPermissionGranted = permissionGranted,
            isServiceBound = bound,
            privilegedUid = uid,
            privilegeMode = mode,
            statusMessage = message
        )
    }

    fun requestPermission() {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            refreshStatus()
            return
        }
        val alreadyGranted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (alreadyGranted) {
            bindPrivilegedService()
            refreshStatus()
        } else {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        }
    }

    fun bindPrivilegedService() {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return

        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }
    }

    fun unbindPrivilegedService() {
        runCatching {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        }
        privilegedService = null
    }

    fun getServiceOrNull(): IPrivilegedFileService? {
        val service = privilegedService ?: return null
        val alive = runCatching {
            val binder = service.asBinder()
            binder != null && binder.isBinderAlive && binder.pingBinder()
        }.getOrDefault(false)
        if (!alive) {
            privilegedService = null
            refreshStatus()
            return null
        }
        return service
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)
    }

    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 10042
    }
}
