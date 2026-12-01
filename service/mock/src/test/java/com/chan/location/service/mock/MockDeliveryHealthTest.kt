package com.chan.location.service.mock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MockDeliveryHealthTest {
    private val health = MockDeliveryHealth().apply { reset(1_000L) }

    @Test
    fun historicalCallbackDoesNotValidateNewSession() {
        assertFalse(health.record(true, 999L, 2_000L))
        assertFalse(health.isFresh(2_000L, 10_000L))
    }

    @Test
    fun repeatedCachedMockDoesNotExtendFreshness() {
        assertTrue(health.record(true, 1_100L, 1_200L))
        assertTrue(health.isFresh(1_500L, 500L))
        assertFalse(health.record(true, 1_100L, 2_000L))
        assertFalse(health.isFresh(2_000L, 500L))
    }

    @Test
    fun newTargetInvalidatesPreviousMockEvidence() {
        assertTrue(health.record(true, 1_100L, 1_200L))
        health.reset(2_000L)
        assertFalse(health.isFresh(2_100L, 10_000L))
        assertFalse(health.record(true, 1_900L, 2_100L))
        assertTrue(health.record(true, 2_100L, 2_200L))
    }

    @Test
    fun newerRealFixInvalidatesMockEvidence() {
        assertTrue(health.record(true, 1_100L, 1_200L))
        assertFalse(health.record(false, 1_300L, 1_400L))
        assertFalse(health.isFresh(1_500L, 10_000L))
    }

    @Test
    fun outOfOrderRealFixDoesNotInvalidateNewerMock() {
        assertTrue(health.record(true, 1_500L, 1_600L))
        assertFalse(health.record(false, 1_400L, 1_700L))
        assertTrue(health.isFresh(1_800L, 500L))
    }

    @Test
    fun futureTimestampCannotValidateInjection() {
        assertFalse(health.record(true, 2_000L, 1_500L))
        assertFalse(health.isFresh(1_500L, 10_000L))
    }

    @Test
    fun advancingFreshMockRestoresHealthAfterRealFix() {
        health.record(false, 1_100L, 1_200L)
        assertTrue(health.record(true, 1_300L, 1_400L))
        assertTrue(health.isFresh(1_500L, 500L))
    }
}
