package com.chan.location.service.mock

import android.location.LocationManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doNothing
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@Suppress("DEPRECATION")
class TestProvidersTest {
    @Test
    fun partialRegistrationFailureRollsBackBothProviders() {
        val manager = enabledManager()
        failRegistration(manager, LocationManager.NETWORK_PROVIDER)

        assertThrows(SecurityException::class.java) {
            TestProviders(manager).addAll()
        }
        // Initial cleanup plus rollback after GPS succeeded and Network failed.
        verify(manager, times(2)).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, times(2)).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun successfulRegistrationKeepsBothProviders() {
        val manager = enabledManager()
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        `when`(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)

        assertTrue(TestProviders(manager).addAll())
        verify(manager).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.NETWORK_PROVIDER)
        verify(manager).setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        verify(manager).setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        verify(manager, never()).setTestProviderEnabled(anyString(), eq(false))
    }

    @Test
    fun requiredEnableFailureRollsBackBothProviders() {
        val manager = enabledManager()
        doThrow(SecurityException("network enable denied"))
            .`when`(manager)
            .setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

        assertThrows(SecurityException::class.java) { TestProviders(manager).addAll() }

        verify(manager, times(2)).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, times(2)).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun existingFusedProviderIsExplicitlyEnabled() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)

        assertTrue(providers.addAll())

        assertTrue(providers.fusedRegistered)
        verify(manager).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        verify(manager, never()).setTestProviderEnabled(anyString(), eq(false))
    }

    @Test
    fun missingFusedProviderIsNotCreated() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(false)
        val providers = TestProviders(manager, sdkInt = 31)

        assertTrue(providers.addAll())

        assertFalse(providers.fusedRegistered)
        verifyNotAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager, never()).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
    }

    @Test
    fun fusedIsSkippedBeforeApi31() {
        val manager = enabledManager()
        val providers = TestProviders(manager, sdkInt = 30)

        assertTrue(providers.addAll())

        assertFalse(providers.fusedRegistered)
        verify(manager, never()).hasProvider(anyString())
        verifyNotAdded(manager, LocationManager.FUSED_PROVIDER)
    }

    @Test
    fun fusedEnableFailureRemovesOnlyTheOptionalReplacement() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        doThrow(SecurityException("fused enable denied"))
            .`when`(manager)
            .setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        val providers = TestProviders(manager, sdkInt = 31)

        assertTrue(providers.addAll())

        assertFalse(providers.fusedRegistered)
        verify(manager, times(2)).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun fusedRegistrationFailureAlsoCleansUpTheOptionalReplacement() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        failRegistration(manager, LocationManager.FUSED_PROVIDER)
        val providers = TestProviders(manager, sdkInt = 31)

        assertTrue(providers.addAll())

        assertFalse(providers.fusedRegistered)
        verify(manager, times(2)).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun failedFusedCleanupDoesNotReportSuccessfulRegistration() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        doThrow(SecurityException("fused enable denied"))
            .`when`(manager)
            .setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        doNothing()
            .doThrow(SecurityException("fused cleanup denied"))
            .`when`(manager)
            .removeTestProvider(LocationManager.FUSED_PROVIDER)

        assertThrows(SecurityException::class.java) {
            TestProviders(manager, sdkInt = 31).addAll()
        }

        verify(manager, times(2)).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, times(2)).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun disabledExistingProvidersAreReenabledWithoutDisablingThem() {
        val manager = enabledManager()
        `when`(manager.allProviders)
            .thenReturn(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(false, true)
        `when`(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(false, true)

        assertTrue(TestProviders(manager).checkAndEnable())

        verify(manager).setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        verify(manager).setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        verify(manager, never()).setTestProviderEnabled(anyString(), eq(false))
    }

    @Test
    fun missingRequiredProviderIsReportedBeforeTryingToEnableIt() {
        val manager = enabledManager()
        `when`(manager.allProviders).thenReturn(listOf(LocationManager.GPS_PROVIDER))

        assertFalse(TestProviders(manager).reenableIfNeeded())

        verify(manager, never()).setTestProviderEnabled(anyString(), anyBoolean())
    }

    @Test
    fun alreadyEnabledProvidersAreNotToggledByHealthChecks() {
        val manager = enabledManager()
        `when`(manager.allProviders)
            .thenReturn(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        `when`(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)

        assertTrue(TestProviders(manager).checkAndEnable())

        verify(manager, never()).setTestProviderEnabled(anyString(), anyBoolean())
    }

    @Test
    fun healthCheckEnableFailureIsNotReportedAsHealthy() {
        val manager = enabledManager()
        `when`(manager.allProviders)
            .thenReturn(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(false)
        doThrow(SecurityException("gps enable denied"))
            .`when`(manager)
            .setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)

        assertThrows(SecurityException::class.java) { TestProviders(manager).checkAndEnable() }
    }

    @Test
    fun healthCheckToleratesEnableThatSilentlyLeavesRequiredProviderDisabled() {
        // 华为 ROM 实测：系统位置开启时 isProviderEnabled 也持久误报 false，
        // 而替身投递正常——回读禁用不得作为恢复失败（1.2.9 曾致无限失败循环）
        val manager = enabledManager()
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(false)

        assertTrue(TestProviders(manager).checkAndEnable())

        verify(manager).setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    @Test
    fun registrationToleratesEnableThatSilentlyLeavesRequiredProviderDisabled() {
        val manager = enabledManager()
        `when`(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(false)

        assertTrue(TestProviders(manager).addAll())

        verify(manager).setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        // 回读误报不触发回滚：仅初始清理各一次
        verify(manager).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun healthCheckReenablesRegisteredFusedWithoutDisablingIt() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)
        `when`(manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)).thenReturn(false, true)

        assertTrue(providers.checkAndEnable())

        assertTrue(providers.fusedRegistered)
        verify(manager).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        verify(manager, never()).setTestProviderEnabled(anyString(), eq(false))
        verify(manager, never()).removeTestProvider(anyString())
    }

    @Test
    fun healthCheckRetriesFusedRegistrationAfterProviderCeasesToBeATestProvider() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)
        `when`(manager.isProviderEnabled(LocationManager.FUSED_PROVIDER))
            .thenThrow(IllegalArgumentException("replacement missing"))
            .thenReturn(true)

        assertTrue(providers.checkAndEnable())

        assertTrue(providers.fusedRegistered)
        verify(manager).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verify(manager).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        verify(manager, never()).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun missingFusedDuringHealthCheckIsSkippedWhenSystemNoLongerHasIt() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)
        `when`(manager.allProviders)
            .thenReturn(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(false)

        assertTrue(providers.checkAndEnable())

        assertFalse(providers.fusedRegistered)
        verifyNotAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.FUSED_PROVIDER)
    }

    @Test
    fun optionalHealthCheckFailureRemovesOnlyFused() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)
        `when`(manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)).thenReturn(false)

        assertTrue(providers.checkAndEnable())

        assertFalse(providers.fusedRegistered)
        verify(manager).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun optionalHealthCheckCleanupFailureIsPropagated() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        `when`(manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)).thenReturn(false)
        doThrow(SecurityException("fused cleanup denied"))
            .`when`(manager)
            .removeTestProvider(LocationManager.FUSED_PROVIDER)

        assertThrows(SecurityException::class.java) { providers.checkAndEnable() }
        assertFalse(providers.fusedRegistered)
    }

    @Test
    fun cancellationAfterGpsRegistrationSkipsRemainingStepsAndRollsBack() {
        val manager = enabledManager()
        var cancelled = false
        doAnswer {
            cancelled = true
            null
        }.`when`(manager).addTestProvider(
            eq(LocationManager.GPS_PROVIDER),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyInt(),
            anyInt(),
        )

        assertFalse(TestProviders(manager).addAll { cancelled })

        verifyNotAdded(manager, LocationManager.NETWORK_PROVIDER)
        verify(manager, never()).setTestProviderEnabled(anyString(), anyBoolean())
        verify(manager, times(2)).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, times(2)).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun cancelledHealthCheckDoesNotIssueEnableCalls() {
        val manager = enabledManager()

        assertFalse(TestProviders(manager).checkAndEnable { true })

        verify(manager, never()).setTestProviderEnabled(anyString(), anyBoolean())
    }

    @Test
    fun confirmedMissingFusedIsReregisteredEvenWhenRealProviderIsPresentAndEnabled() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)

        providers.markFusedMissing()
        assertFalse(providers.fusedRegistered)
        assertTrue(providers.checkAndEnable())

        assertTrue(providers.fusedRegistered)
        verify(manager).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verifyAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        verify(manager, never()).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun pendingFusedRepairToleratesAlreadyRemovedReplacement() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        assertTrue(providers.addAll())
        clearInvocations(manager)
        doThrow(IllegalArgumentException("replacement already absent"))
            .`when`(manager)
            .removeTestProvider(LocationManager.FUSED_PROVIDER)

        providers.markFusedMissing()
        assertTrue(providers.checkAndEnable())

        assertTrue(providers.fusedRegistered)
        verifyAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager).setTestProviderEnabled(LocationManager.FUSED_PROVIDER, true)
    }

    @Test
    fun pendingFusedRepairSkipsAbsentSystemChannelAndDoesNotAffectRequiredProviders() {
        val manager = enabledManager()
        `when`(manager.allProviders)
            .thenReturn(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(false)
        val providers = TestProviders(manager, sdkInt = 31)

        providers.markFusedMissing()
        assertTrue(providers.checkAndEnable())
        assertTrue(providers.checkAndEnable())

        assertFalse(providers.fusedRegistered)
        verifyNotAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager).removeTestProvider(LocationManager.FUSED_PROVIDER)
        verify(manager, never()).setTestProviderEnabled(anyString(), anyBoolean())
        verify(manager, never()).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.NETWORK_PROVIDER)
    }

    @Test
    fun pendingFusedRepairPropagatesCleanupFailureAndCanRetryLater() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        doThrow(SecurityException("cleanup denied"))
            .doNothing()
            .`when`(manager)
            .removeTestProvider(LocationManager.FUSED_PROVIDER)
        providers.markFusedMissing()

        assertThrows(SecurityException::class.java) { providers.checkAndEnable() }
        assertFalse(providers.fusedRegistered)
        assertTrue(providers.checkAndEnable())

        assertTrue(providers.fusedRegistered)
        verifyAdded(manager, LocationManager.FUSED_PROVIDER)
    }

    @Test
    fun removeAllClearsPendingFusedRepair() {
        val manager = enabledManager()
        `when`(manager.hasProvider(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        val providers = TestProviders(manager, sdkInt = 31)
        providers.markFusedMissing()

        providers.removeAll()
        clearInvocations(manager)
        assertTrue(providers.checkAndEnable())

        assertFalse(providers.fusedRegistered)
        verifyNotAdded(manager, LocationManager.FUSED_PROVIDER)
        verify(manager, never()).removeTestProvider(anyString())
    }

    private fun enabledManager(): LocationManager {
        val manager = mock(LocationManager::class.java)
        `when`(manager.allProviders)
            .thenReturn(
                listOf(
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.FUSED_PROVIDER,
                ),
            )
        `when`(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)).thenReturn(true)
        `when`(manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)).thenReturn(true)
        `when`(manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)).thenReturn(true)
        return manager
    }

    private fun failRegistration(
        manager: LocationManager,
        provider: String,
    ) {
        doThrow(SecurityException("registration denied"))
            .`when`(manager)
            .addTestProvider(
                eq(provider),
                anyBoolean(),
                anyBoolean(),
                anyBoolean(),
                anyBoolean(),
                anyBoolean(),
                anyBoolean(),
                anyBoolean(),
                anyInt(),
                anyInt(),
            )
    }

    private fun verifyNotAdded(
        manager: LocationManager,
        provider: String,
    ) {
        verify(manager, never()).addTestProvider(
            eq(provider),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyInt(),
            anyInt(),
        )
    }

    private fun verifyAdded(
        manager: LocationManager,
        provider: String,
    ) {
        verify(manager).addTestProvider(
            eq(provider),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyBoolean(),
            anyInt(),
            anyInt(),
        )
    }
}
