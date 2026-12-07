package com.example.core_gateway

import com.example.core_contracts.InternetGatewayPort
import com.example.core_contracts.NetworkConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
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
interface SocketProtector {
    fun protectSocket(socket: Socket): Boolean
    fun protectDatagram(socket: DatagramSocket): Boolean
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
) {
    val stateLock = Any()
    val writeLock = Any()
}

class NatInternetGateway(
    private val socketProtector: SocketProtector? = null
) : InternetGatewayPort {

    private val gatewayJob = SupervisorJob()
    private val gatewayScope = CoroutineScope(gatewayJob + Dispatchers.IO)
    private val tcpSessions = ConcurrentHashMap<TcpSessionKey, TcpSession>()
    private val openingSessions = ConcurrentHashMap.newKeySet<TcpSessionKey>()
    private val ipIdentificationCounter = AtomicLong(1000)

    private val _internetResponses = MutableSharedFlow<ByteArray>(extraBufferCapacity = 256)
    override val internetResponses: Flow<ByteArray> = _internetResponses.asSharedFlow()

    @Volatile
    override var isGatewayActive: Boolean = false
        private set

    fun setGatewayActive(active: Boolean) {
        isGatewayActive = active
        if (!active) {
            gatewayJob.cancelChildren()
            openingSessions.clear()
            closeAllTcpSessions()
        }
    }

    override suspend fun forwardToInternet(rawIpv4: ByteArray) {
        if (!isGatewayActive) return
        val header = parseIpv4Header(rawIpv4) ?: return

        when (header.protocol) {
            17 -> {
                // Copia o pacote antes de despachar para evitar mutação externa.
                val packetCopy = rawIpv4.copyOf()
                gatewayScope.launch {
                    handleUdpPacket(packetCopy, header)
                }
            }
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

        val responsePayload = try {
            withContext(Dispatchers.IO) {
                DatagramSocket().use { socket ->
                    socketProtector?.protectDatagram(socket)
                    socket.soTimeout = UDP_TIMEOUT_MS

                    val targetAddress = InetAddress.getByName(header.destinationIp)
                    val outPacket = DatagramPacket(udpPayload, udpPayload.size, targetAddress, dstPort)
                    socket.send(outPacket)

                    val buffer = ByteArray(1500)
                    val inPacket = DatagramPacket(buffer, buffer.size)
                    socket.receive(inPacket)

                    inPacket.data.copyOfRange(0, inPacket.length)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Timeout DNS/UDP ou rede indisponível: descarta apenas esta requisição.
            return
        }

        if (!isGatewayActive) return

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
        val dataOffsetWords = (rawIpv4[tcpOffset + 12].toInt() ushr 4) and 0x0F
        val tcpHeaderBytes = dataOffsetWords * 4
        if (tcpHeaderBytes < 20 || rawIpv4.size < tcpOffset + tcpHeaderBytes) return

        val flags = rawIpv4[tcpOffset + 13].toInt() and 0xFF
        val isSyn = (flags and FLAG_SYN) != 0
        val isAck = (flags and FLAG_ACK) != 0
        val isFin = (flags and FLAG_FIN) != 0
        val isRst = (flags and FLAG_RST) != 0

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
            openingSessions.remove(key)
            closeTcpSession(key)
            return
        }

        if (isSyn && !isAck) {
            // Evita abrir conexões duplicadas caso o cliente retransmita SYN.
            if (!openingSessions.add(key)) return
            gatewayScope.launch {
                openTcpSession(key, clientInitialSeq = seqNum)
            }
            return
        }

        val session = tcpSessions[key] ?: return

        if (isFin) {
            val (serverSeq, clientAck) = synchronized(session.stateLock) {
                session.nextClientSeq = (seqNum + payload.size + 1) and 0xFFFFFFFFL
                val sSeq = session.nextServerSeq
                session.nextServerSeq = (sSeq + 1) and 0xFFFFFFFFL
                sSeq to session.nextClientSeq
            }
            sendTcpSegment(
                key = key,
                serverSeq = serverSeq,
                clientAck = clientAck,
                flags = FLAG_FIN or FLAG_ACK,
                payload = ByteArray(0)
            )
            closeTcpSession(key)
            return
        }

        if (payload.isNotEmpty()) {
            val shouldWrite = synchronized(session.stateLock) {
                if (seqNum == session.nextClientSeq) {
                    session.nextClientSeq = (seqNum + payload.size) and 0xFFFFFFFFL
                    true
                } else {
                    false
                }
            }

            if (shouldWrite) {
                try {
                    withContext(Dispatchers.IO) {
                        synchronized(session.writeLock) {
                            session.outputStream.write(payload)
                            session.outputStream.flush()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    val (serverSeq, clientAck) = synchronized(session.stateLock) {
                        session.nextServerSeq to session.nextClientSeq
                    }
                    sendTcpSegment(
                        key = key,
                        serverSeq = serverSeq,
                        clientAck = clientAck,
                        flags = FLAG_RST or FLAG_ACK,
                        payload = ByteArray(0)
                    )
                    closeTcpSession(key)
                    return
                }
            }

            val (serverSeq, clientAck) = synchronized(session.stateLock) {
                session.nextServerSeq to session.nextClientSeq
            }
            sendTcpSegment(
                key = key,
                serverSeq = serverSeq,
                clientAck = clientAck,
                flags = FLAG_ACK,
                payload = ByteArray(0)
            )
        }
    }

    private suspend fun openTcpSession(key: TcpSessionKey, clientInitialSeq: Long) {
        try {
            closeTcpSession(key)

            val socket = try {
                withContext(Dispatchers.IO) {
                    val s = Socket()
                    socketProtector?.protectSocket(s)
                    s.tcpNoDelay = true
                    s.soTimeout = TCP_READ_TIMEOUT_MS
                    s.connect(InetSocketAddress(key.serverIp, key.serverPort), TCP_CONNECT_TIMEOUT_MS)
                    s
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                sendTcpSegment(
                    key = key,
                    serverSeq = 0L,
                    clientAck = (clientInitialSeq + 1) and 0xFFFFFFFFL,
                    flags = FLAG_RST or FLAG_ACK,
                    payload = ByteArray(0)
                )
                return
            }

            if (!isGatewayActive) {
                runCatching { socket.close() }
                return
            }

            val serverInitialSeq = 10000L
            val session = TcpSession(
                key = key,
                socket = socket,
                outputStream = socket.getOutputStream(),
                inputStream = socket.getInputStream(),
                nextServerSeq = (serverInitialSeq + 1) and 0xFFFFFFFFL,
                nextClientSeq = (clientInitialSeq + 1) and 0xFFFFFFFFL
            )
            tcpSessions[key] = session

            // Responde SYN + ACK ao cliente virtual
            sendTcpSegment(
                key = key,
                serverSeq = serverInitialSeq,
                clientAck = session.nextClientSeq,
                flags = FLAG_SYN or FLAG_ACK,
                payload = ByteArray(0)
            )

            // Lê respostas do socket real respeitando o MTU virtual (512 bytes).
            gatewayScope.launch {
                val buf = ByteArray(MAX_TCP_PAYLOAD_BYTES)
                var cleanEof = false
                try {
                    while (isGatewayActive && !session.socket.isClosed) {
                        val read = session.inputStream.read(buf)
                        if (read < 0) {
                            cleanEof = true
                            break
                        }
                        if (read == 0) continue

                        val chunk = buf.copyOfRange(0, read)
                        val (serverSeq, clientAck) = synchronized(session.stateLock) {
                            val sSeq = session.nextServerSeq
                            session.nextServerSeq = (sSeq + read) and 0xFFFFFFFFL
                            sSeq to session.nextClientSeq
                        }
                        sendTcpSegment(
                            key = key,
                            serverSeq = serverSeq,
                            clientAck = clientAck,
                            flags = FLAG_PSH or FLAG_ACK,
                            payload = chunk
                        )
                    }
                } catch (_: Exception) {
                    // Socket encerrado ou timeout
                } finally {
                    if (cleanEof && isGatewayActive && tcpSessions[key] === session) {
                        val (serverSeq, clientAck) = synchronized(session.stateLock) {
                            val sSeq = session.nextServerSeq
                            session.nextServerSeq = (sSeq + 1) and 0xFFFFFFFFL
                            sSeq to session.nextClientSeq
                        }
                        runCatching {
                            sendTcpSegment(
                                key = key,
                                serverSeq = serverSeq,
                                clientAck = clientAck,
                                flags = FLAG_FIN or FLAG_ACK,
                                payload = ByteArray(0)
                            )
                        }
                    }
                    closeTcpSession(key)
                }
            }
        } finally {
            openingSessions.remove(key)
        }
    }

    private suspend fun sendTcpSegment(
        key: TcpSessionKey,
        serverSeq: Long,
        clientAck: Long,
        flags: Int,
        payload: ByteArray
    ) {
        val packet = buildIpv4TcpSegment(
            srcIp = key.serverIp,
            dstIp = key.clientIp,
            srcPort = key.serverPort,
            dstPort = key.clientPort,
            seqNum = serverSeq,
            ackNum = clientAck,
            flags = flags,
            payload = payload
        )
        _internetResponses.emit(packet)
    }

    internal fun buildIpv4TcpSegment(
        srcIp: String,
        dstIp: String,
        srcPort: Int,
        dstPort: Int,
        seqNum: Long,
        ackNum: Long,
        flags: Int,
        payload: ByteArray
    ): ByteArray {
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
        val srcIpBytes = ipStringToBytes(srcIp)
        val dstIpBytes = ipStringToBytes(dstIp)
        buf.put(srcIpBytes)
        buf.put(dstIpBytes)

        // Cabeçalho TCP (20 bytes)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seqNum.toInt())
        buf.putInt(ackNum.toInt())
        buf.put(0x50.toByte()) // Data offset = 5 words (20 bytes)
        buf.put(flags.toByte())
        buf.putShort(65535.toShort()) // Window size
        buf.putShort(0) // Checksum TCP calculado abaixo
        buf.putShort(0) // Urgent pointer
        buf.put(payload)

        val ipChecksum = computeIpv4HeaderChecksum(packet, 20)
        packet[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        packet[11] = (ipChecksum and 0xFF).toByte()

        val tcpChecksum = computeTransportChecksum(
            srcIp = srcIpBytes,
            dstIp = dstIpBytes,
            protocol = 6,
            segment = packet,
            segmentOffset = 20,
            segmentLength = tcpTotalLen,
            checksumFieldRelativeOffset = 16
        )
        packet[20 + 16] = ((tcpChecksum ushr 8) and 0xFF).toByte()
        packet[20 + 17] = (tcpChecksum and 0xFF).toByte()

        return packet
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

    internal fun buildIpv4UdpReply(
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

        val srcIpBytes = ipStringToBytes(srcIp)
        val dstIpBytes = ipStringToBytes(dstIp)

        // Cabeçalho IPv4 (20 bytes)
        buffer.put(0x45.toByte())
        buffer.put(0x00.toByte())
        buffer.putShort(ipTotalLength.toShort())
        buffer.putShort(ident.toShort())
        buffer.putShort(0x4000.toShort())
        buffer.put(64.toByte())
        buffer.put(17.toByte()) // Protocolo UDP
        buffer.putShort(0)
        buffer.put(srcIpBytes)
        buffer.put(dstIpBytes)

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

        val rawUdpChecksum = computeTransportChecksum(
            srcIp = srcIpBytes,
            dstIp = dstIpBytes,
            protocol = 17,
            segment = packet,
            segmentOffset = 20,
            segmentLength = udpTotalLength,
            checksumFieldRelativeOffset = 6
        )
        val udpChecksum = if (rawUdpChecksum == 0) 0xFFFF else rawUdpChecksum
        packet[20 + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        packet[20 + 7] = (udpChecksum and 0xFF).toByte()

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

    private fun computeTransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        segment: ByteArray,
        segmentOffset: Int,
        segmentLength: Int,
        checksumFieldRelativeOffset: Int
    ): Int {
        var sum = 0

        // Pseudo-header IPv4: srcIp(4) + dstIp(4) + zero(1) + protocol(1) + segmentLength(2)
        for (i in 0 until 4 step 2) {
            sum += (((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF))
            sum += (((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF))
        }
        sum += protocol
        sum += segmentLength

        var i = segmentOffset
        val end = segmentOffset + segmentLength
        val checksumOffset = segmentOffset + checksumFieldRelativeOffset
        while (i + 1 < end) {
            if (i == checksumOffset) {
                i += 2
                continue
            }
            val word = ((segment[i].toInt() and 0xFF) shl 8) or (segment[i + 1].toInt() and 0xFF)
            sum += word
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            i += 2
        }

        if (i < end) {
            val lastByte = (segment[i].toInt() and 0xFF) shl 8
            sum += lastByte
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
        }

        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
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

    companion object {
        private const val IPV4_HEADER_SIZE = 20
        private const val TCP_HEADER_SIZE = 20
        internal const val MAX_TCP_PAYLOAD_BYTES =
            NetworkConstants.VIRTUAL_MTU - IPV4_HEADER_SIZE - TCP_HEADER_SIZE

        private const val UDP_TIMEOUT_MS = 3_000
        private const val TCP_CONNECT_TIMEOUT_MS = 4_000
        private const val TCP_READ_TIMEOUT_MS = 60_000

        private const val FLAG_FIN = 0x01
        private const val FLAG_SYN = 0x02
        private const val FLAG_RST = 0x04
        private const val FLAG_PSH = 0x08
        private const val FLAG_ACK = 0x10
    }
}
