package app.qcycontrol.protocol

import java.util.UUID

// Kotlin port of the C# Qcy.Core protocol layer (itself adapted from OpenQCY-Desktop, MIT).
// See the repository README for the verified MeloBuds Pro value map.

object QcyUuids {
    private fun short(id: String) = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")

    val MAIN_SERVICE: UUID = short("a001")
    val COMMAND: UUID = short("1001")
    val NOTIFICATION: UUID = short("1002")
    val FIRMWARE: UUID = short("0007")
    val BATTERY: UUID = short("0008")
    val TOUCH_MAP: UUID = short("000d")
    val CCCD: UUID = short("2902")

    const val COMPANY_ID = 0x521C
    const val MELOBUDS_PRO = 19786
    private val N70 = setOf(23872, 23877)

    fun isKnownModel(vendorId: Int) = vendorId == MELOBUDS_PRO || vendorId in N70

    fun modelName(vendorId: Int) = when (vendorId) {
        MELOBUDS_PRO -> "QCY MeloBuds Pro"
        in N70 -> "QCY MeloBuds N70"
        else -> "QCY earbuds"
    }
}

class QcyCommand(val opcode: Int, val params: ByteArray)

/** `FF <body length> <opcode> <param length> <params…>`; replies may carry several blocks. */
object QcyPacket {
    const val REQUEST = 0xFE

    fun pack(opcode: Int, params: ByteArray = ByteArray(0)): ByteArray {
        require(params.size <= 253) { "QCY command too large" }
        return byteArrayOf(0xFF.toByte(), (params.size + 2).toByte(), opcode.toByte(), params.size.toByte()) + params
    }

    fun pack(opcode: Int, vararg params: Int) = pack(opcode, ByteArray(params.size) { params[it].toByte() })

    fun request(opcode: Int) = pack(REQUEST, opcode)

    fun parse(packet: ByteArray): List<QcyCommand> {
        if (packet.size < 4 || packet.u(0) != 0xFF || packet.u(1) + 2 != packet.size) return emptyList()
        val commands = mutableListOf<QcyCommand>()
        var offset = 2
        while (offset < packet.size) {
            if (offset + 2 > packet.size) return emptyList()
            val opcode = packet.u(offset++)
            val length = packet.u(offset++)
            if (offset + length > packet.size) return emptyList()
            commands += QcyCommand(opcode, packet.copyOfRange(offset, offset + length))
            offset += length
        }
        return commands
    }
}

fun ByteArray.u(index: Int) = this[index].toInt() and 0xFF

fun ByteArray.hex() = joinToString("") { "%02X".format(it) }

/** QCY manufacturer data (company 0x521C), payload without the company id. */
data class QcyAdvertisement(
    val vendorId: Int,
    val battery: Battery,
    val controlAddress: String?,
) {
    companion object {
        fun parse(data: ByteArray?): QcyAdvertisement? {
            if (data == null || data.size < 8) return null
            val control = if (data.size >= 17) {
                address(data.u(12), data.u(11), data.u(13), data.u(16), data.u(15), data.u(14))
            } else null
            return QcyAdvertisement(
                vendorId = (data.u(0) shl 8) or data.u(1),
                battery = Battery.fromBytes(data.u(5), data.u(6), data.u(7)),
                controlAddress = control,
            )
        }

        private fun address(vararg bytes: Int): String? =
            if (bytes.all { it == 0 }) null else bytes.joinToString(":") { "%02X".format(it) }
    }
}

data class Battery(
    val left: Int? = null,
    val right: Int? = null,
    val case: Int? = null,
    val leftCharging: Boolean = false,
    val rightCharging: Boolean = false,
    val caseCharging: Boolean = false,
) {
    companion object {
        private fun level(raw: Int) = minOf(raw and 0x7F, 100)

        /** Bit 7 = charging. A case value of 0 means "not reported" (case closed / out of range). */
        fun fromBytes(left: Int?, right: Int?, case: Int?) = Battery(
            left = left?.let(::level),
            right = right?.let(::level),
            case = case?.takeIf { (it and 0x7F) > 0 }?.let(::level),
            leftCharging = left != null && left and 0x80 != 0,
            rightCharging = right != null && right and 0x80 != 0,
            caseCharging = case != null && case and 0x80 != 0,
        )

        fun parse(bytes: ByteArray) = fromBytes(
            bytes.getOrNull(0)?.toInt()?.and(0xFF),
            bytes.getOrNull(1)?.toInt()?.and(0xFF),
            bytes.getOrNull(2)?.toInt()?.and(0xFF),
        )
    }
}

/**
 * Opcode 0x17: mode, scene, level. Verified on MeloBuds Pro fw 2.0.6 by readback:
 *  - mode 01 ANC: scene 05 adaptive (level 0), 01 indoor / 02 commuting / 03 noisy (level 0–3), 04 anti-wind
 *  - mode 02 off: 00 00
 *  - mode 03 transparency: sub 00 / 01 (level 0–6), sub 02 (no level)
 * Out-of-range values are reset to 0 by the earbuds, so callers confirm the exact echo.
 */
data class NoiseControl(val mode: Int, val scene: Int, val level: Int) {
    val isOff get() = mode == MODE_OFF
    val isAnc get() = mode == MODE_ANC
    val isTransparency get() = mode == MODE_TRANSPARENCY

    /** Number of strength steps the current mode accepts (0 = none). */
    val levelCount get() = when {
        isAnc && scene in 1..3 -> 4
        isTransparency && scene in 0..1 -> 7
        else -> 0
    }

    fun toBytes() = byteArrayOf(mode.toByte(), scene.toByte(), level.toByte())

    companion object {
        const val MODE_ANC = 0x01
        const val MODE_OFF = 0x02
        const val MODE_TRANSPARENCY = 0x03
        const val SCENE_ADAPTIVE = 0x05
        const val DEFAULT_LEVEL = 0x02

        val OFF = NoiseControl(MODE_OFF, 0, 0)
        val ADAPTIVE = NoiseControl(MODE_ANC, SCENE_ADAPTIVE, 0)
        val TRANSPARENCY = NoiseControl(MODE_TRANSPARENCY, 0x01, 0x04)

        fun parse(p: ByteArray) = if (p.size >= 3) NoiseControl(p.u(0), p.u(1), p.u(2)) else null
    }
}

/** Opcode 0x2C: `state music anc [tone]`; state 01 on, 02 off when writing, 00 reads as off. */
data class WearDetection(val enabled: Boolean, val raw: ByteArray) {
    fun withEnabled(on: Boolean): ByteArray {
        val bytes = raw.copyOf()
        bytes[0] = if (on) 0x01 else 0x02
        if (bytes.size == 4) bytes[3] = if (raw.u(3) == 0x01) 0x01 else 0x02
        return bytes
    }

    override fun equals(other: Any?) = other is WearDetection && enabled == other.enabled && raw.contentEquals(other.raw)
    override fun hashCode() = 31 * enabled.hashCode() + raw.contentHashCode()

    companion object {
        fun parse(p: ByteArray) = if (p.size in 3..4) WearDetection(p.u(0) == 0x01, p.copyOf()) else null
    }
}

/**
 * Touch controls (characteristic 000D): key/action byte pairs, with filler `00 00` pairs. A write is stored
 * at once but the earbuds only load it when they boot, i.e. after going back in the case (MeloBuds Pro
 * fw 2.0.6). Long press is not in this map. Keys and actions follow OpenQCY; `0B` (cycle noise mode)
 * was seen on the Pro.
 */
object Touch {
    data class Gesture(val label: String, val left: Int, val right: Int)

    val GESTURES = listOf(Gesture("Single", 0x01, 0x02), Gesture("Double", 0x03, 0x04), Gesture("Triple", 0x05, 0x06))

    val ACTIONS = listOf(
        0x00 to "None", 0x01 to "Play / pause", 0x02 to "Previous", 0x03 to "Next",
        0x05 to "Volume up", 0x06 to "Volume down", 0x0B to "Noise mode", 0x07 to "Game mode",
        0x04 to "Assistant",
    )

    fun label(action: Int?) = when (action) {
        null -> "—"
        else -> ACTIONS.firstOrNull { it.first == action }?.second ?: "Action %02X".format(action)
    }

    /** Action for [key] in a raw map, or null if the key is absent. */
    fun actionOf(raw: ByteArray, key: Int): Int? {
        for (i in 0 until raw.size - 1 step 2) if (raw.u(i) == key) return raw.u(i + 1)
        return null
    }

    /** The raw map with only [key]'s action changed; null if the key is absent. */
    fun withAction(raw: ByteArray, key: Int, action: Int): ByteArray? {
        for (i in 0 until raw.size - 1 step 2) {
            if (raw.u(i) == key) return raw.copyOf().also { it[i + 1] = action.toByte() }
        }
        return null
    }
}
