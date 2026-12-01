package com.chan.location.core.common

import android.app.AppOpsManager
import android.content.Context
import android.location.LocationManager
import android.location.provider.ProviderProperties
import android.os.Build

/** 检测本应用的模拟定位授权，并用独立 provider 验证注册能力。 */
object MockLocationAccess {
    private const val PROBE_PROVIDER = "com.chan.location.permission_probe"

    /**
     * 只查询本应用的 AppOps 状态，不创建 provider，也不读取位置。
     * 这是授权状态快照，不能代替注册验证或证明位置已送达客户端。
     */
    @Suppress("DEPRECATION", "TooGenericExceptionCaught")
    fun isAppOpAllowed(context: Context): Boolean =
        try {
            val appOps =
                context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            // checkOpNoThrow 兼容 minSdk 26；仅 MODE_ALLOWED 通过，拒绝或查询失败均不放行。
            appOps != null &&
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_MOCK_LOCATION,
                    context.applicationInfo.uid,
                    context.packageName,
                ) == AppOpsManager.MODE_ALLOWED
        } catch (ignore: Exception) {
            false
        }

    /**
     * MODE_IGNORED 下 addTestProvider 可能静默返回，因此同时核验 AppOps 与 probe 是否存在。
     * 清理探测痕迹的调用单独兜底，其失败不影响已经得到的判定。
     */
    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    fun isGranted(context: Context): Boolean {
        if (!isAppOpAllowed(context)) return false
        val lm =
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        try {
            addProbeProvider(lm)
            // provider 列表读取不依赖系统位置开关；再次检查授权可发现探测期间的撤销。
            return lm.allProviders.contains(PROBE_PROVIDER) && isAppOpAllowed(context)
        } catch (ignore: SecurityException) {
            return false
        } catch (ignore: Exception) {
            // 个别厂商 ROM 的其它异常：按未授权处理
            return false
        } finally {
            // 两个清理调用必须各自兜底：setTestProviderEnabled 在系统位置关闭的
            // ROM 上会抛异常，合并一个 try 会跳过 removeTestProvider，残留的
            // 探测 provider；使用独立名称，不干扰运行中的 GPS/Network
            try {
                lm.setTestProviderEnabled(PROBE_PROVIDER, false)
            } catch (ignore: Exception) {
            }
            try {
                lm.removeTestProvider(PROBE_PROVIDER)
            } catch (ignore: Exception) {
            }
        }
    }

    private fun addProbeProvider(lm: LocationManager) {
        // 废弃的 10 参重载 + 常量（Gogogo 同款，含 API 31+）：Builder 新重载在部分 ROM 行为不一致
        @Suppress("DEPRECATION")
        lm.addTestProvider(
            PROBE_PROVIDER,
            false,
            true,
            false,
            false,
            true,
            true,
            true,
            powerHigh(),
            accuracyFine(),
        )
    }

    @Suppress("DEPRECATION")
    private fun powerHigh(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ProviderProperties.POWER_USAGE_HIGH
        } else {
            // minSdk 26：26–30 只有 Criteria 常量
            android.location.Criteria.POWER_HIGH
        }

    @Suppress("DEPRECATION")
    private fun accuracyFine(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ProviderProperties.ACCURACY_FINE
        } else {
            android.location.Criteria.ACCURACY_FINE
        }
}
