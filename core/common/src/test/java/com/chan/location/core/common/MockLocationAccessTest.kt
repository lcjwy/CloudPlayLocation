package com.chan.location.core.common

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.location.LocationManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class MockLocationAccessTest {
    @Test
    fun permissionProbeDoesNotRemoveActiveProviders() {
        val (context, manager) = fixture()

        assertTrue(MockLocationAccess.isGranted(context))

        verify(manager).removeTestProvider("com.chan.location.permission_probe")
        verify(manager, never()).removeTestProvider(LocationManager.GPS_PROVIDER)
        verify(manager, never()).removeTestProvider(LocationManager.NETWORK_PROVIDER)
        verify(manager).addTestProvider(
            eq("com.chan.location.permission_probe"),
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

    @Test
    fun cleanupFailureDoesNotChangePermissionResult() {
        val (context, manager) = fixture()
        doThrow(SecurityException("cleanup denied"))
            .`when`(manager)
            .setTestProviderEnabled(anyString(), anyBoolean())

        assertTrue(MockLocationAccess.isGranted(context))
        verify(manager).removeTestProvider("com.chan.location.permission_probe")
    }

    @Test
    fun removeFailureDoesNotChangePermissionResult() {
        val (context, manager) = fixture()
        doThrow(SecurityException("cleanup denied"))
            .`when`(manager)
            .removeTestProvider(anyString())

        assertTrue(MockLocationAccess.isGranted(context))
    }

    @Test
    fun ignoredAppOpIsNotMistakenForPermission() {
        val (context, manager) = fixture(AppOpsManager.MODE_IGNORED)

        assertFalse(MockLocationAccess.isGranted(context))

        verifyNoInteractions(manager)
    }

    @Test
    fun otherDeniedAppOpModesDoNotPass() {
        for (mode in listOf(AppOpsManager.MODE_ERRORED, AppOpsManager.MODE_DEFAULT)) {
            val (context, manager) = fixture(mode)

            assertFalse(MockLocationAccess.isGranted(context))

            verifyNoInteractions(manager)
        }
    }

    @Test
    fun appOpQueryFailureDoesNotPass() {
        val (context, manager, appOps) = fixture()
        `when`(appOps.checkOpNoThrow(anyString(), anyInt(), anyString()))
            .thenThrow(IllegalStateException("app ops unavailable"))

        assertFalse(MockLocationAccess.isGranted(context))

        verifyNoInteractions(manager)
    }

    @Test
    fun missingAppOpsServiceDoesNotPass() {
        val (context, manager) = fixture()
        `when`(context.getSystemService(Context.APP_OPS_SERVICE)).thenReturn(null)

        assertFalse(MockLocationAccess.isGranted(context))

        verifyNoInteractions(manager)
    }

    @Test
    fun silentProviderRegistrationFailureDoesNotPass() {
        val (context, manager) = fixture()
        `when`(manager.allProviders).thenReturn(listOf(LocationManager.GPS_PROVIDER))

        assertFalse(MockLocationAccess.isGranted(context))

        verify(manager).removeTestProvider("com.chan.location.permission_probe")
    }

    @Test
    fun rejectedProbeDoesNotPass() {
        val (context, manager) = fixture()
        doThrow(SecurityException("probe denied"))
            .`when`(manager)
            .addTestProvider(
                anyString(),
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

        assertFalse(MockLocationAccess.isGranted(context))
    }

    @Test
    fun providerVerificationFailureStillCleansUp() {
        val (context, manager) = fixture()
        `when`(manager.allProviders).thenThrow(IllegalStateException("query failed"))

        assertFalse(MockLocationAccess.isGranted(context))

        verify(manager).removeTestProvider("com.chan.location.permission_probe")
    }

    @Test
    fun authorizationRevokedDuringProbeDoesNotPass() {
        val (context, manager, appOps) = fixture()
        `when`(appOps.checkOpNoThrow(anyString(), anyInt(), anyString()))
            .thenReturn(AppOpsManager.MODE_ALLOWED, AppOpsManager.MODE_IGNORED)

        assertFalse(MockLocationAccess.isGranted(context))

        verify(manager).removeTestProvider("com.chan.location.permission_probe")
    }

    @Test
    fun appOpOnlyCheckDoesNotCreateProvider() {
        val (context, manager, appOps) = fixture()

        assertTrue(MockLocationAccess.isAppOpAllowed(context))

        verify(appOps).checkOpNoThrow(
            AppOpsManager.OPSTR_MOCK_LOCATION,
            TEST_UID,
            TEST_PACKAGE,
        )
        verifyNoInteractions(manager)
    }

    private fun fixture(mode: Int = AppOpsManager.MODE_ALLOWED): AccessFixture {
        val context = mock(Context::class.java)
        val manager = mock(LocationManager::class.java)
        val appOps = mock(AppOpsManager::class.java)
        val applicationInfo = mock(ApplicationInfo::class.java).apply { uid = TEST_UID }
        `when`(context.getSystemService(Context.LOCATION_SERVICE)).thenReturn(manager)
        `when`(context.getSystemService(Context.APP_OPS_SERVICE)).thenReturn(appOps)
        `when`(context.applicationInfo).thenReturn(applicationInfo)
        `when`(context.packageName).thenReturn(TEST_PACKAGE)
        `when`(appOps.checkOpNoThrow(anyString(), anyInt(), anyString())).thenReturn(mode)
        `when`(manager.allProviders).thenReturn(listOf("com.chan.location.permission_probe"))
        return AccessFixture(context, manager, appOps)
    }

    private data class AccessFixture(
        val context: Context,
        val manager: LocationManager,
        val appOps: AppOpsManager,
    )

    companion object {
        private const val TEST_UID = 12345
        private const val TEST_PACKAGE = "com.chan.location.test"
    }
}
