package com.chan.location.service.mock

/** 按通道跟踪模拟投递健康：使用位置生成的单调时钟，旧缓存和旧目标的回调
 *  不延长健康期限。任一被观测通道收到真实位置（mock 标记为假）即污染本期
 *  观察——替身仍在时系统不应再投递真身，出现即说明该通道泄漏（"虚拟位置
 *  上报了但真实位置未移除"的证据）；通道静默只算待验证（ROM 可能对订阅端
 *  节流），不算失败。同一注入时刻多通道共享 elapsed 戳，因此单调防线分通道。 */
internal class MockDeliveryHealth {
    private var boundaryNanos = 0L
    private val channels = mutableMapOf<String, ChannelHealth>()

    private class ChannelHealth {
        var lastFixNanos = Long.MIN_VALUE
        var lastMockFixNanos: Long? = null
        var poisoned = false
    }

    fun reset(boundaryNanos: Long) {
        this.boundaryNanos = boundaryNanos
        channels.clear()
    }

    /** 返回 true 表示该次回调带来了新的模拟投递 */
    @Suppress("ReturnCount")
    fun record(
        channel: String,
        isMock: Boolean,
        fixNanos: Long,
        receivedNanos: Long,
    ): Boolean {
        if (fixNanos < boundaryNanos || fixNanos > receivedNanos) return false
        val health = channels.getOrPut(channel) { ChannelHealth() }
        if (fixNanos <= health.lastFixNanos) return false
        health.lastFixNanos = fixNanos
        if (!isMock) {
            health.poisoned = true
            return false
        }
        // 同通道重新恢复模拟投递时解除污染（瞬时闪回自愈，持续泄漏仍会被抓住）
        health.poisoned = false
        health.lastMockFixNanos = fixNanos
        return true
    }

    /** 任一被观测通道出现过真实位置且尚未被模拟投递接续 */
    fun hasRealLeak(): Boolean = channels.values.any { it.poisoned }

    /** 任一通道存在新鲜模拟投递，且没有任何通道处于污染状态 */
    @Suppress("ReturnCount")
    fun isFresh(
        nowNanos: Long,
        maxAgeNanos: Long,
    ): Boolean {
        if (hasRealLeak()) return false
        val newest = channels.values.mapNotNull { it.lastMockFixNanos }.maxOrNull() ?: return false
        return nowNanos - newest in 0L..maxAgeNanos
    }
}
