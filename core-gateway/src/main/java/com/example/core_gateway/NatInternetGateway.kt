package com.example.core_gateway

import com.example.core_contracts.InternetGatewayPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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

private data class TcpSessionKey(
    val clientIp: String,
    val clientPort: Int,
    val serverIp: String,
    val serverPort: Int
)

private class TcpSession(
    val key: TcpSessionKey,
    val socket: Socket,
    val outputStream: OutputStream,
    val inputStream: InputStream,
    var nextServerSeq: Long,
    var nextClientSeq: Long
)

class NatInternetGateway(
    private val socketProtector: SocketProtector? = null
) : InternetGatewayPort {

    private val gatewayScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tcpSessions = ConcurrentHashMap<TcpSessionKey, TcpSession>()
    private val ipIdentificationCounter = AtomicLong(1000)

    private val _internetResponses = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    override val internetResponses: Flow<ByteArray> = _internetResponses.asSharedFlow()

    override var isGatewayActive: Boolean = false
        private set

    fun setGatewayActive(active: Boolean) {
        isGatewayActive = active
        if (!active) {
            closeAllTcpSessions()
        }
    }

    override suspend fun forwardToInternet(rawIpv4: ByteArray) {
        if (!isGatewayActive) return
        val header = parseIpv4Header(rawIpv4) ?: return

        when (header.protocol) {
            17 -> handleUdpPacket(rawIpv4, header)
            6 -> handleTcpPacket(rawIpv4, header)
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

    private suspend fun handleTcpPacket(rawIpv4: ByteArray, header: Ipv4HeaderInfo) {
        val tcpOffset = header.payloadOffset
        if (rawIpv4.size < tcpOffset + 20) return

        val srcPort = readUint16(rawIpv4, tcpOffset)
        val dstPort = readUint16(rawIpv4, tcpOffset + 2)
        val seqNum = readUint32(rawIpv4, tcpOffset + 4)
        val ackNum = readUint32(rawIpv4, tcpOffset + 8)
        val dataOffsetWords = (rawIpv4[tcpOffset + 12].toInt() ushr 4) and 0x0F
        val tcpHeaderBytes = dataOffsetWords * 4
        if (tcpHeaderBytes < 20 || rawIpv4.size < tcpOffset + tcpHeaderBytes) return

        val flags = rawIpv4[tcpOffset + 13].toInt() and 0xFF
        val isSyn = (flags and 0x02) != 0
        val isAck = (flags and 0x10) != 0
        val isFin = (flags and 0x01) != 0
        val isRst = (flags and 0x04) != 0

        val ipEnd = minOf(rawIpv4.size, header.totalLength)
        val payloadStart = tcpOffset + tcpHeaderBytes
        val payload = if (ipEnd > payloadStart) {
            rawIpv4.copyOfRange(payloadStart, ipEnd)
        } else {
            ByteArray(0)
        }

        val key = TcpSessionKey(
            clientIp = header.sourceIp,
            clientPort = srcPort,
            serverIp = header.destinationIp,
            serverPort = dstPort
        )

        if (isRst) {
            closeTcpSession(key)
            return
        }

        if (isSyn && !isAck) {
            openTcpSession(key, clientInitialSeq = seqNum)
            return
        }

        val session = tcpSessions[key] ?: return

        if (isFin) {
            session.nextClientSeq = (seqNum + 1) and 0xFFFFFFFFL
            sendTcpSegment(
                session = session,
                flags = 0x11, // FIN + ACK
                payload = ByteArray(0)
            )
            closeTcpSession(key)
            return
        }

        if (payload.isNotEmpty()) {
            session.nextClientSeq = (seqNum + payload.size) and 0xFFFFFFFFL
            withContext(Dispatchers.IO) {
                session.outputStream.write(payload)
                session.outputStream.flush()
            }
            sendTcpSegment(
                session = session,
                flags = 0x10, // ACK
                payload = ByteArray(0)
            )
        }
    }

    private suspend fun openTcpSession(key: TcpSessionKey, clientInitialSeq: Long) {
        closeTcpSession(key)

        val socket = withContext(Dispatchers.IO) {
            val s = Socket()
            socketProtector?.protectSocket(s)
            s.tcpNoDelay = true
            s.soTimeout = 5000
            s.connect(InetSocketAddress(key.serverIp, key.serverPort), 4000)
            s
        }

        val serverInitialSeq = 10000L
        val session = TcpSession(
            key = key,
            socket = socket,
            outputStream = socket.getOutputStream(),
            inputStream = socket.getInputStream(),
            nextServerSeq = serverInitialSeq,
            nextClientSeq = (clientInitialSeq + 1) and 0xFFFFFFFFL
        )
        tcpSessions[key] = session

        // Responde SYN + ACK ao cliente virtual
        sendTcpSegment(
            session = session,
            flags = 0x12, // SYN + ACK
            payload = ByteArray(0)
        )
        session.nextServerSeq = (session.nextServerSeq + 1) and 0xFFFFFFFFL

        // Lê respostas do socket real e devolve no Flow IPv4
        gatewayScope.launch {
            val buf = ByteArray(1024)
            try {
                while (isGatewayActive && !session.socket.isClosed) {
                    val read = session.inputStream.read(buf)
                    if (read <= 0) break
                    val chunk = buf.copyOfRange(0, read)
                    sendTcpSegment(
                        session = session,
                        flags = 0x18, // PSH + ACK
                        payload = chunk
                    )
                    session.nextServerSeq = (session.nextServerSeq + read) and 0xFFFFFFFFL
                }
            } catch (_: Exception) {
                // Socket encerrado ou timeout
            } finally {
                closeTcpSession(key)
            }
        }
    }

    private suspend fun sendTcpSegment(
        session: TcpSession,
        flags: Int,
        payload: ByteArray
    ) {
        val tcpHeaderLen = 20
        val tcpTotalLen = tcpHeaderLen + payload.size
        val ipTotalLen = 20 + tcpTotalLen
        val ident = (ipIdentificationCounter.incrementAndGet() and 0xFFFF).toInt()

        val packet = ByteArray(ipTotalLen)
        val buf = ByteBuffer.wrap(packet)

        // Cabeçalho IPv4 (20 bytes)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort(ipTotalLen.toShort())
        buf.putShort(ident.toShort())
        buf.putShort(0x4000.toShort()) // Don't Fragment
        buf.put(64.toByte()) // TTL
        buf.put(6.toByte()) // Protocolo TCP
        buf.putShort(0) // Checksum IPv4 calculado abaixo
        buf.put(ipStringToBytes(session.key.serverIp))
        buf.put(ipStringToBytes(session.key.clientIp))

        // Cabeçalho TCP (20 bytes)
        buf.putShort(session.key.serverPort.toShort())
        buf.putShort(session.key.clientPort.toShort())
        buf.putInt(session.nextServerSeq.toInt())
        buf.putInt(session.nextClientSeq.toInt())
        buf.put(0x50.toByte()) // Data offset = 5 words (20 bytes)
        buf.put(flags.toByte())
        buf.putShort(65535.toShort()) // Window size
        buf.putShort(0) // Checksum TCP calculado abaixo
        buf.putShort(0) // Urgent pointer
        buf.put(payload)

        val ipChecksum = computeIpv4HeaderChecksum(packet, 20)
        packet[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        packet[11] = (ipChecksum and 0xFF).toByte()

        val tcpChecksum = computeTcpChecksum(
            srcIp = ipStringToBytes(session.key.serverIp),
            dstIp = ipStringToBytes(session.key.clientIp),
            tcpSegment = packet,
            tcpOffset = 20,
            tcpLength = tcpTotalLen
        )
        packet[20 + 16] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        packet[20 + 17] = (tcpChecksum and 0xFF).toByte()

        _internetResponses.emit(packet)
    }

    private fun closeTcpSession(key: TcpSessionKey) {
        tcpSessions.remove(key)?.let { session ->
            try {
                session.socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun closeAllTcpSessions() {
        tcpSessions.keys.toList().forEach { closeTcpSession(it) }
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
        val ident = (ipIdentificationCounter.incrementAndGet() and 0xFFFF).toInt()
        val buffer = ByteBuffer.allocate(ipTotalLength)

        // Cabeçalho IPv4 (20 bytes)
        buffer.put(0x45.toByte())
        buffer.put(0x00.toByte())
        buffer.putShort(ipTotalLength.toShort())
        buffer.putShort(ident.toShort())
        buffer.putShort(0x4000.toShort())
        buffer.put(64.toByte())
        buffer.put(17.toByte()) // Protocolo UDP
        buffer.putShort(0)
        buffer.put(ipStringToBytes(srcIp))
        buffer.put(ipStringToBytes(dstIp))

        // Cabeçalho UDP (8 bytes)
        buffer.putShort(srcPort.toShort())
        buffer.putShort(dstPort.toShort())
        buffer.putShort(udpTotalLength.toShort())
        buffer.putShort(0)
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

    private fun computeTcpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        tcpSegment: ByteArray,
        tcpOffset: Int,
        tcpLength: Int
    ): Int {
        var sum = 0

        // Pseudo-header IPv4: srcIp(4) + dstIp(4) + zero(1) + protocol(1=6) + tcpLength(2)
        for (i in 0 until 4 step 2) {
            sum += (((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF))
            sum += (((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF))
        }
        sum += 6
        sum += tcpLength

        var i = tcpOffset
        val end = tcpOffset + tcpLength
        while (i + 1 < end) {
            // Ignora campo de checksum TCP (offsets 16..17 do segmento)
            if (i == tcpOffset + 16) {
                i += 2
                continue
            }
            val word = ((tcpSegment[i].toInt() and 0xFF) shl 8) or (tcpSegment[i + 1].toInt() and 0xFF)
            sum += word
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            i += 2
        }

        if (i < end) {
            val lastByte = (tcpSegment[i].toInt() and 0xFF) shl 8
            sum += lastByte
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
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

    private fun readUint32(data: ByteArray, offset: Int): Long {
        val b0 = (data[offset].toInt() and 0xFF).toLong() shl 24
        val b1 = (data[offset + 1].toInt() and 0xFF).toLong() shl 16
        val b2 = (data[offset + 2].toInt() and 0xFF).toLong() shl 8
        val b3 = (data[offset + 3].toInt() and 0xFF).toLong()
        return b0 or b1 or b2 or b3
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