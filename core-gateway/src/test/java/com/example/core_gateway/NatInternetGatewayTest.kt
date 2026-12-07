package com.example.core_gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NatInternetGatewayTest {

    @Test
    fun `parseIpv4Header extracts protocol and source and destination IPs`() {
        val gateway = NatInternetGateway()
        val packet = ByteArray(20)
        packet[0] = 0x45.toByte() // IPv4, IHL = 5 (20 bytes)
        packet[2] = 0x00.toByte()
        packet[3] = 20.toByte()
        packet[9] = 17.toByte() // UDP

        // Origem: 10.0.0.2
        packet[12] = 10.toByte()
        packet[13] = 0.toByte()
        packet[14] = 0.toByte()
        packet[15] = 2.toByte()

        // Destino: 8.8.8.8
        packet[16] = 8.toByte()
        packet[17] = 8.toByte()
        packet[18] = 8.toByte()
        packet[19] = 8.toByte()

        val parsed = gateway.parseIpv4Header(packet)
        assertNotNull(parsed)
        assertEquals(4, parsed?.version)
        assertEquals(20, parsed?.headerLengthBytes)
        assertEquals(17, parsed?.protocol)
        assertEquals("10.0.0.2", parsed?.sourceIp)
        assertEquals("8.8.8.8", parsed?.destinationIp)
    }

    @Test
    fun `parseIpv4Header returns null for truncated packet`() {
        val gateway = NatInternetGateway()
        assertNull(gateway.parseIpv4Header(ByteArray(10)))
    }

    @Test
    fun `forwardToInternet does nothing when gateway is inactive`() = runBlocking {
        val gateway = NatInternetGateway()
        gateway.setGatewayActive(false)
        gateway.forwardToInternet(ByteArray(28))
    }
}