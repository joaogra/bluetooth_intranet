package com.example.core_bluetooth

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/*
 * ETAPA 3: DELIMITAÇÃO DE QUADROS (FRAMING)
 *
 * O problema:
 * O RFCOMM (assim como o TCP) entrega um FLUXO de bytes, sem fronteiras.
 * Se o Gateway envia dois pacotes IP seguidos, A (300 bytes) e B (200 bytes),
 * o cliente pode receber:
 *   - 500 bytes de uma vez         -> "junção" (A e B grudados)
 *   - 120 bytes + 380 bytes        -> "fragmentação" (A chegou partido)
 * Sem uma regra, o receptor não sabe onde A termina e B começa.
 *
 * A solução (prefixo de tamanho):
 * Antes de cada quadro, escrevemos o TAMANHO dele em 2 bytes:
 *
 *   ┌──────────┬───────────────────────┬──────────┬──────────────┐
 *   │ 01 2C    │ 300 bytes do quadro A │ 00 C8    │ 200 bytes B  │
 *   │ (=300)   │                       │ (=200)   │              │
 *   └──────────┴───────────────────────┴──────────┴──────────────┘
 *
 * O receptor sempre faz: lê 2 bytes -> descobre N -> lê EXATAMENTE N bytes.
 * Repete. Não importa como os bytes foram picados no caminho.
 *
 * Por que 2 bytes?
 * 2 bytes = 16 bits -> até 65.535. O nosso maior quadro é o pacote IP
 * (MTU = 512) mais o cabeçalho de 9 bytes do João = 521 bytes. Sobra muito.
 *
 * Ordem dos bytes: DataOutputStream escreve em BIG-ENDIAN (byte mais
 * significativo primeiro), que é a "ordem de rede" usada em todos os
 * cabeçalhos da internet (IP, TCP, UDP). 300 = 0x012C -> envia 0x01, depois 0x2C.
 */

/** Maior tamanho que cabe em 2 bytes sem sinal. */
internal const val MAX_FRAME_SIZE = 0xFFFF // 65535 em hexadecimal

/**
 * Lê quadros completos de um stream contínuo.
 * Não é thread-safe: use UMA única coroutine/thread lendo cada link.
 */
internal class FrameReader(input: InputStream) {

    // DataInputStream "embrulha" o stream e adiciona métodos para ler
    // números (readUnsignedShort) e blocos exatos (readFully).
    private val data = DataInputStream(input)

    /**
     * Bloqueia até um quadro inteiro chegar e devolve só o conteúdo (sem o prefixo).
     *
     * @throws EOFException se o outro lado fechou a conexão. É assim que
     *   detectamos que o cliente se desconectou.
     */
    fun readFrame(): ByteArray {
        // Lê 2 bytes e monta um número de 0 a 65535.
        // "Unsigned" importa: em Kotlin/Java o tipo Short tem sinal (-32768..32767),
        // então 0xFFFF viraria -1. readUnsignedShort() devolve um Int positivo.
        val length = data.readUnsignedShort()

        val frame = ByteArray(length) // cria um array com `length` posições zeradas

        // readFully = "só volta quando encher o array INTEIRO".
        // Um read() comum pode devolver menos bytes do que pedimos (fragmentação!).
        // readFully faz o loop de leitura por nós e lança EOFException se o
        // stream terminar no meio do quadro.
        data.readFully(frame)
        return frame
    }
}

/**
 * Escreve quadros num stream, cada um com seu prefixo de tamanho.
 * É thread-safe: várias coroutines podem chamar [writeFrame] ao mesmo tempo.
 */
internal class FrameWriter(output: OutputStream) {

    // BufferedOutputStream acumula os bytes na memória até o flush().
    // Assim prefixo + quadro saem JUNTOS pelo rádio, em vez de um pacote
    // Bluetooth minúsculo de 2 bytes seguido de outro com o quadro.
    private val data = DataOutputStream(BufferedOutputStream(output))

    // Objeto usado só como "cadeado". Veja writeFrame.
    private val lock = Any()

    /**
     * @throws IllegalArgumentException se o quadro for maior que [MAX_FRAME_SIZE].
     * @throws java.io.IOException se a conexão caiu.
     */
    fun writeFrame(frame: ByteArray) {
        require(frame.size <= MAX_FRAME_SIZE) {
            "Quadro de ${frame.size} bytes não cabe no prefixo de 2 bytes (máx $MAX_FRAME_SIZE)"
        }

        // synchronized(lock) { } = só UMA thread por vez entra neste bloco.
        //
        // Por que é necessário? No Gateway, o João pode enviar dois pacotes
        // para o mesmo cliente ao mesmo tempo, de coroutines diferentes. Sem
        // o cadeado, os bytes poderiam se misturar:
        //   [tam A][tam B][dados A][dados B]   <- receptor lê lixo
        // Com o cadeado, cada quadro é escrito inteiro antes do próximo.
        synchronized(lock) {
            data.writeShort(frame.size) // 2 bytes, big-endian
            data.write(frame)
            data.flush() // empurra tudo do buffer para o socket
        }
    }
}

/**
 * Junta leitor e escritor sobre um [BluetoothLink].
 *
 * "Extension function": a sintaxe `fun BluetoothLink.algo()` ADICIONA um
 * método à classe BluetoothLink sem modificá-la. Uso: `link.frameReader()`.
 */
internal fun BluetoothLink.frameReader(): FrameReader = FrameReader(input)
internal fun BluetoothLink.frameWriter(): FrameWriter = FrameWriter(output)
