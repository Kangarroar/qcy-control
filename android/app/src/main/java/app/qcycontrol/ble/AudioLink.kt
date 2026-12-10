package app.qcycontrol.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Whether QCY earbuds are playing audio through this phone (A2DP or headset profile). The control link
 * (BLE) works regardless, so this is what "connected to this device" means for the user.
 */
@SuppressLint("MissingPermission") // Only called once BLUETOOTH_CONNECT is granted.
suspend fun BluetoothAdapter.qcyAudioConnected(context: Context): Boolean {
    for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
        val names = withTimeoutOrNull(2_000) { connectedNames(context, profile) } ?: continue
        if (names.any { it.contains("QCY", ignoreCase = true) }) return true
    }
    return false
}

@SuppressLint("MissingPermission")
private suspend fun BluetoothAdapter.connectedNames(context: Context, profile: Int): List<String> =
    suspendCancellableCoroutine { cont ->
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                val names = runCatching { proxy.connectedDevices.mapNotNull { it.name } }.getOrDefault(emptyList())
                closeProfileProxy(p, proxy)
                if (cont.isActive) cont.resume(names)
            }

            override fun onServiceDisconnected(p: Int) {
                if (cont.isActive) cont.resume(emptyList())
            }
        }
        if (!getProfileProxy(context, listener, profile)) cont.resume(emptyList())
    }
