package com.chan.location.service.mock

import android.annotation.SuppressLint
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build
import android.util.Log

/** GPS/Network + 可选 fused 的 TestProvider 注册/注销：API 31+ 用 ProviderProperties
 *  常量，26–30 用 Criteria；internal 供 MockLocationManager 启动时兜底清理进程残留 */
@SuppressLint("NewApi") // sdkInt 默认取真实系统版本；构造参数仅供单元测试覆盖版本分支。
internal class TestProviders(
    private val lm: LocationManager,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    private companion object {
        private const val TAG = "MockLocation"
    }

    /** fused provider 是否注册且启用成功（可选；失败后的清理异常仍须向上传递） */
    var fusedRegistered = false
        private set

    private var fusedRepairPending = false

    /** 注入 API 已证实替身丢失；系统仍有同名真实 provider，不能据此跳过修复。 */
    fun markFusedMissing() {
        fusedRegistered = false
        fusedRepairPending = true
    }

    /** 注销残留 provider；未注册/未授权，以及系统位置关闭时部分 ROM 抛出的
     *  异常类型不一，逐个 provider 独立吞掉——任一失败不能中断另一个的清理 */
    @Suppress("TooGenericExceptionCaught")
    fun removeAll() {
        fusedRegistered = false
        fusedRepairPending = false
        for (provider in arrayOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.FUSED_PROVIDER,
        )) {
            try {
                lm.removeTestProvider(provider)
            } catch (ignore: Exception) {
            }
        }
    }

    @Suppress("ReturnCount") // 每个远端步骤之间的早退都是停止屏障。
    fun addAll(cancelled: () -> Boolean = { false }): Boolean {
        if (cancelled()) return false
        removeAll()
        var registrationComplete = false
        try {
            if (cancelled()) return false
            addGps()
            if (cancelled()) return false
            addNetwork()
            // 启用是尽力而为：回读仍报禁用不作为注册失败（华为等 ROM 在系统位置
            // 开启时也持久误报，1.2.9 硬失败曾致注册永不成功）；真正是否投递由
            // 注入线程的落地守卫（mock 标记）裁决并触发翻转/重注册。
            enableAndVerify(LocationManager.GPS_PROVIDER, cancelled)
            if (cancelled()) return false
            enableAndVerify(LocationManager.NETWORK_PROVIDER, cancelled)
            tryRegisterFused(cancelled)
            if (cancelled()) return false
            registrationComplete = true
            return true
        } finally {
            // 注册未全部完成时回滚，避免 GPS 成功、Network 失败留下替身。
            if (!registrationComplete) removeAll()
        }
    }

    /** 低频健康检查：缺少必要 provider 时返回 false，禁用时只执行启用，不做翻转。
     *  调用方须确认系统位置开启；查询异常向上传递。回读误报仅告警（见
     *  enableAndVerify）——是否真正投递由落地守卫裁决，不在此误报恢复失败。
     *  provider 名称存在不代表仍是替身，注入抛 IllegalArgumentException 时仍需重注册。 */
    @Suppress("ReturnCount")
    fun checkAndEnable(cancelled: () -> Boolean = { false }): Boolean {
        if (cancelled()) return false
        val required = arrayOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val available = lm.allProviders
        if (required.any { it !in available }) return false
        for (provider in required) {
            if (cancelled()) return false
            val enabled = lm.isProviderEnabled(provider)
            if (!enabled) enableAndVerify(provider, cancelled)
        }
        checkFused(available, cancelled)
        if (cancelled()) return false
        return true
    }

    /** 启用并回读校验。启用调用抛出的异常（SecurityException 等）向上传递——
     *  授权类硬失败，由重试/放弃语义处理。**回读仍报禁用一律仅告警**：华为 ROM
     *  实测系统位置开启时对已启用的替身也持久误报 false（GPS/Network/fused 皆然，
     *  1.2.9 曾据此硬失败致注册永不成功，且把 fused 替身当失败拆掉、真实通道
     *  就此恢复），真伪一律交由注入线程的落地守卫（mock 标记）裁决。 */
    @Suppress("TooGenericExceptionCaught")
    private fun enableAndVerify(
        provider: String,
        cancelled: () -> Boolean,
    ) {
        if (cancelled()) return
        lm.setTestProviderEnabled(provider, true)
        val enabled =
            try {
                lm.isProviderEnabled(provider)
            } catch (e: Exception) {
                Log.w(TAG, "query $provider enabled state failed", e)
                false
            }
        if (!enabled) {
            Log.w(TAG, "$provider remains disabled after enable; delivery guard will verify")
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun checkFused(
        available: List<String>,
        cancelled: () -> Boolean,
    ) {
        if ((!fusedRegistered && !fusedRepairPending) || cancelled()) return
        var retryRegistration = fusedRepairPending || LocationManager.FUSED_PROVIDER !in available
        if (!retryRegistration) {
            try {
                if (!lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                    enableAndVerify(LocationManager.FUSED_PROVIDER, cancelled)
                }
            } catch (ignore: IllegalArgumentException) {
                retryRegistration = true
            } catch (ignore: Exception) {
                fusedRegistered = false
                removeFusedReplacement()
                return
            }
        }
        if (retryRegistration) {
            markFusedMissing()
            removeFusedReplacement()
            tryRegisterFused(cancelled)
        }
    }

    private fun removeFusedReplacement() {
        try {
            lm.removeTestProvider(LocationManager.FUSED_PROVIDER)
        } catch (ignore: IllegalArgumentException) {
            // 替身已经不存在；真实同名 provider 不受 removeTestProvider 影响。
        }
    }

    /** 废弃的 10 参重载 + 常量（Gogogo 同款，含 API 31+）：Builder 新重载在部分 ROM 行为不一致 */
    @Suppress("DEPRECATION")
    private fun addGps() {
        val modern = sdkInt >= Build.VERSION_CODES.S
        lm.addTestProvider(
            LocationManager.GPS_PROVIDER,
            false,
            true,
            false,
            false,
            true,
            true,
            true,
            if (modern) {
                ProviderProperties.POWER_USAGE_HIGH
            } else {
                android.location.Criteria.POWER_HIGH
            },
            if (modern) {
                ProviderProperties.ACCURACY_FINE
            } else {
                android.location.Criteria.ACCURACY_FINE
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun addNetwork() {
        val modern = sdkInt >= Build.VERSION_CODES.S
        lm.addTestProvider(
            LocationManager.NETWORK_PROVIDER,
            true,
            false,
            true,
            true,
            true,
            true,
            true,
            if (modern) {
                ProviderProperties.POWER_USAGE_LOW
            } else {
                android.location.Criteria.POWER_LOW
            },
            if (modern) {
                ProviderProperties.ACCURACY_COARSE
            } else {
                android.location.Criteria.ACCURACY_COARSE
            },
        )
    }

    /** 仅替换系统已有的 fused provider，不为缺少此通道的设备新建 provider。
     *  26–30 的 GMS/HMS 设备同样以同名 provider 提供 fused，与 GPS/Network 一样
     *  走废弃 10 参重载注册（Builder 新重载在部分 ROM 行为不一致）。注册成败
     *  以调用是否抛异常为准（回读误报不算，见 enableAndVerify）；失败时单独
     *  移除替身、恢复原 provider，不影响已注册的 GPS/Network；清理失败向上传递
     *  并触发全量回滚，不能遗留禁用的 fused 替身。 */
    @Suppress("DEPRECATION", "TooGenericExceptionCaught")
    private fun tryRegisterFused(cancelled: () -> Boolean) {
        if (cancelled()) return
        val available =
            try {
                LocationManager.FUSED_PROVIDER in lm.allProviders
            } catch (ignore: Exception) {
                null
            }
        if (available == false) fusedRepairPending = false
        if (available != true || cancelled()) return
        try {
            addFused()
            enableAndVerify(LocationManager.FUSED_PROVIDER, cancelled)
            fusedRegistered = true
            fusedRepairPending = false
        } catch (ignore: Exception) {
            // 可选通道失败不影响必要 provider；但清理失败必须让调用方知道。
        } finally {
            if (!fusedRegistered) removeFusedReplacement()
        }
    }

    /** fused 同样走废弃 10 参重载（Builder 新重载在部分 ROM 行为不一致） */
    @Suppress("DEPRECATION")
    private fun addFused() {
        val modern = sdkInt >= Build.VERSION_CODES.S
        lm.addTestProvider(
            LocationManager.FUSED_PROVIDER,
            true,
            true,
            false,
            false,
            true,
            true,
            true,
            if (modern) {
                ProviderProperties.POWER_USAGE_LOW
            } else {
                android.location.Criteria.POWER_LOW
            },
            if (modern) {
                ProviderProperties.ACCURACY_FINE
            } else {
                android.location.Criteria.ACCURACY_FINE
            },
        )
    }
}
