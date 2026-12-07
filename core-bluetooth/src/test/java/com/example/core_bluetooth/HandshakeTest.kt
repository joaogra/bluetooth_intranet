package com.example.core_bluetooth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Simula o handshake sem Bluetooth: o Gateway escreve num "fio" em memória
 * e o cliente lê desse mesmo fio.
 */
class HandshakeTest {

    /** Executa [gatewaySide] escrevendo no fio e devolve um leitor para o cliente. */
    private fun wire(gatewaySide: (FrameWriter) -> Unit): FrameReader {
        val bytes = ByteArrayOutputStream()
        gatewaySide(FrameWriter(bytes))
        return FrameReader(ByteArrayInputStream(bytes.toByteArray()))
    }

    @Test
    fun `cliente recebe o IP atribuido pelo gateway`() {
        val reader = wire { Handshake.sendAssignment(it, "10.0.0.2") }

        assertEquals("10.0.0.2", Handshake.awaitAssignment(reader))
    }

    @Test
    fun `IP com byte acima de 127 nao vira negativo`() {
        val reader = wire { Handshake.sendAssignment(it, "10.0.0.200") }

        assertEquals("10.0.0.200", Handshake.awaitAssignment(reader))
    }

    @Test
    fun `rede cheia gera GatewayRejectedException`() {
        val reader = wire { Handshake.sendRejection(it) }

        assertThrows(GatewayRejectedException::class.java) { Handshake.awaitAssignment(reader) }
    }

    @Test
    fun `primeiro quadro fora do protocolo gera IOException`() {
        val reader = wire { it.writeFrame(byteArrayOf(0x45, 0x00, 0x00)) } // parece um pacote IP

        assertThrows(IOException::class.java) { Handshake.awaitAssignment(reader) }
    }

    @Test
    fun `gateway caiu antes do handshake gera IOException`() {
        val reader = wire { /* não escreve nada */ }

        assertThrows(IOException::class.java) { Handshake.awaitAssignment(reader) }
    }

    @Test
    fun `conversao de IP para bytes e de volta`() {
        assertArrayEquals(byteArrayOf(10, 0, 0, 2), Ipv4.toBytes("10.0.0.2"))
        assertEquals("192.168.0.255", Ipv4.fromBytes(Ipv4.toBytes("192.168.0.255")))
    }

    @Test
    fun `IP mal formado e rejeitado`() {
        listOf("10.0.0", "10.0.0.256", "a.b.c.d", "10.0.0.-1").forEach { ip ->
            assertThrows(IllegalArgumentException::class.java) { Ipv4.toBytes(ip) }
        }
    }
}
