package com.chan.location.service.mock

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.chan.location.core.common.MockCheck
import com.chan.location.core.common.MockLocationAccess
import java.util.concurrent.atomic.AtomicBoolean

internal data class InjectionTarget(
    val lat: Double,
    val lng: Double,
    val intervalMs: Int,
)

/** 一次注入会话。配置、注入、订阅、恢复和清理都在同一个共享队列中执行。 */
@Suppress("TooManyFunctions", "TooGenericExceptionCaught")
internal class MockInjectionEngine(
    private val context: Context,
    private val onState: (MockInjectionEngine, Long, MockRuntimeState) -> Unit,
    private val onMessage: (MockInjectionEngine, Long, Int) -> Unit,
    private val onFatal: (MockInjectionEngine, Long) -> Unit,
) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val providers = TestProviders(lm)
    private val stopped = AtomicBoolean(false)
    private val delivery = MockDeliveryHealth()
    private val recovery = DeliveryRecoveryPolicy()
    private var target: InjectionTarget? = null

    @Volatile
    private var requestVersion = -1L
    private var screenOn = true
    private var handler: Handler? = null
    private var listener: LocationListener? = null
    private var listenerLooper: Looper? = null
    private var listenerChannels: Set<String> = emptySet()
    private val droppedChannels = mutableSetOf<String>()
    private var listenerGeneration = 0L
    private var nextListenAt = 0L
    private var providersAdded = false
    private var locationEnabled = false
    private var appOpAllowed = false
    private var nextHealthAt = 0L
    private var apiErrorShown = false
    private var ineffectiveShown = false

    @Volatile
    private var state: MockRuntimeState? = null

    @Volatile
    private var lastProgressUptime = SystemClock.uptimeMillis()

    val isStopped: Boolean get() = stopped.get()

    private val registration =
        RegistrationRetry(
            maxFailures = 15,
            retryIntervalMs = 1_000L,
            onFirstFailure = {
                val message =
                    if (appOpAllowed) {
                        R.string.mock_registration_retry
                    } else {
                        R.string.mock_no_permission
                    }
                onMessage(this, requestVersion, message)
            },
            onGiveUp = { if (!isStopped) onFatal(this, requestVersion) },
        )

    fun configure(
        config: InjectionTarget,
        interactive: Boolean,
        version: Long,
    ) {
        MockInjectionWorker.post { worker ->
            if (isStopped || !MockLocationManager.isCurrentRequest(version)) return@post
            MockInjectionWorker.claim(this)
            if (requestVersion != version) registration.reset()
            requestVersion = version
            val changed = target?.let { it.lat != config.lat || it.lng != config.lng } ?: true
            target = config
            screenOn = interactive
            handler = worker
            if (changed) {
                recovery.reset(SystemClock.elapsedRealtime())
                resetObservation()
                val nextState =
                    if (providersAdded) MockRuntimeState.VERIFYING else MockRuntimeState.STARTING
                // 新命令即使仍处于 VERIFYING，也必须让新版本的 UI 收到确认。
                state = nextState
                onState(this, requestVersion, nextState)
            } else {
                state?.let { onState(this, requestVersion, it) }
            }
            // 重建线程时重新绑定监听；只有间隔变化不会注销 provider 或重建监听。
            if (listener != null && listenerLooper !== worker.looper) removeListener()
            worker.removeCallbacks(tick)
            worker.post(tick)
        }
    }

    fun isStalled(nowUptime: Long): Boolean = nowUptime - lastProgressUptime > STALL_MS

    fun reportStall(version: Long) {
        if (isStopped) return
        state = MockRuntimeState.ERROR
        onState(this, version, MockRuntimeState.ERROR)
    }

    /** 取消先立即可见，清理随后串行执行；不在主线程等待 Binder。 */
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        MockInjectionWorker.post { worker ->
            worker.removeCallbacks(tick)
            removeListener()
            if (!MockInjectionWorker.hasOwner() || MockInjectionWorker.owns(this)) {
                providers.removeAll()
                MockInjectionWorker.release(this)
            }
            providersAdded = false
        }
    }

    private val tick =
        object : Runnable {
            override fun run() {
                if (!canContinue() || !MockInjectionWorker.owns(this@MockInjectionEngine)) return
                try {
                    runTick()
                } catch (e: Exception) {
                    Log.w(TAG, "injection tick failed", e)
                    publish(MockRuntimeState.ERROR)
                } finally {
                    lastProgressUptime = SystemClock.uptimeMillis()
                    if (!isStopped) {
                        val interval = target?.intervalMs?.toLong() ?: 100L
                        val delay =
                            if (screenOn) interval else maxOf(interval, SCREEN_OFF_MIN_INTERVAL_MS)
                        handler?.postDelayed(this, delay)
                    }
                }
            }
        }

    @Suppress("ReturnCount")
    private fun runTick() {
        val point = target ?: return
        val now = SystemClock.elapsedRealtime()
        val healthDue = now >= nextHealthAt
        if (healthDue) refreshPlatformState(now)
        if (!canInject()) return
        if (healthDue && providersAdded) {
            if (!checkProviders()) {
                providersAdded = false
                removeListener()
                resetObservation()
            }
        }
        if (!canContinue()) return
        if (!providersAdded) {
            publish(MockRuntimeState.RECOVERING)
            registration.attempt { registerProviders() }
        }
        if (!providersAdded || isStopped) return
        ensureListener(now)
        // 注册成功的这一轮立即注入，GPS/Network/fused 使用同一目标快照与时间。
        val success = injectAll(point)
        if (success) registration.reset()
        if (healthDue && canContinue()) evaluateDelivery(now, success)
    }

    private fun canContinue(): Boolean =
        !isStopped && MockLocationManager.isCurrentRequest(requestVersion)

    private fun checkProviders(): Boolean =
        try {
            providers.checkAndEnable { !canContinue() }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "test provider lost during health check", e)
            false
        }

    private fun refreshPlatformState(now: Long) {
        nextHealthAt = now + HEALTH_INTERVAL_MS
        val wasEnabled = locationEnabled
        val wasAllowed = appOpAllowed
        locationEnabled = MockCheck.isLocationEnabled(context)
        appOpAllowed = MockLocationAccess.isAppOpAllowed(context)
        val locationRestored = locationEnabled && !wasEnabled
        val permissionRestored = appOpAllowed && !wasAllowed
        if (locationRestored || permissionRestored) {
            resetObservation()
            registration.reset()
            recovery.reset(now)
        }
    }

    private fun canInject(): Boolean =
        when {
            !locationEnabled -> {
                registration.reset()
                publish(MockRuntimeState.WAITING_LOCATION)
                false
            }
            !appOpAllowed -> {
                registration.attempt { false }
                publish(MockRuntimeState.ERROR)
                false
            }
            else -> !isStopped
        }

    private fun registerProviders(): Boolean =
        try {
            if (!canContinue()) {
                false
            } else {
                removeListener()
                providersAdded = providers.addAll { !canContinue() }
                if (providersAdded) {
                    // 覆盖面诊断：设备实际存在哪些通道、fused 是否替换成功，一眼可读
                    Log.i(
                        TAG,
                        "mock channels registered: sdk=${Build.VERSION.SDK_INT}, " +
                            "fused=${providers.fusedRegistered}, system=${lm.allProviders}",
                    )
                }
                resetObservation()
                providersAdded
            }
        } catch (e: Exception) {
            Log.w(TAG, "provider registration failed", e)
            false
        }

    /** 订阅全部已注册通道作为投递自检：GPS/Network（及已注册的 fused）上出现
     *  无 mock 标记的真实位置即为该通道泄漏的证据，健康状态据此走恢复阶梯；
     *  静默只算待验证。订阅失败的通道本次观察期内跳过，不拖垮其余通道的观测。 */
    @Suppress("ReturnCount")
    private fun ensureListener(now: Long) {
        if (!canContinue()) return
        val desired = desiredChannels()
        if (listener != null && listenerChannels == desired) return
        if (now < nextListenAt) return
        if (listener != null) removeListener()
        nextListenAt = now + HEALTH_INTERVAL_MS
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            publish(MockRuntimeState.ERROR)
            return
        }
        if (desired.isEmpty()) {
            publish(MockRuntimeState.RECOVERING)
            return
        }
        subscribeChannels(desired)
    }

    private fun desiredChannels(): Set<String> {
        val channels =
            mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        if (providers.fusedRegistered) channels.add(LocationManager.FUSED_PROVIDER)
        return channels.filterNot { it in droppedChannels }.toSet()
    }

    private fun createWatchListener(generation: Long): LocationListener =
        object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (isStopped || generation != listenerGeneration) return
                val channel = location.provider ?: return
                val mock =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        location.isMock
                    } else {
                        @Suppress("DEPRECATION")
                        location.isFromMockProvider
                    }
                val receivedAt = SystemClock.elapsedRealtimeNanos()
                val advanced =
                    delivery.record(channel, mock, location.elapsedRealtimeNanos, receivedAt)
                if (advanced && delivery.isFresh(receivedAt, DELIVERY_STALE_NS)) {
                    recovery.onFreshMock()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(
                provider: String?,
                status: Int,
                extras: Bundle?,
            ) = Unit

            @Deprecated("Deprecated in Java")
            override fun onProviderEnabled(provider: String) = Unit

            @Deprecated("Deprecated in Java")
            override fun onProviderDisabled(provider: String) {
                if (generation == listenerGeneration) nextHealthAt = 0L
            }
        }

    private fun subscribeChannels(channels: Set<String>) {
        val worker = handler ?: return
        val created = createWatchListener(++listenerGeneration)
        var securityDenied = false
        val subscribed =
            channels.filterTo(mutableListOf()) { channel ->
                try {
                    lm.requestLocationUpdates(channel, 0L, 0f, created, worker.looper)
                    true
                } catch (e: SecurityException) {
                    securityDenied = true
                    droppedChannels.add(channel)
                    Log.w(TAG, "watch subscription denied: $channel", e)
                    false
                } catch (e: Exception) {
                    droppedChannels.add(channel)
                    Log.w(TAG, "watch subscription failed: $channel", e)
                    false
                }
            }
        if (subscribed.isEmpty()) {
            publish(if (securityDenied) MockRuntimeState.ERROR else MockRuntimeState.RECOVERING)
            return
        }
        listener = created
        listenerChannels = subscribed.toSet()
        listenerLooper = worker.looper
    }

    private fun removeListener() {
        listenerGeneration++
        val previous = listener
        listener = null
        listenerChannels = emptySet()
        listenerLooper = null
        nextListenAt = 0L
        // 下次订阅重新尝试曾被丢弃的通道
        droppedChannels.clear()
        if (previous != null) {
            try {
                lm.removeUpdates(previous)
            } catch (e: Exception) {
                Log.w(TAG, "verification unsubscribe failed", e)
            }
        }
    }

    private fun injectAll(point: InjectionTarget): Boolean {
        val time = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtimeNanos()
        val network = injectOne(LocationManager.NETWORK_PROVIDER, 50f, point, time, elapsed)
        if (!canContinue()) return false
        val gps = injectOne(LocationManager.GPS_PROVIDER, 1f, point, time, elapsed)
        val fused =
            if (!isStopped && providers.fusedRegistered) {
                injectOne(LocationManager.FUSED_PROVIDER, 1f, point, time, elapsed)
            } else {
                true
            }
        return network && gps && fused
    }

    private fun injectOne(
        provider: String,
        accuracy: Float,
        point: InjectionTarget,
        time: Long,
        elapsed: Long,
    ): Boolean {
        if (!canContinue()) return false
        return try {
            val fix =
                Location(provider).apply {
                    latitude = point.lat
                    longitude = point.lng
                    this.accuracy = accuracy
                    altitude = 55.0
                    speed = 0f
                    bearing = 0f
                    this.time = time
                    elapsedRealtimeNanos = elapsed
                    extras = Bundle().apply { putInt("satellites", 7) }
                }
            lm.setTestProviderLocation(provider, fix)
            true
        } catch (ignore: IllegalArgumentException) {
            if (provider == LocationManager.FUSED_PROVIDER) {
                providers.markFusedMissing()
                // 可选通道异常由下一轮健康检查单独修复，不拆 GPS/Network。
                publish(MockRuntimeState.RECOVERING)
            } else {
                providersAdded = false
            }
            publish(MockRuntimeState.RECOVERING)
            false
        } catch (e: Exception) {
            if (!apiErrorShown) {
                apiErrorShown = true
                Log.w(TAG, "injection failed: provider=$provider", e)
                onMessage(this, requestVersion, R.string.mock_api_error)
            }
            publish(MockRuntimeState.ERROR)
            false
        }
    }

    @Suppress("ReturnCount")
    private fun evaluateDelivery(
        now: Long,
        injectionSucceeded: Boolean,
    ) {
        if (!injectionSucceeded) return
        if (listener == null) {
            publish(MockRuntimeState.RECOVERING)
            return
        }
        if (delivery.isFresh(SystemClock.elapsedRealtimeNanos(), DELIVERY_STALE_NS)) {
            publish(MockRuntimeState.INJECTING)
            return
        }
        val fine =
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        // 模糊权限允许系统大幅节流，静默仅表示待验证；真实位置泄漏（有投递证据）
        // 不享受该豁免，照常走恢复阶梯。
        when (recovery.evaluate(now, fine, delivery.hasRealLeak())) {
            DeliveryRecoveryAction.VERIFY -> publish(MockRuntimeState.VERIFYING)
            DeliveryRecoveryAction.RESUBSCRIBE -> {
                removeListener()
                delivery.reset(SystemClock.elapsedRealtimeNanos())
                publish(MockRuntimeState.RECOVERING)
            }
            DeliveryRecoveryAction.REREGISTER -> {
                providersAdded = false
                removeListener()
                publish(MockRuntimeState.RECOVERING)
            }
            DeliveryRecoveryAction.ERROR -> {
                publish(MockRuntimeState.ERROR)
                if (!ineffectiveShown) {
                    ineffectiveShown = true
                    onMessage(this, requestVersion, R.string.mock_not_effective)
                }
            }
        }
    }

    private fun resetObservation() {
        delivery.reset(SystemClock.elapsedRealtimeNanos())
        recovery.beginObservation(SystemClock.elapsedRealtime())
    }

    private fun publish(value: MockRuntimeState) {
        if (isStopped || state == value) return
        state = value
        onState(this, requestVersion, value)
    }

    private companion object {
        const val TAG = "MockLocation"
        const val HEALTH_INTERVAL_MS = 1_000L
        const val SCREEN_OFF_MIN_INTERVAL_MS = 1_000L
        const val DELIVERY_STALE_NS = 10_000_000_000L
        const val STALL_MS = 10_000L
    }
}
