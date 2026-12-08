package com.chan.location.service.mock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MockDeliveryHealthTest {
    private val health = MockDeliveryHealth().apply { reset(1_000L) }

    @Test
    fun historicalCallbackDoesNotValidateNewSession() {
        assertFalse(health.record("gps", true, 999L, 2_000L))
        assertFalse(health.isFresh(2_000L, 10_000L))
    }

    @Test
    fun repeatedCachedMockDoesNotExtendFreshness() {
        assertTrue(health.record("gps", true, 1_100L, 1_200L))
        assertTrue(health.isFresh(1_500L, 500L))
        assertFalse(health.record("gps", true, 1_100L, 2_000L))
        assertFalse(health.isFresh(2_000L, 500L))
    }

    @Test
    fun newTargetInvalidatesPreviousMockEvidence() {
        assertTrue(health.record("gps", true, 1_100L, 1_200L))
        health.reset(2_000L)
        assertFalse(health.isFresh(2_100L, 10_000L))
        assertFalse(health.record("gps", true, 1_900L, 2_100L))
        assertTrue(health.record("gps", true, 2_100L, 2_200L))
    }

    @Test
    fun newerRealFixInvalidatesMockEvidence() {
        assertTrue(health.record("gps", true, 1_100L, 1_200L))
        assertFalse(health.record("gps", false, 1_300L, 1_400L))
        assertFalse(health.isFresh(1_500L, 10_000L))
    }

    @Test
    fun outOfOrderRealFixDoesNotInvalidateNewerMock() {
        assertTrue(health.record("gps", true, 1_500L, 1_600L))
        assertFalse(health.record("gps", false, 1_400L, 1_700L))
        assertTrue(health.isFresh(1_800L, 500L))
    }

    @Test
    fun futureTimestampCannotValidateInjection() {
        assertFalse(health.record("gps", true, 2_000L, 1_500L))
        assertFalse(health.isFresh(1_500L, 10_000L))
    }

    @Test
    fun advancingFreshMockRestoresHealthAfterRealFix() {
        health.record("gps", false, 1_100L, 1_200L)
        assertTrue(health.record("gps", true, 1_300L, 1_400L))
        assertTrue(health.isFresh(1_500L, 500L))
    }

    @Test
    fun realFixBeforeBoundaryNeitherValidatesNorPoisons() {
        // 重注册瞬间的真实位置早于观察边界：不算泄漏证据
        assertFalse(health.record("network", false, 999L, 1_000L))
        assertFalse(health.hasRealLeak())
    }

    @Test
    fun sameTickFixesOnDifferentChannelsBothCount() {
        // 同一注入时刻 GPS 与 Network 共享 elapsed 戳：单调防线分通道，不能互相顶掉
        assertTrue(health.record("gps", true, 2_000L, 2_100L))
        assertTrue(health.record("network", true, 2_000L, 2_200L))
        assertTrue(health.isFresh(6_000L, 10_000L))
    }

    @Test
    fun realFixOnAnyWatchedChannelPoisonsHealth() {
        health.record("gps", true, 2_000L, 2_100L)
        // 被替换通道上出现真实位置 = 泄漏证据，即使另一通道投递正常
        assertFalse(health.record("network", false, 2_500L, 2_600L))
        assertTrue(health.hasRealLeak())
        assertFalse(health.isFresh(3_000L, 10_000L))
    }

    @Test
    fun freshFixOnOneChannelCoversSilentChannel() {
        // 通道静默只算待验证（ROM 可能节流订阅端），任一通道新鲜即健康
        assertTrue(health.record("gps", true, 2_000L, 2_100L))
        assertTrue(health.record("network", true, 2_000L, 2_100L))
        assertTrue(health.isFresh(8_000L, 10_000L))
        assertFalse(health.isFresh(12_500L, 10_000L))
    }
}
