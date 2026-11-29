package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Servidor RFCOMM multi-cliente que roda no Gateway.
 *
 * Funciona como um servidor TCP:
 *   1. listen: registra [RfcommConfig.SERVICE_UUID] no SDP e reserva um canal RFCOMM;
 *   2. accept: bloqueia até um cliente conectar e devolve um socket exclusivo dele;
 *   3. volta ao passo 2 para aceitar o próximo cliente.
 *
 * Só aceita aparelhos pareados (conexão "secure", criptografada com a chave do pareamento).
 */
internal class RfcommServer(context: Context) {

    private val appContext: Context = context.applicationContext

    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean get() = acceptJob?.isActive == true

    /**
     * Começa a aceitar clientes em segundo plano.
     *
     * @param scope escopo onde o loop de accept roda.
     * @param onClientConnected chamado para cada cliente que conectar, com o enlace já aberto.
     */
    @SuppressLint("MissingPermission") // verificada em requireReadyAdapter
    fun start(scope: CoroutineScope, onClientConnected: (BluetoothLink) -> Unit) {
        check(!isRunning) { "Servidor já está rodando" }

        val adapter = requireReadyAdapter(appContext)
        val server = adapter.listenUsingRfcommWithServiceRecord(
            RfcommConfig.SERVICE_NAME,
            RfcommConfig.SERVICE_UUID,
        )
        serverSocket = server

        // accept() é bloqueante: roda numa thread de I/O para não travar a tela.
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break // serverSocket fechado por stop()
                }
                onClientConnected(BluetoothLink(socket))
            }
        }
    }

    /**
     * Para de aceitar novos clientes. Os enlaces já entregues continuam abertos;
     * fechá-los é responsabilidade de quem os recebeu.
     */
    fun stop() {
        // Fechar o serverSocket é a única forma de destravar um accept() bloqueado;
        // cancelar a coroutine sozinho não basta.
        runCatching { serverSocket?.close() }
        acceptJob?.cancel()
        serverSocket = null
        acceptJob = null
    }
}
