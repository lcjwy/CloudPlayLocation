package com.chan.location.service.mock

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.chan.location.core.common.MockCheck
import com.chan.location.core.common.MockCheckError
import com.chan.location.core.data.SettingsRepository
import com.chan.location.core.data.model.SelectedPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 持久化开关表达用户意图；启停串行处理，实际注入状态由当前服务会话上报。
 * 命令协调与会话回调共用同一组锁，集中在一个进程级入口维护这些不变量。
 */
@Suppress("TooManyFunctions")
object MockLocationManager {
    private const val TAG = "MockLocationMgr"

    private lateinit var appCtx: Context
    private lateinit var settings: SettingsRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val controlMutex = Mutex()
    private val commandLock = Any()
    private val commandVersion = MockCommandVersion()
    private val ownerLock = Any()
    private var serviceOwner: Any? = null
    private var ownerCommandVersion = -1L
    private var ownerAttached = false
    private var acceptRuntimeUpdates = false
    private val mutableRuntimeState = MutableStateFlow(MockRuntimeState.STOPPED)

    @Volatile
    private var current: SelectedPoint? = null

    /** 请求开关，而非注入效果；保留原 DataStore 键与进程恢复语义。 */
    val running: Flow<Boolean> get() = settings.mockEnabled

    val runtimeState: StateFlow<MockRuntimeState> = mutableRuntimeState.asStateFlow()

    fun init(
        app: Application,
        settingsRepository: SettingsRepository,
    ) {
        if (::appCtx.isInitialized) return
        appCtx = app
        settings = settingsRepository
        val initialVersion = commandVersion.currentVersion
        scope.launch {
            controlMutex.withLock { restoreIfRequested(initialVersion) }
            reconcileOnChange()
        }
    }

    private suspend fun restoreIfRequested(version: Long) {
        val point = settings.selectedPoint.first()
        val requested = settings.mockEnabled.first()
        val interval = settings.intervalMs.first()
        if (!isCurrentCommand(version)) return
        current = point
        // 所有 provider 操作由服务的共享 worker 排序，不能跨线程直接注销。
        cleanupResidualProviders()
        if (requested && point != null) {
            prepareStart(version)
            val intent = MockLocationService.intent(appCtx, point, interval, version)
            val started =
                startInjectionSafe(intent, version)
            if (started && isCurrentCommand(version)) showToast(R.string.mock_resumed)
        } else if (requested) {
            settings.setMockEnabled(false)
            if (isCurrentCommand(version)) showToast(R.string.mock_stopped_on_exit)
        }
    }

    private fun reconcileOnChange() {
        scope.launch {
            combine(
                settings.floatingEnabled,
                settings.mockEnabled,
                settings.intervalMs,
            ) { floating, requested, interval ->
                Triple(floating, requested, interval)
            }.distinctUntilChanged().collect {
                controlMutex.withLock { reconcileLatest(commandVersion.currentVersion) }
            }
        }
    }

    /** 发射值只作为唤醒信号：等待 Mutex 后重新读取，避免旧发射晚停/晚启动。 */
    @Suppress("ReturnCount")
    private suspend fun reconcileLatest(version: Long) {
        val requested = settings.mockEnabled.first()
        val point = settings.selectedPoint.first()
        val interval = settings.intervalMs.first()
        val floating = settings.floatingEnabled.first()
        if (!isCurrentCommand(version)) return
        current = point
        if (!requested || point == null) {
            if (requested) settings.setMockEnabled(false)
            stopServices(version)
            return
        }
        prepareStart(version)
        val intent = MockLocationService.intent(appCtx, point, interval, version)
        if (!startInjectionSafe(intent, version)) return
        if (!isCurrentCommand(version)) return
        if (floating && Settings.canDrawOverlays(appCtx)) {
            startFloatingSafe(version)
        } else {
            appCtx.stopService(Intent(appCtx, FloatingControlService::class.java))
        }
    }

    /** 必须在 controlMutex 内调用，失败回滚不能脱离当前命令另行排队。 */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun startInjectionSafe(
        intent: Intent,
        version: Long,
    ): Boolean {
        if (!isCurrentRequest(version)) return false
        return try {
            if (MockLocationService.isAlive) {
                try {
                    appCtx.startService(intent)
                } catch (ignore: IllegalStateException) {
                    appCtx.startForegroundService(intent)
                }
            } else {
                appCtx.startForegroundService(intent)
            }
            if (isCurrentCommand(version)) {
                true
            } else {
                // 新命令尚在 Mutex 外等待，可安全取消刚刚被取代的启动。
                cleanupResidualProviders()
                appCtx.stopService(Intent(appCtx, MockLocationService::class.java))
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "start location service failed", e)
            if (isCurrentCommand(version)) {
                settings.setMockEnabled(false)
                setErrorIfCurrent(version)
                showToast(R.string.mock_start_failed)
            }
            false
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun startFloatingSafe(version: Long) {
        try {
            val intent = Intent(appCtx, FloatingControlService::class.java)
            appCtx.startForegroundService(intent)
            if (!isCurrentCommand(version)) appCtx.stopService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "start floating service failed", e)
            if (isCurrentCommand(version)) {
                settings.setFloatingEnabled(false)
                showToast(R.string.float_start_failed)
            }
        }
    }

    /** 启动与换点统一写请求开关，旧服务尚未销毁时重新开启也不会遗漏 true。 */
    suspend fun start(point: SelectedPoint) {
        val version =
            synchronized(commandLock) {
                commandVersion.start().also { prepareStart(it) }
            }
        controlMutex.withLock {
            if (!isCurrentCommand(version)) return@withLock
            settings.setSelectedPoint(point)
            if (!isCurrentCommand(version)) return@withLock
            settings.setMockEnabled(true)
            if (!isCurrentCommand(version)) return@withLock
            current = settings.selectedPoint.first()
            val interval = settings.intervalMs.first()
            if (!isCurrentCommand(version) || !settings.mockEnabled.first()) return@withLock
            prepareStart(version)
            val intent = MockLocationService.intent(appCtx, current, interval, version)
            startInjectionSafe(intent, version)
        }
    }

    /** 先同步取消注入，再串行落库/停服；旧停止不能清理后续新启动的会话。 */
    fun stop() {
        val version =
            synchronized(commandLock) {
                commandVersion.stop().also {
                    clearRuntimeOwner()
                    cleanupResidualProviders()
                }
            }
        scope.launch {
            controlMutex.withLock {
                if (!isCurrentCommand(version)) return@withLock
                settings.setMockEnabled(false)
                stopServices(version)
            }
        }
    }

    private fun stopServices(version: Long) {
        synchronized(commandLock) {
            if (!isCurrentCommand(version)) return
            clearRuntimeOwner(preserveError = true)
            cleanupResidualProviders()
            appCtx.stopService(Intent(appCtx, MockLocationService::class.java))
            appCtx.stopService(Intent(appCtx, FloatingControlService::class.java))
        }
    }

    private fun cleanupResidualProviders() {
        MockLocationService.stopInjectionAndCleanup(appCtx)
    }

    fun attachService(
        owner: Any,
        version: Long,
    ) {
        synchronized(ownerLock) {
            if (!isCurrentCommand(version)) return
            val alreadyAttached =
                serviceOwner === owner && ownerCommandVersion == version && ownerAttached
            serviceOwner = owner
            ownerCommandVersion = version
            ownerAttached = true
            if (acceptRuntimeUpdates && !alreadyAttached) {
                mutableRuntimeState.value = MockRuntimeState.STARTING
            }
        }
    }

    fun detachService(owner: Any) {
        synchronized(ownerLock) {
            if (serviceOwner !== owner) return
            // 保留最后会话的身份，使其排队中的失败回滚仍可完成；新 attach 会替换身份。
            ownerAttached = false
            if (!isCurrentCommand(ownerCommandVersion)) return
            if (mutableRuntimeState.value != MockRuntimeState.ERROR) {
                mutableRuntimeState.value = MockRuntimeState.STOPPED
            }
        }
    }

    fun updateRuntimeState(
        owner: Any,
        status: MockRuntimeState,
    ) {
        synchronized(ownerLock) {
            val activeOwner = serviceOwner === owner && ownerAttached && acceptRuntimeUpdates
            if (activeOwner && isCurrentRequest(ownerCommandVersion)) {
                mutableRuntimeState.value = status
            }
        }
    }

    /** 失败只允许回滚仍属于当前请求的注入会话，不能覆盖后续重新开启。 */
    fun onMockProvidersFailed(owner: Any) {
        val version =
            synchronized(ownerLock) {
                if (serviceOwner !== owner ||
                    !acceptRuntimeUpdates ||
                    !isCurrentCommand(ownerCommandVersion)
                ) {
                    return
                }
                ownerCommandVersion
            }
        scope.launch {
            controlMutex.withLock {
                val ownsCurrentSession =
                    synchronized(ownerLock) {
                        serviceOwner === owner &&
                            ownerCommandVersion == version &&
                            acceptRuntimeUpdates
                    }
                if (!ownsCurrentSession || !isCurrentCommand(version)) return@withLock
                setErrorIfCurrent(version)
                settings.setMockEnabled(false)
            }
        }
    }

    /** 悬浮窗失败只回滚悬浮窗开关。 */
    fun onFloatingServiceDead() {
        scope.launch {
            controlMutex.withLock { settings.setFloatingEnabled(false) }
        }
    }

    private fun isCurrentCommand(version: Long): Boolean = commandVersion.matches(version)

    internal fun isCurrentRequest(version: Long): Boolean = commandVersion.canStart(version)

    private fun prepareStart(version: Long) {
        synchronized(ownerLock) {
            if (!isCurrentRequest(version)) return
            acceptRuntimeUpdates = true
            if (ownerCommandVersion != version ||
                mutableRuntimeState.value == MockRuntimeState.STOPPED ||
                mutableRuntimeState.value == MockRuntimeState.ERROR
            ) {
                mutableRuntimeState.value = MockRuntimeState.STARTING
            }
        }
    }

    private fun clearRuntimeOwner(preserveError: Boolean = false) {
        synchronized(ownerLock) {
            acceptRuntimeUpdates = false
            serviceOwner = null
            ownerCommandVersion = -1L
            ownerAttached = false
            if (!preserveError || mutableRuntimeState.value != MockRuntimeState.ERROR) {
                mutableRuntimeState.value = MockRuntimeState.STOPPED
            }
        }
    }

    private fun setErrorIfCurrent(version: Long) {
        synchronized(ownerLock) {
            if (!isCurrentCommand(version)) return
            acceptRuntimeUpdates = false
            mutableRuntimeState.value = MockRuntimeState.ERROR
        }
    }

    private fun showToast(message: Int) {
        mainHandler.post { Toast.makeText(appCtx, message, Toast.LENGTH_LONG).show() }
    }

    /** 悬浮窗长按入口（无 UI 环境校验）。返回错误文案；null 表示成功。 */
    fun tryToggleFromOverlay(): String? {
        if (!::appCtx.isInitialized) return "应用尚未初始化"
        return when {
            MockLocationService.isAlive -> {
                stop()
                null
            }

            else -> {
                val point = current
                when (val error = MockCheck.validate(appCtx, overlayRequired = false)) {
                    null ->
                        if (point == null) {
                            "请先在应用内选择位置"
                        } else {
                            scope.launch { start(point) }
                            null
                        }

                    else -> mockCheckMessage(error)
                }
            }
        }
    }

    private fun mockCheckMessage(error: MockCheckError): String =
        when (error) {
            MockCheckError.LOCATION_PERMISSION -> "请先授予定位权限"
            MockCheckError.MOCK_NOT_SELECTED ->
                if (MockCheck.isLocationEnabled(appCtx)) {
                    "请先在开发者选项中选择本应用为模拟位置应用"
                } else {
                    "请先开启系统位置后重试；若仍失败，请在开发者选项中选择本应用"
                }
            MockCheckError.OVERLAY_PERMISSION -> "请先授予悬浮窗权限"
        }
}
