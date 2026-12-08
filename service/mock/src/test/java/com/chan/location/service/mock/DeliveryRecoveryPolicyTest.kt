package com.chan.location.service.mock

import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveryRecoveryPolicyTest {
    private val policy = DeliveryRecoveryPolicy().apply { reset(0L) }

    @Test
    fun coarseLocationNeverRecoversOrConsumesBudget() {
        for (now in listOf(0L, 10_000L, 100_000L, 1_000_000L)) {
            assertEquals(
                DeliveryRecoveryAction.VERIFY,
                policy.evaluate(now, precise = false, realLeak = false),
            )
        }
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(1_000_001L, precise = true, realLeak = false),
        )
    }

    @Test
    fun realLeakEscalatesEvenUnderCoarsePermission() {
        // 真实位置泄漏有投递证据、与节流无关，不受模糊权限豁免
        val leaking = DeliveryRecoveryPolicy(observationMs = 10_000L)
        leaking.beginObservation(0)
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            leaking.evaluate(20_000L, precise = false, realLeak = true),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            leaking.evaluate(40_000L, precise = false, realLeak = true),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            leaking.evaluate(60_000L, precise = false, realLeak = true),
        )
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            leaking.evaluate(80_000L, precise = false, realLeak = true),
        )
    }

    @Test
    fun preciseLocationWaitsForFullObservationWindow() {
        policy.reset(1_000L)
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(1_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(10_999L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(11_000L, precise = true, realLeak = false),
        )
    }

    @Test
    fun recoveryResubscribesBeforeTwoReregistrationsWithCooldowns() {
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(10_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(19_999L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(20_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(29_999L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(30_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(39_999L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(40_000L, precise = true, realLeak = false),
        )
    }

    @Test
    fun newRegistrationObservationDoesNotRestoreRecoveryBudget() {
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(10_000L, precise = true, realLeak = false),
        )
        policy.beginObservation(10_000L)
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(20_000L, precise = true, realLeak = false),
        )
        policy.beginObservation(20_001L)
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(30_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(30_001L, precise = true, realLeak = false),
        )
        policy.beginObservation(30_001L)
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(40_001L, precise = true, realLeak = false),
        )
    }

    @Test
    fun exhaustionStaysErrorAcrossTicksAndNewObservations() {
        exhaustRecoveryBudget()
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(40_001L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(45_000L, precise = true, realLeak = false),
        )
        policy.beginObservation(60_000L)
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(60_001L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(60_002L, precise = false, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(60_003L, precise = true, realLeak = false),
        )
    }

    @Test
    fun freshMockRestoresFullRecoveryBudgetAfterExhaustion() {
        exhaustRecoveryBudget()
        policy.onFreshMock()
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(50_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(60_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(70_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(80_000L, precise = true, realLeak = false),
        )
    }

    @Test
    fun newTargetResetRestoresBudgetAndStartsNewObservationWindow() {
        exhaustRecoveryBudget()
        policy.reset(50_000L)
        assertEquals(
            DeliveryRecoveryAction.VERIFY,
            policy.evaluate(59_999L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(60_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(70_000L, precise = true, realLeak = false),
        )
        assertEquals(
            DeliveryRecoveryAction.REREGISTER,
            policy.evaluate(80_000L, precise = true, realLeak = false),
        )
    }

    private fun exhaustRecoveryBudget() {
        policy.evaluate(10_000L, precise = true, realLeak = false)
        policy.evaluate(20_000L, precise = true, realLeak = false)
        policy.evaluate(30_000L, precise = true, realLeak = false)
        assertEquals(
            DeliveryRecoveryAction.ERROR,
            policy.evaluate(40_000L, precise = true, realLeak = false),
        )
    }
}
