package dev.ghost.nearbyim.mesh

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Hardware eligibility is separate from permission, radio availability and an authenticated link. */
internal data class MeshCapabilities(val api: Int, val arm64Process: Boolean, val ble: Boolean, val aware: Boolean) {
    val platformSupported: Boolean get() = api >= 29 && arm64Process
    val modes: List<String> get() = if (!platformSupported) emptyList() else buildList {
        if (ble) add("ble")
        if (aware) add("aware")
    }
    val defaultMode: String? get() = modes.firstOrNull()
    fun supports(mode: String): Boolean = mode in modes

    companion object {
        fun read(context: Context) = MeshCapabilities(Build.VERSION.SDK_INT,
            Process.is64Bit() && Build.SUPPORTED_ABIS.contains("arm64-v8a"),
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE))
    }
}

/** The stored preference chooses the radio. Android permissions and hardware govern availability. */
internal object MeshReception {
    private const val MODE = "public-last-mode"
    private const val NOTICE = "public-notice-version"
    private const val NOTICE_VERSION = 3

    fun noticeSeen(context: Context): Boolean = preferences(context).getInt(NOTICE, 0) >= NOTICE_VERSION
    fun markNoticeSeen(context: Context) { preferences(context).edit().putInt(NOTICE, NOTICE_VERSION).apply() }

    fun mode(context: Context, capabilities: MeshCapabilities = MeshCapabilities.read(context)): String? =
        preferences(context).getString(MODE, null)?.takeIf(capabilities::supports) ?: capabilities.defaultMode

    fun modes(context: Context) = callbackFlow {
        val prefs = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == MODE || key == null) trySend(mode(context))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(mode(context))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun selectMode(context: Context, mode: String) {
        if (MeshCapabilities.read(context).supports(mode)) preferences(context).edit().putString(MODE, mode).apply()
    }

    private fun preferences(context: Context) = context.getSharedPreferences("mesh-preview", Context.MODE_PRIVATE)
}
