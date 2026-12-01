package com.chan.location.service.mock

/** 使用位置生成的单调时钟，旧缓存和旧目标的回调不延长健康期限。 */
internal class MockDeliveryHealth {
    private var boundaryNanos = 0L
    private var lastMockFixNanos: Long? = null
    private var lastFixNanos: Long? = null

    fun reset(boundaryNanos: Long) {
        this.boundaryNanos = boundaryNanos
        lastMockFixNanos = null
        lastFixNanos = null
    }

    @Suppress("ReturnCount")
    fun record(
        isMock: Boolean,
        fixNanos: Long,
        receivedNanos: Long,
    ): Boolean {
        if (fixNanos < boundaryNanos || fixNanos > receivedNanos) return false
        if (fixNanos <= (lastFixNanos ?: Long.MIN_VALUE)) return false
        lastFixNanos = fixNanos
        if (!isMock) {
            lastMockFixNanos = null
            return false
        }
        lastMockFixNanos = fixNanos
        return true
    }

    fun isFresh(
        nowNanos: Long,
        maxAgeNanos: Long,
    ): Boolean {
        val fix = lastMockFixNanos ?: return false
        return nowNanos - fix in 0L..maxAgeNanos
    }
}
