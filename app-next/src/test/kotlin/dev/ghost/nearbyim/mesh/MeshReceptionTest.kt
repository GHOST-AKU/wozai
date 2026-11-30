package dev.ghost.nearbyim.mesh

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.nio.file.Files
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVMRuntime
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeshReceptionTest {
    @Test fun choosesSupportedRadioEvenWhenOldOptInAndNoticeAreAbsent() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("mesh-preview", Context.MODE_PRIVATE)
        preferences.edit().putInt("public-notice-version", 1).putString("label", "n1234567").commit()
        val capabilities = MeshCapabilities(34, true, ble = true, aware = true)
        assertFalse(MeshReception.noticeSeen(context))
        assertEquals("ble", MeshReception.mode(context, capabilities))
        preferences.edit().putString("public-last-mode", "aware").apply()
        assertEquals("aware", MeshReception.mode(context.createConfigurationContext(context.resources.configuration), capabilities))
        assertEquals("ble", MeshReception.mode(context, capabilities.copy(aware = false)))
        assertNull(MeshReception.mode(context, capabilities.copy(arm64Process = false)))
        assertEquals("n1234567", preferences.getString("label", null))
    }

    @Test fun noticeAcknowledgmentPersistsWithoutStartingOrReplacingExistingProfileSettings() {
        val context: Context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("mesh-preview", Context.MODE_PRIVATE)
        preferences.edit().putString("label", "n1234567").commit()
        val before = MeshClient.state.value
        assertFalse(MeshReception.noticeSeen(context))
        MeshReception.markNoticeSeen(context)
        assertTrue(MeshReception.noticeSeen(context.createConfigurationContext(context.resources.configuration)))
        assertEquals("n1234567", preferences.getString("label", null))
        assertEquals(before, MeshClient.state.value)
    }

    @Test fun authorizedRadioStartsWithRelayEvenWhenMessageNotificationsAreDenied() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(app)
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE, true)
        ShadowVMRuntime.setIs64Bit(true)
        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a"))
        shadow.grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE)
        shadow.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true)

        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "mesh-native-fixture").toFile()
        val oldLibraryDirectory = app.applicationInfo.nativeLibraryDir
        app.applicationInfo.nativeLibraryDir = directory.path
        val executable = directory.resolve("libmesh_core.so")
        executable.writeText("The service isn't started in this fixture.")
        assertTrue(executable.setExecutable(true))
        val restore = launch { MeshClient.restoreReception(app, flowOf(Unit)) }
        try {
            val state = withTimeout(3_000) { MeshClient.state.first { it.starting } }
            assertEquals("ble", state.mode)
            assertTrue(state.relay)
            val start = shadow.nextStartedService
            assertEquals(MeshService.START, start.action)
            assertEquals(MeshService::class.java.name, start.component?.className)
            restore.cancelAndJoin()
            MeshClient.serviceEnded(start.getLongExtra(MeshService.TOKEN, -1))
        } finally {
            restore.cancelAndJoin()
            app.applicationInfo.nativeLibraryDir = oldLibraryDirectory
            executable.delete()
            directory.delete()
        }
    }
}
