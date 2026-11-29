package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * Enlace ponto a ponto já estabelecido entre dois aparelhos (um "cabo" virtual).
 *
 * O RFCOMM entrega um fluxo contínuo de bytes nos dois sentidos, confiável e em
 * ordem, mas sem fronteiras entre mensagens. A separação em quadros é feita
 * por [FrameReader]/[FrameWriter].
 *
 * Criado apenas por [RfcommServer] e [RfcommClient]; uso interno do módulo.
 */
internal class BluetoothLink(
    private val socket: BluetoothSocket,
) : Closeable {

    /** MAC do aparelho do outro lado. */
    val remoteMac: String = socket.remoteDevice.address

    /** Nome do aparelho remoto (para logs). */
    @SuppressLint("MissingPermission") // permissão verificada antes de conectar
    val remoteName: String = socket.remoteDevice.name ?: remoteMac

    /** Bytes enviados pelo outro aparelho. */
    val input: InputStream get() = socket.inputStream

    /** Bytes que enviamos ao outro aparelho. */
    val output: OutputStream get() = socket.outputStream

    val isConnected: Boolean get() = socket.isConnected

    /**
     * Fecha o enlace. Leituras bloqueadas em [input], nos dois aparelhos, são
     * destravadas com IOException; é assim que a desconexão é detectada.
     */
    override fun close() {
        runCatching { socket.close() }
    }

    override fun toString(): String = "BluetoothLink($remoteName / $remoteMac)"
}
