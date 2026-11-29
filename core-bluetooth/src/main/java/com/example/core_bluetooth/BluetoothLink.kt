package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * Um ENLACE ponto a ponto já estabelecido entre dois aparelhos.
 * Equivale a "um cabo ligado entre dois computadores".
 *
 * Depois de conectado, o RFCOMM se comporta como um socket TCP: um fluxo
 * contínuo de bytes nos dois sentidos (full-duplex), confiável e em ordem.
 * - [input]  -> bytes que o OUTRO aparelho enviou para nós.
 * - [output] -> bytes que nós enviamos para o OUTRO aparelho.
 *
 * Detalhe importante: um stream NÃO tem noção de "mensagem". Se enviarmos
 * 100 bytes e depois 50 bytes, o outro lado pode receber 150 de uma vez, ou
 * 30 + 120. Separar as mensagens é trabalho da Etapa 3 (framing).
 *
 * `internal` = só o código deste módulo enxerga esta classe. Os outros
 * integrantes usam apenas o [BluetoothStarTransport], que esconde os sockets.
 *
 * `: Closeable` = implementa a interface Closeable do Java. Isso permite
 * usar `link.use { ... }`, que fecha o link automaticamente no final.
 */
internal class BluetoothLink(
    private val socket: BluetoothSocket,
) : Closeable {

    /** Endereço MAC do aparelho do outro lado do enlace. */
    val remoteMac: String = socket.remoteDevice.address

    /** Nome amigável do aparelho remoto (só para exibir na tela ou em logs). */
    @SuppressLint("MissingPermission") // permissão já verificada antes de conectar
    val remoteName: String = socket.remoteDevice.name ?: remoteMac

    val input: InputStream get() = socket.inputStream
    val output: OutputStream get() = socket.outputStream
    // `get() = ...` = propriedade CALCULADA: o valor é lido do socket toda vez
    // que alguém acessa, em vez de ser guardado uma vez só.

    val isConnected: Boolean get() = socket.isConnected

    /**
     * Fecha o enlace. Qualquer leitura bloqueada em [input], nos dois
     * aparelhos, é destravada com IOException. É assim que se detecta que
     * o outro lado "desplugou o cabo".
     */
    override fun close() {
        // runCatching { } executa o bloco e engole qualquer exceção.
        // Fechar algo que já foi fechado não deve derrubar o app.
        runCatching { socket.close() }
    }

    override fun toString(): String = "BluetoothLink($remoteName / $remoteMac)"
}
