package com.example.core_bluetooth

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/*
 * Delimitação de quadros (framing) sobre o stream RFCOMM.
 *
 * O RFCOMM entrega um fluxo de bytes sem fronteiras: dois quadros enviados em
 * sequência podem chegar grudados (junção) ou partidos (fragmentação).
 * Para separá-los, cada quadro é precedido pelo seu tamanho em 2 bytes:
 *
 *   [01 2C][ 300 bytes do quadro A ][00 C8][ 200 bytes do quadro B ]
 *
 * O receptor lê 2 bytes, obtém N e lê exatamente N bytes, independentemente
 * de como os bytes foram divididos no caminho.
 *
 * O tamanho é escrito em big-endian (ordem de rede), como nos cabeçalhos IP/TCP/UDP.
 * O maior quadro do projeto tem 521 bytes (MTU 512 + cabeçalho 9 do :core-network).
 */

/** Maior quadro representável no prefixo de 2 bytes. */
internal const val MAX_FRAME_SIZE = 0xFFFF

/**
 * Lê quadros completos de um stream.
 * Não é thread-safe: apenas uma coroutine deve ler cada enlace.
 */
internal class FrameReader(input: InputStream) {

    private val data = DataInputStream(input)

    /**
     * Bloqueia até um quadro inteiro chegar e devolve seu conteúdo (sem o prefixo).
     *
     * @throws EOFException se o outro lado fechou a conexão (inclusive no meio de um quadro).
     */
    fun readFrame(): ByteArray {
        val length = data.readUnsignedShort()
        val frame = ByteArray(length)
        // readFully repete a leitura até completar o quadro, tratando a fragmentação.
        data.readFully(frame)
        return frame
    }
}

/**
 * Escreve quadros com prefixo de tamanho.
 * É thread-safe: várias coroutines podem enviar pelo mesmo enlace.
 */
internal class FrameWriter(output: OutputStream) {

    // Buffer para que prefixo + quadro saiam juntos num único envio pelo rádio.
    private val data = DataOutputStream(BufferedOutputStream(output))
    private val lock = Any()

    /**
     * @throws IllegalArgumentException se o quadro for maior que [MAX_FRAME_SIZE].
     * @throws java.io.IOException se a conexão caiu.
     */
    fun writeFrame(frame: ByteArray) {
        require(frame.size <= MAX_FRAME_SIZE) {
            "Quadro de ${frame.size} bytes não cabe no prefixo de 2 bytes (máx $MAX_FRAME_SIZE)"
        }

        // O lock impede que dois envios simultâneos intercalem bytes
        // (ex: [tam A][tam B][dados A][dados B]), o que corromperia o stream.
        synchronized(lock) {
            data.writeShort(frame.size)
            data.write(frame)
            data.flush()
        }
    }
}

internal fun BluetoothLink.frameReader(): FrameReader = FrameReader(input)
internal fun BluetoothLink.frameWriter(): FrameWriter = FrameWriter(output)
