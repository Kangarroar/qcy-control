package app.qcycontrol

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.qcycontrol.ble.QcyBleClient
import app.qcycontrol.ble.QcyScanner
import app.qcycontrol.ble.QcyState
import app.qcycontrol.protocol.NoiseControl
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.qcycontrol.ble.leDevice
import kotlin.coroutines.cancellation.CancellationException

data class UiState(
    val status: String = "Starting…",
    val device: QcyState = QcyState(),
    val busy: Boolean = false,
    val message: String = "",
) {
    val connected get() = device.connected
    val canControl get() = connected && !busy
}

/**
 * Owns the connection. It runs only between [start] and [stop], which the activity ties to
 * onStart/onStop: no background service, no scanning while the app isn't on screen.
 */
@SuppressLint("MissingPermission") // start() is only called once permissions are granted.
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val prefs = app.getSharedPreferences("qcy", Context.MODE_PRIVATE)
    private var loop: Job? = null
    private var client: QcyBleClient? = null

    fun start() {
        if (loop?.isActive == true) return
        loop = viewModelScope.launch { connectionLoop() }
    }

    fun stop() {
        loop?.cancel()
        loop = null
        client?.close()
        client = null
        _ui.update { it.copy(status = "Paused", device = it.device.copy(connected = false), busy = false) }
    }

    override fun onCleared() = stop()

    fun permissionDenied() = _ui.update {
        it.copy(status = "Bluetooth permission needed", message = "Allow \"Nearby devices\" in the app's settings to connect.")
    }

    /** Sample state for checking the layout without earbuds (debug builds only, see MainActivity). */
    fun showDemo() = _ui.update {
        UiState(
            status = "Connected",
            device = QcyState(
                connected = true,
                name = "QCY MeloBuds Pro",
                firmware = "L 2.0.6 · R 2.0.6",
                battery = app.qcycontrol.protocol.Battery(left = 82, right = 15, case = null, leftCharging = true),
                noise = NoiseControl(NoiseControl.MODE_ANC, 0x01, 0x02),
                gameMode = false,
                wear = app.qcycontrol.protocol.WearDetection(true, byteArrayOf(1, 1, 0, 0)),
                promptVolume = 6,
            ),
        )
    }

    // ── Commands ─────────────────────────────────────────────────────────

    fun setNoiseMode(mode: Int) = command {
        when (mode) {
            NoiseControl.MODE_OFF -> it.setNoiseControl(NoiseControl.OFF)
            NoiseControl.MODE_ANC -> it.setNoiseControl(NoiseControl.ADAPTIVE)
            else -> it.setNoiseControl(NoiseControl.TRANSPARENCY)
        }
    }

    fun setScene(scene: Int) = command { c ->
        val current = c.state.value.noise
        val level = when {
            scene !in 1..3 -> 0
            current != null && current.isAnc && current.scene in 1..3 -> current.level
            else -> NoiseControl.DEFAULT_LEVEL
        }
        c.setNoiseControl(NoiseControl(NoiseControl.MODE_ANC, scene, level))
    }

    fun setLevel(level: Int) = command { c ->
        val current = c.state.value.noise ?: return@command
        c.setNoiseControl(current.copy(level = level))
    }

    fun setGameMode(enabled: Boolean) = command { it.setGameMode(enabled) }
    fun setWearDetection(enabled: Boolean) = command { it.setWearDetection(enabled) }
    fun setPromptVolume(value: Int) = command { it.setPromptVolume(value) }
    fun refresh() = command { it.refresh() }

    private fun command(action: suspend (QcyBleClient) -> Unit) {
        val c = client ?: return
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, message = "") }
        viewModelScope.launch {
            try {
                action(c)
            } catch (e: Exception) {
                _ui.update { it.copy(message = e.message ?: "Command failed") }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    // ── Connection lifecycle ─────────────────────────────────────────────

    private suspend fun connectionLoop() {
        while (viewModelScope.isActive) {
            if (!adapter.isEnabled) {
                status("Bluetooth is off")
                delay(3_000)
                continue
            }

            status("Searching…")
            val c = runCatching { connectAny() }.getOrNull()
            if (c == null) {
                status("Not found · open the case or take a bud out")
                delay(15_000)
                continue
            }

            client = c
            prefs.edit { putString(KEY_ADDRESS, c.device.address) }
            status("Connected")
            val mirror = viewModelScope.launch { c.state.collect { s -> _ui.update { it.copy(device = s) } } }

            // Poll battery once a minute while visible; wake early if the link drops.
            while (!c.disconnected.isCompleted) {
                val dropped = withTimeoutOrNull(60_000) { c.disconnected.await(); true } ?: false
                if (!dropped) runCatching { c.refreshBattery() }
            }

            mirror.cancel()
            c.close()
            client = null
            status("Disconnected · reconnecting")
            delay(3_000)
        }
    }

    /** Last known address first (no scan needed), then a short scan for QCY advertisements. */
    private suspend fun connectAny(): QcyBleClient? {
        prefs.getString(KEY_ADDRESS, null)?.let { saved ->
            tryConnect(adapter.leDevice(saved))?.let { return it }
        }

        status("Scanning…")
        val scanner = QcyScanner(adapter)
        for (candidate in scanner.scan()) {
            for (device in scanner.devicesFor(candidate)) {
                tryConnect(device)?.let { return it }
            }
        }
        return null
    }

    private suspend fun tryConnect(device: BluetoothDevice): QcyBleClient? {
        val c = QcyBleClient(getApplication(), device)
        val ok = try {
            c.connect()
        } catch (e: CancellationException) {
            c.close()
            throw e
        } catch (e: Exception) {
            false
        }
        if (!ok) c.close()
        return if (ok) c else null
    }

    private fun status(text: String) = _ui.update { it.copy(status = text) }

    private companion object {
        const val KEY_ADDRESS = "control_address"
    }
}
