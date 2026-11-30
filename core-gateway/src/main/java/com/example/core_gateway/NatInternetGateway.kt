package com.example.core_gateway

import com.example.core_contracts.InternetGatewayPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.net.DatagramSocket
import java.net.Socket

/**
 * Callback para proteger sockets externos contra loop na interface VpnService.
 */
fun interface SocketProtector {
    fun protectSocket(socket: Socket): Boolean
    fun protectDatagram(socket: DatagramSocket): Boolean = false
}

data class Ipv4HeaderInfo(
    val version: Int,
    val headerLengthBytes: Int,
    val protocol: Int,
    val sourceIp: String,
    val destinationIp: String,
    val payloadOffset: Int
)

class NatInternetGateway(
    private val socketProtector: SocketProtector? = null
) : InternetGatewayPort {

    private val _internetResponses = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val internetResponses: Flow<ByteArray> = _internetResponses.asSharedFlow()

    override var isGatewayActive: Boolean = false
        private set

    fun setGatewayActive(active: Boolean) {
        isGatewayActive = active
    }

    override suspend fun forwardToInternet(rawIpv4: ByteArray) {
        if (!isGatewayActive) return
        val header = parseIpv4Header(rawIpv4) ?: return

        when (header.protocol) {
            17 -> {
                // Próximo passo: encaminhar UDP (ex.: DNS porta 53)
            }
            6 -> {
                // Próximo passo: encaminhar TCP (ex.: HTTP/HTTPS portas 80/443)
            }
        }
    }

    fun parseIpv4Header(packet: ByteArray): Ipv4HeaderInfo? {
        if (packet.size < 20) return null

        val firstByte = packet[0].toInt() and 0xFF
        val version = firstByte ushr 4
        val ihlWords = firstByte and 0x0F
        val headerLengthBytes = ihlWords * 4

        if (version != 4 || headerLengthBytes < 20 || packet.size < headerLengthBytes) {
            return null
        }

        val protocol = packet[9].toInt() and 0xFF
        val sourceIp = formatIp(packet, 12)
        val destinationIp = formatIp(packet, 16)

        return Ipv4HeaderInfo(
            version = version,
            headerLengthBytes = headerLengthBytes,
            protocol = protocol,
            sourceIp = sourceIp,
            destinationIp = destinationIp,
            payloadOffset = headerLengthBytes
        )
    }

    private fun formatIp(packet: ByteArray, offset: Int): String {
        val b0 = packet[offset].toInt() and 0xFF
        val b1 = packet[offset + 1].toInt() and 0xFF
        val b2 = packet[offset + 2].toInt() and 0xFF
        val b3 = packet[offset + 3].toInt() and 0xFF
        return "$b0.$b1.$b2.$b3"
    }
}