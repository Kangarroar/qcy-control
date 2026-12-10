package app.qcycontrol.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import app.qcycontrol.protocol.Battery
import app.qcycontrol.protocol.NoiseControl
import app.qcycontrol.protocol.QcyCommand
import app.qcycontrol.protocol.QcyPacket
import app.qcycontrol.protocol.QcyUuids
import app.qcycontrol.protocol.Touch
import app.qcycontrol.protocol.WearDetection
import app.qcycontrol.protocol.hex
import app.qcycontrol.protocol.u
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class QcyState(
    val connected: Boolean = false,
    val name: String = "QCY earbuds",
    val firmware: String? = null,
    val battery: Battery = Battery(),
    val noise: NoiseControl? = null,
    val gameMode: Boolean? = null,
    val wear: WearDetection? = null,
    val promptVolume: Int? = null,
    val promptVolumeMax: Int = 15,
    val sleepMode: Boolean? = null,
    val touchMap: ByteArray? = null,
    val multipoint: Boolean? = null,
    val ldac: Boolean? = null,
)

class QcyException(message: String) : Exception(message)

/**
 * One GATT connection to the earbuds' control service (A001).
 * Android allows a single outstanding GATT operation, so every op goes through [gattOp].
 * Command replies arrive as notifications on 1002 and are matched by opcode.
 */
@SuppressLint("MissingPermission") // Callers only construct this after BLUETOOTH_CONNECT is granted.
/** [modelName] comes from the advertisement's vendor id; the advertised name ("…-APP") is a fallback. */
class QcyBleClient(private val context: Context, val device: BluetoothDevice, private val modelName: String? = null) {

    private val _state = MutableStateFlow(QcyState())
    val state: StateFlow<QcyState> = _state.asStateFlow()

    /** Completes when the link drops (or [close] is called). */
    val disconnected = CompletableDeferred<Unit>()

    private var gatt: BluetoothGatt? = null
    private var connectResult: CompletableDeferred<Boolean>? = null
    private val opLock = Mutex()
    @Volatile private var pendingOp: CompletableDeferred<Any?>? = null
    private val commandLock = Mutex()
    private val pendingReplies = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()

    // ── Connection ──────────────────────────────────────────────────────────

    /** Connects, finds A001, subscribes and reads the current settings. False if this isn't a QCY control endpoint. */
    suspend fun connect(): Boolean {
        val result = CompletableDeferred<Boolean>()
        connectResult = result
        @Suppress("DEPRECATION")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        if (withTimeoutOrNull(CONNECT_TIMEOUT_MS) { result.await() } != true) return false

        // Replies such as the EQ curve are longer than the default 20-byte payload.
        runCatching { gattOp<Any?> { it.requestMtu(247) } }
        gattOp<Any?> { it.discoverServices() }

        val service = gatt?.getService(QcyUuids.MAIN_SERVICE) ?: return false
        if (service.getCharacteristic(QcyUuids.COMMAND) == null) return false
        enableNotifications(QcyUuids.NOTIFICATION)
        if (service.getCharacteristic(QcyUuids.BATTERY)?.canNotify() == true) {
            runCatching { enableNotifications(QcyUuids.BATTERY) }
        }

        _state.update { it.copy(connected = true, name = modelName ?: device.name?.takeIf(String::isNotBlank) ?: it.name) }
        refresh()
        return true
    }

    fun close() {
        _state.update { it.copy(connected = false) }
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        failPending("Closed")
        disconnected.complete(Unit)
    }

    // ── Reads ───────────────────────────────────────────────────────────────

    suspend fun refresh() {
        refreshBattery()
        read(QcyUuids.FIRMWARE)?.takeIf { it.size >= 3 }?.let { v ->
            _state.update { it.copy(firmware = formatVersion(v)) }
        }
        // Opcodes the MeloBuds Pro answers (0x2A wind detection gets no reply there).
        for (opcode in intArrayOf(0x2C, 0x17, 0x09, 0x10, 0x1D, 0x24, 0x23)) query(opcode)
        read(QcyUuids.TOUCH_MAP)?.takeIf { it.size >= 2 }?.let { map -> _state.update { it.copy(touchMap = map) } }
    }

    suspend fun refreshBattery() {
        val battery = read(QcyUuids.BATTERY)
        if (battery != null && battery.size >= 2) {
            _state.update { it.copy(battery = Battery.parse(battery)) }
        } else {
            query(0x2F)
        }
    }

    // ── Writes (each one is confirmed by what the earbuds report back) ─────

    suspend fun setNoiseControl(target: NoiseControl) {
        val expected = target.toBytes()
        var reply = send(0x17, QcyPacket.pack(0x17, expected))
        if (reply == null || !reply.startsWith(expected)) {
            delay(400) // mode switches take a moment; an early ack can still show the old state
            reply = query(0x17)
        }
        if (reply == null || !reply.startsWith(expected)) {
            throw QcyException("Earbuds kept noise control at ${reply?.hex() ?: "unknown"} instead of ${expected.hex()}")
        }
    }

    suspend fun setGameMode(enabled: Boolean) {
        send(0x09, QcyPacket.pack(0x09, if (enabled) 0x01 else 0x02))
        confirm(0x09) { it.gameMode == enabled }
    }

    suspend fun setWearDetection(enabled: Boolean) {
        val current = _state.value.wear ?: throw QcyException("Wear detection not reported by the earbuds")
        send(0x2C, QcyPacket.pack(0x2C, current.withEnabled(enabled)))
        confirm(0x2C) { it.wear?.enabled == enabled }
    }

    /** Must be sent as `value max`; a 1-byte write is silently ignored by the MeloBuds Pro. */
    suspend fun setPromptVolume(value: Int) {
        val max = _state.value.promptVolumeMax
        val target = value.coerceIn(0, max)
        send(0x1D, QcyPacket.pack(0x1D, target, max))
        confirm(0x1D) { it.promptVolume == target }
    }

    /** Sleep mode (0x10) turns touch controls off: `01` on / `02` off, off reads back as `00`. */
    suspend fun setSleepMode(enabled: Boolean) {
        send(0x10, QcyPacket.pack(0x10, if (enabled) 0x01 else 0x02))
        confirm(0x10) { it.sleepMode == enabled }
    }

    /** Rewrites the touch map (000D) with only [key]'s action changed, then checks the readback. */
    suspend fun setTouchAction(key: Int, action: Int) {
        val current = read(QcyUuids.TOUCH_MAP) ?: throw QcyException("Touch controls not readable")
        val updated = Touch.withAction(current, key, action) ?: throw QcyException("No touch key %02X".format(key))
        trace("000D write ${updated.hex()}")
        write(QcyUuids.TOUCH_MAP, updated)
        val stored = read(QcyUuids.TOUCH_MAP)
        if (stored != null) _state.update { it.copy(touchMap = stored) }
        if (stored == null || !stored.contentEquals(updated)) throw QcyException("Earbuds did not store the touch change")
    }

    suspend fun setMultipoint(enabled: Boolean) = writeExpectingRestart(0x24, enabled) { it.copy(multipoint = enabled) }
    suspend fun setLdac(enabled: Boolean) = writeExpectingRestart(0x23, enabled) { it.copy(ldac = enabled) }

    /**
     * Multipoint (0x24) and LDAC (0x23) restart the earbuds to apply (MeloBuds Pro fw 2.0.6): no ack,
     * the link drops and the reconnect reads the value back. Off reads back as 00.
     */
    private suspend fun writeExpectingRestart(opcode: Int, enabled: Boolean, assume: (QcyState) -> QcyState) {
        trace("0x%02X: write, earbuds restart to apply".format(opcode))
        write(QcyUuids.COMMAND, QcyPacket.pack(opcode, if (enabled) 0x01 else 0x02))
        _state.update(assume)
        runCatching { query(opcode) } // a model that doesn't restart answers here
    }

    private suspend fun confirm(opcode: Int, check: (QcyState) -> Boolean) {
        if (check(_state.value)) return
        query(opcode)
        if (!check(_state.value)) throw QcyException("Earbuds did not apply setting 0x%02X".format(opcode))
    }

    // ── Command channel ─────────────────────────────────────────────────────

    /** Replies to queries arrive in 50–200 ms; an opcode the model lacks never answers, so don't wait long. */
    private suspend fun query(opcode: Int) = sendAndAwait(opcode, QcyPacket.request(opcode), QUERY_TIMEOUT_MS)

    /**
     * Writes usually echo within ~500 ms (an ANC switch took 480 ms on the MeloBuds Pro). Some models
     * (Crossky C30) never echo, so after a short wait the caller confirms with a query instead.
     */
    private suspend fun send(opcode: Int, packet: ByteArray) = sendAndAwait(opcode, packet, ACK_TIMEOUT_MS)

    private suspend fun sendAndAwait(opcode: Int, packet: ByteArray, timeoutMs: Long): ByteArray? = commandLock.withLock {
        val reply = CompletableDeferred<ByteArray>()
        pendingReplies[opcode] = reply
        try {
            trace("tx ${packet.hex()}")
            write(QcyUuids.COMMAND, packet)
            withTimeoutOrNull(timeoutMs) { reply.await() }
        } finally {
            pendingReplies.remove(opcode)
        }
    }

    private fun onNotification(uuid: UUID, value: ByteArray) {
        if (uuid == QcyUuids.BATTERY) {
            if (value.size >= 2) _state.update { it.copy(battery = Battery.parse(value)) }
            return
        }
        if (uuid != QcyUuids.NOTIFICATION) return
        trace("rx ${value.hex()}")
        for (command in QcyPacket.parse(value)) {
            apply(command)
            pendingReplies[command.opcode]?.complete(command.params)
        }
    }

    private fun apply(command: QcyCommand) {
        val p = command.params
        when (command.opcode) {
            0x17 -> NoiseControl.parse(p)?.let { n -> _state.update { it.copy(noise = n) } }
            0x2C -> WearDetection.parse(p)?.let { w -> _state.update { it.copy(wear = w) } }
            0x09 -> if (p.isNotEmpty()) _state.update { it.copy(gameMode = p.u(0) == 0x01) }
            0x1D -> if (p.isNotEmpty()) _state.update {
                it.copy(promptVolume = p.u(0), promptVolumeMax = if (p.size >= 2 && p.u(1) > 0) p.u(1) else it.promptVolumeMax)
            }
            0x10 -> if (p.isNotEmpty()) _state.update { it.copy(sleepMode = p.u(0) == 0x01) }
            0x24 -> if (p.isNotEmpty()) _state.update { it.copy(multipoint = p.u(0) == 0x01) }
            0x23 -> if (p.isNotEmpty()) _state.update { it.copy(ldac = p.u(0) == 0x01) }
            0x2F -> if (p.size >= 2) _state.update { it.copy(battery = Battery.parse(p)) }
        }
    }

    // ── GATT plumbing ───────────────────────────────────────────────────────

    private suspend fun <T> gattOp(start: (BluetoothGatt) -> Boolean): T = opLock.withLock {
        val g = gatt ?: throw QcyException("Not connected")
        val done = CompletableDeferred<Any?>()
        pendingOp = done
        try {
            if (!start(g)) throw QcyException("Bluetooth refused the request")
            @Suppress("UNCHECKED_CAST")
            withTimeout(OP_TIMEOUT_MS) { done.await() } as T
        } finally {
            pendingOp = null
        }
    }

    private fun characteristic(uuid: UUID) =
        gatt?.getService(QcyUuids.MAIN_SERVICE)?.getCharacteristic(uuid)

    private suspend fun read(uuid: UUID): ByteArray? {
        val c = characteristic(uuid) ?: return null
        if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) return null
        return runCatching { gattOp<ByteArray?> { it.readCharacteristic(c) } }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private suspend fun write(uuid: UUID, value: ByteArray) {
        val c = characteristic(uuid) ?: throw QcyException("Missing characteristic $uuid")
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        gattOp<Any?> { g ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                c.writeType = type
                c.value = value
                g.writeCharacteristic(c)
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun enableNotifications(uuid: UUID) {
        val c = characteristic(uuid) ?: throw QcyException("Missing characteristic $uuid")
        val g = gatt ?: throw QcyException("Not connected")
        g.setCharacteristicNotification(c, true)
        val cccd = c.getDescriptor(QcyUuids.CCCD) ?: return
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        gattOp<Any?> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                cccd.value = value
                it.writeDescriptor(cccd)
            }
        }
    }

    private fun complete(status: Int, value: Any? = null) {
        val op = pendingOp ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) op.complete(value)
        else op.completeExceptionally(QcyException("GATT error $status"))
    }

    private fun failPending(reason: String) {
        pendingOp?.completeExceptionally(QcyException(reason))
        pendingReplies.values.forEach { it.completeExceptionally(QcyException(reason)) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectResult?.complete(true)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectResult?.complete(false)
                _state.update { it.copy(connected = false) }
                failPending("Disconnected")
                disconnected.complete(Unit)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = complete(status)
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = complete(status, mtu)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = complete(status)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = complete(status)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            complete(status, value)

        @Deprecated("Android 12")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) complete(status, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            onNotification(c.uuid, value)

        @Deprecated("Android 12")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onNotification(c.uuid, c.value)
        }
    }

    private fun trace(line: String) = Log.d("QcyBle", line)

    companion object {
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val OP_TIMEOUT_MS = 5_000L
        private const val QUERY_TIMEOUT_MS = 1_200L
        private const val ACK_TIMEOUT_MS = 700L

        private fun BluetoothGattCharacteristic.canNotify() =
            properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

        private fun ByteArray.startsWith(prefix: ByteArray) =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

        private fun formatVersion(v: ByteArray) =
            if (v.size >= 6) "L ${v.u(0)}.${v.u(1)}.${v.u(2)} · R ${v.u(3)}.${v.u(4)}.${v.u(5)}"
            else "${v.u(0)}.${v.u(1)}.${v.u(2)}"
    }
}
