package com.chan.location.service.mock

import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveryRecoveryPolicyTest {
    private val policy = DeliveryRecoveryPolicy().apply { reset(0L) }

    @Test
    fun coarseLocationNeverRecoversOrConsumesBudget() {
        for (now in listOf(0L, 10_000L, 100_000L, 1_000_000L)) {
            assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(now, precise = false))
        }
        assertEquals(
            DeliveryRecoveryAction.RESUBSCRIBE,
            policy.evaluate(1_000_001L, precise = true),
        )
    }

    @Test
    fun preciseLocationWaitsForFullObservationWindow() {
        policy.reset(1_000L)
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(1_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(10_999L, precise = true))
        assertEquals(DeliveryRecoveryAction.RESUBSCRIBE, policy.evaluate(11_000L, precise = true))
    }

    @Test
    fun recoveryResubscribesBeforeTwoReregistrationsWithCooldowns() {
        assertEquals(DeliveryRecoveryAction.RESUBSCRIBE, policy.evaluate(10_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(19_999L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(20_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(29_999L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(30_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(39_999L, precise = true))
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(40_000L, precise = true))
    }

    @Test
    fun newRegistrationObservationDoesNotRestoreRecoveryBudget() {
        assertEquals(DeliveryRecoveryAction.RESUBSCRIBE, policy.evaluate(10_000L, precise = true))
        policy.beginObservation(10_000L)
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(20_000L, precise = true))
        policy.beginObservation(20_001L)
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(30_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(30_001L, precise = true))
        policy.beginObservation(30_001L)
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(40_001L, precise = true))
    }

    @Test
    fun exhaustionStaysErrorAcrossTicksAndNewObservations() {
        exhaustRecoveryBudget()
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(40_001L, precise = true))
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(45_000L, precise = true))
        policy.beginObservation(60_000L)
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(60_001L, precise = true))
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(60_002L, precise = false))
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(60_003L, precise = true))
    }

    @Test
    fun freshMockRestoresFullRecoveryBudgetAfterExhaustion() {
        exhaustRecoveryBudget()
        policy.onFreshMock()
        assertEquals(DeliveryRecoveryAction.RESUBSCRIBE, policy.evaluate(50_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(60_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(70_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(80_000L, precise = true))
    }

    @Test
    fun newTargetResetRestoresBudgetAndStartsNewObservationWindow() {
        exhaustRecoveryBudget()
        policy.reset(50_000L)
        assertEquals(DeliveryRecoveryAction.VERIFY, policy.evaluate(59_999L, precise = true))
        assertEquals(DeliveryRecoveryAction.RESUBSCRIBE, policy.evaluate(60_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(70_000L, precise = true))
        assertEquals(DeliveryRecoveryAction.REREGISTER, policy.evaluate(80_000L, precise = true))
    }

    private fun exhaustRecoveryBudget() {
        policy.evaluate(10_000L, precise = true)
        policy.evaluate(20_000L, precise = true)
        policy.evaluate(30_000L, precise = true)
        assertEquals(DeliveryRecoveryAction.ERROR, policy.evaluate(40_000L, precise = true))
    }
}
