package com.example.core_bluetooth

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Testes do framer que rodam no PC (JUnit), sem celular.
 *
 * Truque: em vez de um socket Bluetooth de verdade, usamos streams em memória.
 * - ByteArrayOutputStream = um "socket" que guarda tudo o que foi escrito.
 * - ByteArrayInputStream  = um "socket" que entrega bytes já prontos.
 * O framer só conhece InputStream/OutputStream, então não percebe a diferença.
 *
 * Para rodar: clique na setinha verde ao lado de `class StreamFramerTest`
 * no Android Studio.
 */
class StreamFramerTest {

    /** Escreve vários quadros num "socket falso" e devolve os bytes brutos. */
    private fun encode(vararg frames: ByteArray): ByteArray {
        // `vararg` = aceita qualquer número de argumentos: encode(a), encode(a, b, c)...
        val wire = ByteArrayOutputStream()
        val writer = FrameWriter(wire)
        frames.forEach { writer.writeFrame(it) }
        return wire.toByteArray()
    }

    @Test
    fun `um quadro vai e volta igual`() {
        // Kotlin permite nomes de teste com espaços entre crases ``.
        val original = byteArrayOf(0x45, 0x00, 0x01, 0x02) // começo de um pacote IPv4
        val reader = FrameReader(ByteArrayInputStream(encode(original)))

        assertArrayEquals(original, reader.readFrame())
    }

    @Test
    fun `prefixo tem 2 bytes em big-endian`() {
        val wire = encode(ByteArray(300)) // 300 = 0x012C

        assertEquals(2 + 300, wire.size)
        assertEquals(0x01.toByte(), wire[0]) // byte mais significativo primeiro
        assertEquals(0x2C.toByte(), wire[1])
    }

    @Test
    fun `quadros grudados no stream sao separados corretamente (juncao)`() {
        val a = ByteArray(300) { 1 } // array de 300 posições, todas com valor 1
        val b = ByteArray(200) { 2 }
        val c = ByteArray(521) { 3 } // maior quadro real: MTU 512 + cabeçalho 9

        // Os três chegam num único bloco contínuo de bytes.
        val reader = FrameReader(ByteArrayInputStream(encode(a, b, c)))

        assertArrayEquals(a, reader.readFrame())
        assertArrayEquals(b, reader.readFrame())
        assertArrayEquals(c, reader.readFrame())
    }

    @Test
    fun `quadro chegando 1 byte por vez e remontado (fragmentacao)`() {
        val original = ByteArray(521) { (it % 256).toByte() }
        // Simula o pior caso do rádio: cada read() entrega só 1 byte.
        val reader = FrameReader(OneByteAtATime(encode(original)))

        assertArrayEquals(original, reader.readFrame())
    }

    @Test
    fun `quadro vazio e permitido`() {
        val reader = FrameReader(ByteArrayInputStream(encode(ByteArray(0))))

        assertEquals(0, reader.readFrame().size)
    }

    @Test
    fun `conexao fechada no meio do quadro gera EOFException`() {
        val wire = encode(ByteArray(100))
        val cortado = wire.copyOf(50) // o outro lado caiu depois de 50 bytes
        val reader = FrameReader(ByteArrayInputStream(cortado))

        assertThrows(EOFException::class.java) { reader.readFrame() }
    }

    @Test
    fun `conexao fechada entre quadros gera EOFException`() {
        val reader = FrameReader(ByteArrayInputStream(encode(byteArrayOf(7))))
        reader.readFrame() // lê o único quadro

        assertThrows(EOFException::class.java) { reader.readFrame() }
    }

    @Test
    fun `quadro maior que 65535 bytes e rejeitado`() {
        val writer = FrameWriter(ByteArrayOutputStream())

        assertThrows(IllegalArgumentException::class.java) {
            writer.writeFrame(ByteArray(MAX_FRAME_SIZE + 1))
        }
    }

    @Test
    fun `varias threads escrevendo ao mesmo tempo nao misturam quadros`() {
        val wire = ByteArrayOutputStream()
        val writer = FrameWriter(wire)
        val framesPerThread = 500

        // 4 threads, cada uma escreve quadros preenchidos com o próprio número.
        val threads = (1..4).map { id ->
            thread {
                repeat(framesPerThread) { writer.writeFrame(ByteArray(100) { id.toByte() }) }
            }
        }
        threads.forEach { it.join() } // espera todas terminarem

        // Se algum quadro tivesse se misturado, teria bytes de ids diferentes.
        val reader = FrameReader(ByteArrayInputStream(wire.toByteArray()))
        repeat(4 * framesPerThread) {
            val frame = reader.readFrame()
            assertEquals(100, frame.size)
            assertEquals("quadro misturado", 1, frame.distinct().size)
        }
    }

    /** InputStream que entrega no máximo 1 byte por chamada de read(). */
    private class OneByteAtATime(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (len == 0) 0 else inner.read(b, off, 1)
    }
}
