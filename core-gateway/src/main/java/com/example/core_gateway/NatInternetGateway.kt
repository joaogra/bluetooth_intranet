package com.example.core_gateway

import com.example.core_contracts.InternetGatewayPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer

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
    val totalLength: Int,
    val identification: Int,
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
            17 -> handleUdpPacket(rawIpv4, header) // UDP (ex.: DNS porta 53)
            6 -> {
                // Próximo commit: encaminhar TCP (ex.: HTTP/HTTPS portas 80/443)
            }
        }
    }

    private suspend fun handleUdpPacket(rawIpv4: ByteArray, header: Ipv4HeaderInfo) {
        val udpOffset = header.payloadOffset
        if (rawIpv4.size < udpOffset + 8) return

        val srcPort = readUint16(rawIpv4, udpOffset)
        val dstPort = readUint16(rawIpv4, udpOffset + 2)
        val udpLength = readUint16(rawIpv4, udpOffset + 4)
        val dataOffset = udpOffset + 8
        val dataEnd = minOf(rawIpv4.size, udpOffset + udpLength)
        if (dataEnd < dataOffset) return

        val udpPayload = rawIpv4.copyOfRange(dataOffset, dataEnd)

        val responsePayload = withContext(Dispatchers.IO) {
            DatagramSocket().use { socket ->
                socketProtector?.protectDatagram(socket)
                socket.soTimeout = 3000

                val targetAddress = InetAddress.getByName(header.destinationIp)
                val outPacket = DatagramPacket(udpPayload, udpPayload.size, targetAddress, dstPort)
                socket.send(outPacket)

                val buffer = ByteArray(1500)
                val inPacket = DatagramPacket(buffer, buffer.size)
                socket.receive(inPacket)

                inPacket.data.copyOfRange(0, inPacket.length)
            }
        }

        val replyIpv4 = buildIpv4UdpReply(
            srcIp = header.destinationIp,
            dstIp = header.sourceIp,
            srcPort = dstPort,
            dstPort = srcPort,
            udpData = responsePayload
        )
        _internetResponses.emit(replyIpv4)
    }

    private fun buildIpv4UdpReply(
        srcIp: String,
        dstIp: String,
        srcPort: Int,
        dstPort: Int,
        udpData: ByteArray
    ): ByteArray {
        val udpTotalLength = 8 + udpData.size
        val ipTotalLength = 20 + udpTotalLength
        val buffer = ByteBuffer.allocate(ipTotalLength)

        // Cabeçalho IPv4 (20 bytes, IHL = 5, versão = 4)
        buffer.put(0x45.toByte())
        buffer.put(0x00.toByte())
        buffer.putShort(ipTotalLength.toShort())
        buffer.putShort(0)
        buffer.putShort(0x4000.toShort()) // Don't Fragment
        buffer.put(64.toByte()) // TTL
        buffer.put(17.toByte()) // Protocolo UDP
        buffer.putShort(0) // Checksum preenchido abaixo
        buffer.put(ipStringToBytes(srcIp))
        buffer.put(ipStringToBytes(dstIp))

        // Cabeçalho UDP (8 bytes)
        buffer.putShort(srcPort.toShort())
        buffer.putShort(dstPort.toShort())
        buffer.putShort(udpTotalLength.toShort())
        buffer.putShort(0) // Checksum UDP opcional em IPv4 (0 = não calculado)
        buffer.put(udpData)

        val packet = buffer.array()
        val ipChecksum = computeIpv4HeaderChecksum(packet, 20)
        packet[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        packet[11] = (ipChecksum and 0xFF).toByte()

        return packet
    }

    private fun computeIpv4HeaderChecksum(header: ByteArray, length: Int): Int {
        var sum = 0
        var i = 0
        while (i < length) {
            if (i == 10) {
                i += 2
                continue
            }
            val word = ((header[i].toInt() and 0xFF) shl 8) or (header[i + 1].toInt() and 0xFF)
            sum += word
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            i += 2
        }
        return sum.inv() and 0xFFFF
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

        val totalLength = readUint16(packet, 2)
        val identification = readUint16(packet, 4)
        val protocol = packet[9].toInt() and 0xFF
        val sourceIp = formatIp(packet, 12)
        val destinationIp = formatIp(packet, 16)

        return Ipv4HeaderInfo(
            version = version,
            headerLengthBytes = headerLengthBytes,
            totalLength = totalLength,
            identification = identification,
            protocol = protocol,
            sourceIp = sourceIp,
            destinationIp = destinationIp,
            payloadOffset = headerLengthBytes
        )
    }

    private fun readUint16(data: ByteArray, offset: Int): Int {
        val hi = data[offset].toInt() and 0xFF
        val lo = data[offset + 1].toInt() and 0xFF
        return (hi shl 8) or lo
    }

    private fun ipStringToBytes(ip: String): ByteArray {
        val parts = ip.split(".")
        return ByteArray(4) { idx -> parts[idx].toInt().toByte() }
    }

    private fun formatIp(packet: ByteArray, offset: Int): String {
        val b0 = packet[offset].toInt() and 0xFF
        val b1 = packet[offset + 1].toInt() and 0xFF
        val b2 = packet[offset + 2].toInt() and 0xFF
        val b3 = packet[offset + 3].toInt() and 0xFF
        return "$b0.$b1.$b2.$b3"
    }
}