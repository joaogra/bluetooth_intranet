package com.example.core_network

import com.example.core_contracts.InternetGatewayPort
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.ReceivedBluetoothFrame
import com.example.core_contracts.StarBluetoothTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Simula o meio físico Bluetooth em estrela conectando um Gateway a múltiplos Clientes na RAM.
 */
class FakeStarBluetoothBus {
    private val nodes = mutableMapOf<String, FakeBluetoothNodeTransport>()

    fun registerNode(virtualIp: String): FakeBluetoothNodeTransport {
        val transport = FakeBluetoothNodeTransport(virtualIp, this)
        nodes[virtualIp] = transport
        return transport
    }

    suspend fun deliver(senderIp: String, targetIp: String, rawFrame: ByteArray): Boolean {
        val receiver = nodes[targetIp] ?: return false
        receiver.pushIncomingFrame(ReceivedBluetoothFrame(senderVirtualIp = senderIp, payload = rawFrame))
        return true
    }
}

class FakeBluetoothNodeTransport(
    private val ownerIp: String,
    private val bus: FakeStarBluetoothBus
) : StarBluetoothTransport {

    private val _connectedIps = MutableStateFlow<Set<String>>(emptySet())
    override val connectedIps: StateFlow<Set<String>> = _connectedIps

    private val _receivedFrames = MutableSharedFlow<ReceivedBluetoothFrame>(extraBufferCapacity = 64)
    override val receivedFrames: Flow<ReceivedBluetoothFrame> = _receivedFrames.asSharedFlow()

    override suspend fun sendFrame(targetVirtualIp: String, frame: ByteArray): Boolean {
        return bus.deliver(senderIp = ownerIp, targetIp = targetVirtualIp, rawFrame = frame)
    }

    suspend fun pushIncomingFrame(frame: ReceivedBluetoothFrame) {
        _receivedFrames.emit(frame)
    }
}

/**
 * Simula o módulo :core-gateway (NAT + Internet) para validar o fluxo de ida e volta.
 */
class FakeInternetGateway : InternetGatewayPort {
    override val isGatewayActive: Boolean = true

    val forwardedToInternet = mutableListOf<ByteArray>()

    private val _internetResponses = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val internetResponses: Flow<ByteArray> = _internetResponses.asSharedFlow()

    override suspend fun forwardToInternet(rawIpv4Packet: ByteArray) {
        forwardedToInternet.add(rawIpv4Packet)
    }

    suspend fun simulateResponseFromInternet(rawIpv4Response: ByteArray) {
        _internetResponses.emit(rawIpv4Response)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StarRouterEngineTest {

    /**
     * Função auxiliar que constrói um pacote IPv4 cru válido de 24 bytes (20B cabeçalho + 4B dados).
     */
    private fun buildDummyIpv4Packet(srcIp: String, dstIp: String, payloadText: String = "PING"): ByteArray {
        val payloadBytes = payloadText.encodeToByteArray()
        val totalLength = 20 + payloadBytes.size
        val packet = ByteArray(totalLength)

        packet[0] = 0x45.toByte() // Versão 4, IHL 5 (20 bytes)
        packet[2] = ((totalLength ushr 8) and 0xFF).toByte()
        packet[3] = (totalLength and 0xFF).toByte()
        packet[8] = 64.toByte()   // TTL = 64
        packet[9] = 1.toByte()    // Protocolo ICMP (1)

        Ipv4Inspector.ipStringToBytes(srcIp).copyInto(packet, destinationOffset = 12)
        Ipv4Inspector.ipStringToBytes(dstIp).copyInto(packet, destinationOffset = 16)
        payloadBytes.copyInto(packet, destinationOffset = 20)

        return packet
    }

    @Test
    fun `deve inspecionar cabecalho IPv4 e realizar encode e decode do quadro sem perdas`() {
        val rawIpv4 = buildDummyIpv4Packet(srcIp = "10.0.0.2", dstIp = "8.8.8.8")

        val header = Ipv4Inspector.inspect(rawIpv4)
        assertNotNull(header)
        assertEquals(4, header.version)
        assertEquals(20, header.headerLengthBytes)
        assertEquals("10.0.0.2", header.sourceIp)
        assertEquals("8.8.8.8", header.destinationIp)

        val originalFrame = OverlayFrame(
            type = FrameType.IPV4_DATA,
            sourceVirtualIp = "10.0.0.2",
            destinationVirtualIp = "10.0.0.1",
            payload = rawIpv4
        )

        val encoded = OverlayFrameCodec.encode(originalFrame)
        assertEquals(OverlayFrameCodec.HEADER_SIZE + rawIpv4.size, encoded.size)

        val decoded = OverlayFrameCodec.decode(encoded)
        assertEquals(originalFrame, decoded)

        // Valida rejeição de quadro truncado
        assertNull(OverlayFrameCodec.decode(byteArrayOf(0x01, 0x0A)))
    }

    @Test
    fun `deve rotear pacote de Cliente para Internet via Gateway e devolver a resposta`() = runTest(UnconfinedTestDispatcher()) {
        val bus = FakeStarBluetoothBus()
        val gatewayIp = NetworkConstants.GATEWAY_VIRTUAL_IP // "10.0.0.1"
        val clientIp = "10.0.0.2"

        val fakeGatewayNat = FakeInternetGateway()
        val gatewayRouter = StarRouterEngine(
            localVirtualIp = gatewayIp,
            bluetoothTransport = bus.registerNode(gatewayIp),
            gatewayPort = fakeGatewayNat,
            scope = backgroundScope
        )
        val clientRouter = StarRouterEngine(
            localVirtualIp = clientIp,
            bluetoothTransport = bus.registerNode(clientIp),
            gatewayPort = null,
            scope = backgroundScope
        )

        gatewayRouter.start()
        clientRouter.start()

        // 1. Cliente envia pacote para 8.8.8.8
        val requestPacket = buildDummyIpv4Packet(srcIp = clientIp, dstIp = "8.8.8.8", payloadText = "REQ!")
        clientRouter.onOutBoundIpPacket(requestPacket)
        advanceUntilIdle()

        // Verifica se o pacote atravessou o Bluetooth e chegou no NAT do Gateway
        assertEquals(1, fakeGatewayNat.forwardedToInternet.size)
        assertContentEquals(requestPacket, fakeGatewayNat.forwardedToInternet.first())

        // 2. Internet responde para o IP virtual do Cliente (10.0.0.2)
        val responsePacket = buildDummyIpv4Packet(srcIp = "8.8.8.8", dstIp = clientIp, payloadText = "PONG")
        var receivedByClientOs: ByteArray? = null
        val collectJob = launch {
            receivedByClientOs = clientRouter.inboundIpPackets.first()
        }
        advanceUntilIdle()

        fakeGatewayNat.simulateResponseFromInternet(responsePacket)
        advanceUntilIdle()
        collectJob.join()

        assertNotNull(receivedByClientOs)
        assertContentEquals(responsePacket, receivedByClientOs)
    }

    @Test
    fun `deve rotear pacote intranet entre dois Clientes passando pelo Gateway`() = runTest(UnconfinedTestDispatcher()) {
        val bus = FakeStarBluetoothBus()
        val gatewayIp = NetworkConstants.GATEWAY_VIRTUAL_IP
        val clientAIp = "10.0.0.2"
        val clientBIp = "10.0.0.3"

        val gatewayRouter = StarRouterEngine(gatewayIp, bus.registerNode(gatewayIp), FakeInternetGateway(), backgroundScope)
        val clientARouter = StarRouterEngine(clientAIp, bus.registerNode(clientAIp), null, backgroundScope)
        val clientBRouter = StarRouterEngine(clientBIp, bus.registerNode(clientBIp), null, backgroundScope)

        gatewayRouter.start()
        clientARouter.start()
        clientBRouter.start()

        var receivedByClientB: ByteArray? = null
        val collectJob = launch {
            receivedByClientB = clientBRouter.inboundIpPackets.first()
        }
        advanceUntilIdle()

        // Cliente A manda pacote diretamente para o IP do Cliente B
        val intranetPacket = buildDummyIpv4Packet(srcIp = clientAIp, dstIp = clientBIp, payloadText = "OLA!")
        clientARouter.onOutBoundIpPacket(intranetPacket)
        advanceUntilIdle()
        collectJob.join()

        assertNotNull(receivedByClientB)
        assertContentEquals(intranetPacket, receivedByClientB)
    }
}