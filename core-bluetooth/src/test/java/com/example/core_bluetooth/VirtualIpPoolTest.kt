package com.example.core_bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VirtualIpPoolTest {

    @Test
    fun `primeiro cliente recebe 10_0_0_2 e o seguinte 10_0_0_3`() {
        val pool = VirtualIpPool()

        assertEquals("10.0.0.2", pool.allocate())
        assertEquals("10.0.0.3", pool.allocate())
    }

    @Test
    fun `IP liberado e reaproveitado (o menor livre primeiro)`() {
        val pool = VirtualIpPool()
        pool.allocate() // .2
        pool.allocate() // .3
        pool.allocate() // .4

        pool.release("10.0.0.3") // cliente do .3 saiu

        assertEquals("10.0.0.3", pool.allocate())
        assertEquals("10.0.0.5", pool.allocate())
    }

    @Test
    fun `oitavo cliente e recusado (limite da piconet)`() {
        val pool = VirtualIpPool()
        repeat(7) { pool.allocate() }

        assertNull(pool.allocate())
    }

    @Test
    fun `faixa termina em 254 (255 e broadcast)`() {
        val pool = VirtualIpPool(maxClients = 1000) // sem limite de piconet
        val ips = generateSequence { pool.allocate() }.toList() // aloca até dar null

        assertEquals(253, ips.size) // 2..254
        assertEquals("10.0.0.254", ips.last())
    }

    @Test
    fun `liberar IP desconhecido nao quebra nada`() {
        val pool = VirtualIpPool()
        pool.release("lixo")
        pool.release("10.0.0.99")

        assertEquals("10.0.0.2", pool.allocate())
    }

    @Test
    fun `reset libera tudo`() {
        val pool = VirtualIpPool()
        repeat(7) { pool.allocate() }
        pool.reset()

        assertEquals("10.0.0.2", pool.allocate())
    }
}
