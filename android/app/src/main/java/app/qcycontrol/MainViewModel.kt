package app.qcycontrol

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.qcycontrol.ble.QcyBleClient
import app.qcycontrol.ble.QcyScanner
import app.qcycontrol.ble.QcyState
import app.qcycontrol.ble.qcyAudioConnected
import androidx.core.content.edit
import app.qcycontrol.protocol.NoiseControl
import app.qcycontrol.protocol.QcyUuids
import app.qcycontrol.protocol.Touch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

data class UiState(
    val status: String = "Starting…",
    val device: QcyState = QcyState(),
    val busy: Boolean = false,
    val message: String = "",
    /** Off (default): controls only while the buds play audio through this phone. */
    val controlAnywhere: Boolean = false,
) {
    val connected get() = device.connected
    val canControl get() = connected
}

/**
 * Owns the connection. It runs only between [start] and [stop], which the activity ties to
 * onStart/onStop: no background service, no scanning while the app isn't on screen.
 */
@SuppressLint("MissingPermission") // start() is only called once permissions are granted.
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _ui = MutableStateFlow(
        UiState(controlAnywhere = app.getSharedPreferences("qcy", Context.MODE_PRIVATE).getBoolean(KEY_ANYWHERE, false)),
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var loop: Job? = null
    private var client: QcyBleClient? = null
    private val prefs = app.getSharedPreferences("qcy", Context.MODE_PRIVATE)

    // Commands run one at a time; taps made meanwhile queue up behind them. While any are pending the
    // screen shows the optimistic state instead of mirroring the client (main thread only).
    private val commands = Mutex()
    private var pending = 0

    fun start() {
        if (loop?.isActive == true) return
        _ui.update { it.copy(message = "") }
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

    fun setControlAnywhere(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_ANYWHERE, enabled) }
        _ui.update { it.copy(controlAnywhere = enabled) }
        // Restart the loop so the new rule applies now (connect, or drop the link).
        if (loop != null) {
            stop()
            start()
        }
    }

    fun messageShown() = _ui.update { it.copy(message = "") }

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
                sleepMode = false,
                touchMap = byteArrayOf(1, 0x0B, 2, 0, 3, 1, 4, 1, 5, 0, 6, 3, 7, 0, 8, 0, 0, 0, 0, 0),
                multipoint = false,
                ldac = false,
            ),
        )
    }

    // ── Commands ─────────────────────────────────────────────────────────

    fun setNoiseMode(mode: Int) = setNoise(
        when (mode) {
            NoiseControl.MODE_OFF -> NoiseControl.OFF
            NoiseControl.MODE_ANC -> NoiseControl.ADAPTIVE
            else -> NoiseControl.TRANSPARENCY
        },
    )

    // Targets are computed from what the screen shows, so quick taps (scene, then level) compose.
    fun setScene(scene: Int) {
        val current = _ui.value.device.noise
        val level = when {
            scene !in 1..3 -> 0
            current != null && current.isAnc && current.scene in 1..3 -> current.level
            else -> NoiseControl.DEFAULT_LEVEL
        }
        setNoise(NoiseControl(NoiseControl.MODE_ANC, scene, level))
    }

    fun setLevel(level: Int) {
        val current = _ui.value.device.noise ?: return
        setNoise(current.copy(level = level))
    }

    private fun setNoise(target: NoiseControl) = command({ it.copy(noise = target) }) { it.setNoiseControl(target) }

    fun setGameMode(enabled: Boolean) = command({ it.copy(gameMode = enabled) }) { it.setGameMode(enabled) }
    fun setWearDetection(enabled: Boolean) =
        command({ it.copy(wear = it.wear?.copy(enabled = enabled)) }) { it.setWearDetection(enabled) }
    fun setSleepMode(enabled: Boolean) = command({ it.copy(sleepMode = enabled) }) { it.setSleepMode(enabled) }

    fun setTouchAction(key: Int, action: Int) = command({ s ->
        s.copy(touchMap = s.touchMap?.let { Touch.withAction(it, key, action) } ?: s.touchMap)
    }) {
        it.setTouchAction(key, action)
    }

    fun setMultipoint(enabled: Boolean) = restartingCommand({ it.copy(multipoint = enabled) }) { it.setMultipoint(enabled) }
    fun setLdac(enabled: Boolean) = restartingCommand({ it.copy(ldac = enabled) }) { it.setLdac(enabled) }

    private fun restartingCommand(preview: (QcyState) -> QcyState, action: suspend (QcyBleClient) -> Unit) =
        command(preview) {
            action(it)
            _ui.update { s -> s.copy(message = "Earbuds restart to apply this · reconnecting") }
        }

    fun setPromptVolume(value: Int) = command({ it.copy(promptVolume = value) }) { it.setPromptVolume(value) }
    fun refresh() = command(null) { it.refresh() }

    /**
     * Shows [preview] at once, then runs [action]. When the last pending command finishes, the screen
     * goes back to what the earbuds reported, which also undoes a preview they refused.
     */
    private fun command(preview: ((QcyState) -> QcyState)?, action: suspend (QcyBleClient) -> Unit) {
        val c = client ?: return
        pending++
        _ui.update { it.copy(busy = true, message = "", device = preview?.invoke(it.device) ?: it.device) }
        viewModelScope.launch {
            try {
                commands.withLock { action(c) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(message = e.message ?: "Command failed") }
            } finally {
                pending--
                if (pending == 0) {
                    _ui.update { it.copy(busy = false, device = if (client === c) c.state.value else it.device) }
                }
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

            if (!audioAllowed()) {
                status("Not connected to this phone")
                _ui.update { it.copy(device = QcyState()) }
                delay(5_000)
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
            status("Connected")
            val mirror = viewModelScope.launch { c.state.collect { s -> if (pending == 0) _ui.update { it.copy(device = s) } } }

            // Poll battery once a minute while visible; wake early if the link drops, and drop it
            // ourselves if the buds' audio moves to another device (unless control-anywhere is on).
            var sinceBattery = 0L
            while (!c.disconnected.isCompleted) {
                val dropped = withTimeoutOrNull(AUDIO_CHECK_MS) { c.disconnected.await(); true } ?: false
                if (dropped) break
                if (!audioAllowed()) {
                    c.close()
                    break
                }
                sinceBattery += AUDIO_CHECK_MS
                if (sinceBattery >= 60_000) {
                    sinceBattery = 0
                    runCatching { c.refreshBattery() }
                }
            }

            mirror.cancel()
            c.close()
            client = null
            status("Disconnected · reconnecting")
            delay(3_000)
        }
    }

    /**
     * Short scan for QCY advertisements, then connect. No saved-address shortcut: the advertising
     * address has differed between sessions, and a stale one costs a connect timeout.
     */
    private suspend fun connectAny(): QcyBleClient? {
        status("Scanning…")
        val scanner = QcyScanner(adapter)
        for (candidate in scanner.scan()) {
            val vendor = candidate.advertisement.vendorId
            val model = QcyUuids.modelName(vendor).takeIf { QcyUuids.isKnownModel(vendor) }
            for (device in scanner.devicesFor(candidate)) {
                tryConnect(device, model)?.let { return it }
            }
        }
        return null
    }

    private suspend fun tryConnect(device: BluetoothDevice, model: String?): QcyBleClient? {
        val c = QcyBleClient(getApplication(), device, model)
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

    private suspend fun audioAllowed() = _ui.value.controlAnywhere || adapter.qcyAudioConnected(getApplication())

    private fun status(text: String) = _ui.update { it.copy(status = text) }

    private companion object {
        const val KEY_ANYWHERE = "control_anywhere"
        const val AUDIO_CHECK_MS = 5_000L
    }
}
