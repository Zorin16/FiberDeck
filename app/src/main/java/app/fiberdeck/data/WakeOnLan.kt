package app.fiberdeck.data

import app.fiberdeck.router.PanelWrite
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Wake-on-LAN magic packets. Sending is fire-and-forget UDP broadcast:
 * there is no acknowledgement, so results say "sent, cannot confirm the
 * device woke" — never "device is awake".
 */
object WakeOnLan {

    sealed interface Result {
        data class Sent(val detail: String) : Result
        data class Failed(val reason: String) : Result
    }

    /** 6×0xFF followed by the MAC repeated 16 times (102 bytes). */
    fun magicPacket(macAddress: String): ByteArray? {
        val mac = PanelWrite.normalizeMac(macAddress) ?: return null
        val macBytes = mac.split(':').map { it.toInt(16).toByte() }
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (repeat in 0 until 16) {
            for (i in 0 until 6) packet[6 + repeat * 6 + i] = macBytes[i]
        }
        return packet
    }

    /** Subnet broadcast for a /24-style LAN: a.b.c.255. */
    fun subnetBroadcast(ipAddress: String?): String? {
        val parts = ipAddress?.trim()?.split('.') ?: return null
        if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}.255"
    }

    /**
     * Sends the magic packet to the limited broadcast and (when known)
     * the LAN subnet broadcast, on UDP ports 9 and 7, a few times each —
     * sleeping NICs can miss a single packet. [gatewayIp] / [deviceIp]
     * only choose the subnet broadcast address.
     */
    suspend fun wake(
        macAddress: String,
        gatewayIp: String?,
        deviceIp: String?,
    ): Result = withContext(Dispatchers.IO) {
        val packet = magicPacket(macAddress)
            ?: return@withContext Result.Failed(
                "This device has no valid MAC address for Wake-on-LAN.",
            )
        val targets = listOfNotNull(
            "255.255.255.255",
            subnetBroadcast(deviceIp) ?: subnetBroadcast(gatewayIp),
        ).distinct()
        var sent = 0
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                for (target in targets) {
                    val address = InetAddress.getByName(target)
                    for (port in listOf(9, 7)) {
                        repeat(3) {
                            socket.send(DatagramPacket(packet, packet.size, address, port))
                            sent++
                        }
                    }
                }
            }
        } catch (e: IOException) {
            return@withContext Result.Failed(
                "Wake-on-LAN packet could not be sent (${e.message ?: "network error"}). " +
                    "Make sure this phone is on the home Wi-Fi.",
            )
        }
        Result.Sent(
            "Wake-on-LAN magic packet sent ($sent broadcasts to " +
                "${targets.joinToString(", ")}, ports 9 and 7). Waking " +
                "cannot be confirmed from here — the device must have " +
                "Wake-on-LAN enabled and usually must be wired by LAN " +
                "cable; give it a few seconds and refresh.",
        )
    }
}
