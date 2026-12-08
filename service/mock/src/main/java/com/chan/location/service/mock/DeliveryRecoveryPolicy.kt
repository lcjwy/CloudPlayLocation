package com.chan.location.service.mock

internal enum class DeliveryRecoveryAction {
    VERIFY,
    RESUBSCRIBE,
    REREGISTER,
    ERROR,
}

/** 仅在没有新鲜模拟投递时使用；恢复观察与重试预算独立，避免重注册刷新预算。 */
internal class DeliveryRecoveryPolicy(
    private val observationMs: Long = 10_000L,
    private val maxRecoveries: Int = 3,
) {
    private var observationStartedAt = 0L
    private var lastRecoveryAt: Long? = null
    private var recoveries = 0
    private var exhausted = false

    init {
        require(observationMs >= 0L)
        require(maxRecoveries >= 0)
    }

    fun reset(nowMs: Long) {
        beginObservation(nowMs)
        onFreshMock()
    }

    fun beginObservation(nowMs: Long) {
        observationStartedAt = nowMs
    }

    fun onFreshMock() {
        lastRecoveryAt = null
        recoveries = 0
        exhausted = false
    }

    // 按权限、真实泄漏、耗尽、观察期和冷却依次短路，避免在等待阶段消耗恢复预算。
    @Suppress("ReturnCount")
    fun evaluate(
        nowMs: Long,
        precise: Boolean,
        realLeak: Boolean,
    ): DeliveryRecoveryAction {
        // 模糊权限允许系统大幅节流，静默不能作为重订阅/重注册的依据，也不消耗
        // 恢复预算；真实位置泄漏有投递证据、与节流无关，不受该豁免。
        if (!precise && !realLeak) return DeliveryRecoveryAction.VERIFY
        if (exhausted) return DeliveryRecoveryAction.ERROR
        if (nowMs - observationStartedAt < observationMs) return DeliveryRecoveryAction.VERIFY
        val previousRecovery = lastRecoveryAt
        if (previousRecovery != null && nowMs - previousRecovery < observationMs) {
            return DeliveryRecoveryAction.VERIFY
        }
        if (recoveries >= maxRecoveries) {
            exhausted = true
            return DeliveryRecoveryAction.ERROR
        }
        lastRecoveryAt = nowMs
        recoveries++
        return if (recoveries == 1) {
            DeliveryRecoveryAction.RESUBSCRIBE
        } else {
            DeliveryRecoveryAction.REREGISTER
        }
    }
}
