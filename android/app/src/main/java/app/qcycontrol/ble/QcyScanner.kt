package app.qcycontrol.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import app.qcycontrol.protocol.QcyAdvertisement
import app.qcycontrol.protocol.QcyUuids
import kotlinx.coroutines.delay

/** A QCY advertisement: the advertising device plus the control address it announces. */
data class QcyCandidate(val device: BluetoothDevice, val advertisement: QcyAdvertisement, val rssi: Int)

@SuppressLint("MissingPermission") // Only used after BLUETOOTH_SCAN / BLUETOOTH_CONNECT are granted.
class QcyScanner(private val adapter: BluetoothAdapter) {

    /** Scans for [durationMs] (or until a known model shows up) and returns QCY devices, best first. */
    suspend fun scan(durationMs: Long = 10_000): List<QcyCandidate> {
        val scanner = adapter.bluetoothLeScanner ?: return emptyList()
        val found = linkedMapOf<String, QcyCandidate>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(QcyUuids.COMPANY_ID) ?: return
                val advertisement = QcyAdvertisement.parse(data) ?: return
                synchronized(found) {
                    found[result.device.address] = QcyCandidate(result.device, advertisement, result.rssi)
                }
            }
        }

        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        try {
            val end = System.currentTimeMillis() + durationMs
            while (System.currentTimeMillis() < end) {
                delay(250)
                // Stop early once a known model has been heard; no point burning radio time.
                if (synchronized(found) { found.values.any { QcyUuids.isKnownModel(it.advertisement.vendorId) } }) {
                    delay(500)
                    break
                }
            }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }

        return synchronized(found) { found.values.toList() }
            .sortedWith(compareByDescending<QcyCandidate> { QcyUuids.isKnownModel(it.advertisement.vendorId) }.thenByDescending { it.rssi })
    }

    /** Devices to try for a candidate: the announced control address first, then the advertiser itself. */
    // On Android the advertiser answers GATT directly (the control address times out, seen on a
    // Galaxy S24 FE), so it goes first; the control address stays as a fallback.
    fun devicesFor(candidate: QcyCandidate): List<BluetoothDevice> = buildList {
        add(candidate.device)
        candidate.advertisement.controlAddress
            ?.takeIf(BluetoothAdapter::checkBluetoothAddress)
            ?.let { add(adapter.leDevice(it)) }
    }.distinctBy { it.address }
}

/** LE device for a public address; getRemoteLeDevice only exists on Android 13+. */
fun BluetoothAdapter.leDevice(address: String): BluetoothDevice =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_PUBLIC)
    } else {
        getRemoteDevice(address)
    }
