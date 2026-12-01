package com.chan.location.service.mock

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.chan.location.core.data.model.SelectedPoint
import java.util.Locale

/** 前台服务承载通知与生命周期；定位操作全部交给进程内共享的注入线程。 */
class MockLocationService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var target: InjectionTarget? = null

    @Volatile
    private var engine: MockInjectionEngine? = null
    private var screenOn = true
    private var destroyed = false
    private var latestStartId = 0
    private var requestVersion = -1L
    private var notificationState: MockRuntimeState? = null

    private val screenStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                screenOn = intent.action == Intent.ACTION_SCREEN_ON
                target?.let { engine?.configure(it, screenOn, requestVersion) }
            }
        }

    private val watchdog =
        object : Runnable {
            override fun run() {
                if (destroyed) return
                val current = engine
                if (current != null && !current.isStopped) {
                    if (!MockInjectionWorker.isAlive()) {
                        target?.let { current.configure(it, screenOn, requestVersion) }
                    } else if (current.isStalled(SystemClock.uptimeMillis())) {
                        // 只报告停滞，不另开线程与尚未返回的 Binder 调用争抢 provider。
                        current.reportStall(requestVersion)
                    }
                }
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeService = this
        isAlive = true
        screenOn = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ServiceNotifications.createChannel(
            this,
            CHANNEL_ID,
            R.string.mock_notification_channel,
            NotificationManager.IMPORTANCE_LOW,
        )
        mainHandler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
    }

    @Suppress("ReturnCount")
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val version = intent?.getLongExtra(EXTRA_REQUEST_VERSION, -1L) ?: -1L
        if (!MockLocationManager.isCurrentRequest(version)) {
            if (engine == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        latestStartId = startId
        requestVersion = version
        updateTarget(intent)
        val point = target
        if (point == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val current =
            engine?.takeUnless { it.isStopped } ?: newEngine(version).also {
                engine = it
                notificationState = MockRuntimeState.STARTING
            }
        MockLocationManager.attachService(current, version)
        if (startForegroundSafely(current)) {
            isAlive = true
            current.configure(point, screenOn, requestVersion)
        } else {
            current.stop()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun updateTarget(intent: Intent?) {
        intent?.let {
            target =
                if (it.getBooleanExtra(EXTRA_HAS_TARGET, target != null)) {
                    InjectionTarget(
                        it.getDoubleExtra(EXTRA_LAT, target?.lat ?: 0.0),
                        it.getDoubleExtra(EXTRA_LNG, target?.lng ?: 0.0),
                        it
                            .getIntExtra(EXTRA_INTERVAL, target?.intervalMs ?: DEFAULT_INTERVAL_MS)
                            .coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS),
                    )
                } else {
                    null
                }
        }
    }

    private fun newEngine(version: Long): MockInjectionEngine {
        val created =
            MockInjectionEngine(
                applicationContext,
                onState = { owner, eventVersion, state ->
                    mainHandler.post {
                        if (MockLocationManager.isCurrentRequest(eventVersion)) {
                            publishState(owner, state)
                        }
                    }
                },
                onMessage = { owner, eventVersion, message ->
                    mainHandler.post {
                        if (acceptEvent(owner, eventVersion)) {
                            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onFatal = { owner, eventVersion ->
                    mainHandler.post {
                        if (acceptEvent(owner, eventVersion)) {
                            MockLocationManager.onMockProvidersFailed(owner)
                            owner.stop()
                            stopSelf(latestStartId)
                        }
                    }
                },
            )
        MockLocationManager.attachService(created, version)
        return created
    }

    private fun acceptEvent(
        owner: MockInjectionEngine,
        version: Long,
    ): Boolean =
        !destroyed &&
            engine === owner &&
            !owner.isStopped &&
            MockLocationManager.isCurrentRequest(version)

    private fun publishState(
        owner: MockInjectionEngine,
        state: MockRuntimeState,
    ) {
        if (destroyed || engine !== owner || owner.isStopped) return
        MockLocationManager.updateRuntimeState(owner, state)
        if (notificationState == state) return
        notificationState = state
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification())
        } catch (ignore: SecurityException) {
            // 未授予通知权限时仍可运行前台服务。
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun startForegroundSafely(owner: MockInjectionEngine): Boolean =
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            MockLocationManager.onMockProvidersFailed(owner)
            Toast.makeText(this, R.string.mock_start_failed, Toast.LENGTH_LONG).show()
            false
        }

    private fun buildNotification(): Notification {
        val waiting = notificationState == MockRuntimeState.WAITING_LOCATION
        val point = target
        val content =
            when {
                waiting -> getString(R.string.mock_waiting_location)
                notificationState == MockRuntimeState.ERROR -> "注入异常，请打开应用检查"
                notificationState == MockRuntimeState.RECOVERING -> "正在恢复模拟位置"
                notificationState == MockRuntimeState.STARTING -> "正在启动模拟位置"
                notificationState == MockRuntimeState.VERIFYING -> "正在注入，等待本机投递验证"
                point != null -> String.format(Locale.US, "%.6f, %.6f", point.lat, point.lng)
                else -> "正在启动模拟位置"
            }
        return ServiceNotifications.build(
            this,
            CHANNEL_ID,
            if (waiting) {
                R.string.mock_notification_waiting_title
            } else {
                R.string.mock_notification_title
            },
            content,
        )
    }

    private fun stopInjection() {
        engine?.let {
            it.stop()
            MockLocationManager.detachService(it)
        }
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacks(watchdog)
        unregisterReceiver(screenStateReceiver)
        stopInjection()
        if (activeService === this) {
            activeService = null
            isAlive = false
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MockLocation"
        private const val EXTRA_LAT = "extra_lat"
        private const val EXTRA_LNG = "extra_lng"
        private const val EXTRA_INTERVAL = "extra_interval"
        private const val EXTRA_HAS_TARGET = "extra_has_target"
        private const val EXTRA_REQUEST_VERSION = "extra_request_version"
        private const val MIN_INTERVAL_MS = 10
        private const val MAX_INTERVAL_MS = 100
        private const val DEFAULT_INTERVAL_MS = 100
        private const val CHANNEL_ID = "mock_location"
        private const val NOTIFICATION_ID = 1
        private const val WATCHDOG_INTERVAL_MS = 2_000L

        @Volatile
        private var activeService: MockLocationService? = null

        @Volatile
        var isAlive = false
            private set

        /** 立即取消当前会话；定位清理排入共享线程，旧清理不能删除新会话的 provider。 */
        internal fun stopInjectionAndCleanup(context: Context) {
            activeService?.stopInjection()
            val appContext = context.applicationContext
            MockInjectionWorker.post { _ ->
                if (!MockInjectionWorker.hasOwner()) {
                    val lm =
                        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    TestProviders(lm).removeAll()
                }
            }
        }

        fun intent(
            context: Context,
            point: SelectedPoint?,
            intervalMs: Int,
            requestVersion: Long,
        ): Intent =
            Intent(context, MockLocationService::class.java)
                .putExtra(EXTRA_HAS_TARGET, point != null)
                .putExtra(EXTRA_LAT, point?.wgsLat ?: 0.0)
                .putExtra(EXTRA_LNG, point?.wgsLng ?: 0.0)
                .putExtra(EXTRA_INTERVAL, intervalMs)
                .putExtra(EXTRA_REQUEST_VERSION, requestVersion)
    }
}
