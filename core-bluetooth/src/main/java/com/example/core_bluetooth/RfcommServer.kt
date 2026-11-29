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
 * Servidor RFCOMM que roda no GATEWAY (o centro da estrela).
 *
 * Funciona como um servidor TCP clássico:
 *   1. "listen": registra o serviço (UUID) no SDP e reserva um canal RFCOMM.
 *   2. "accept": fica esperando um cliente conectar. accept() BLOQUEIA a
 *      thread até alguém chegar.
 *   3. Quando um cliente chega, accept() devolve um socket SÓ para aquele
 *      cliente, e o servidor volta a esperar o próximo (passo 2).
 *
 * Esse loop de accept é o que torna o servidor MULTI-CLIENTE: cada cliente
 * ganha seu próprio [BluetoothLink], e todos ficam ativos ao mesmo tempo.
 */
internal class RfcommServer(context: Context) {

    private val appContext: Context = context.applicationContext

    // `var` = variável que PODE mudar (ao contrário de `val`).
    // Começam null porque o servidor ainda não foi iniciado.
    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean get() = acceptJob?.isActive == true

    /**
     * Começa a aceitar clientes em segundo plano.
     *
     * @param scope "escopo" das coroutines. Quando o escopo for cancelado
     *   (ex: o serviço do app foi encerrado), o loop também para.
     * @param onClientConnected função chamada a CADA cliente que conectar.
     *   O tipo `(BluetoothLink) -> Unit` significa "uma função que recebe um
     *   BluetoothLink e não devolve nada" (Unit = void do Java).
     */
    @SuppressLint("MissingPermission") // requireReadyAdapter já verificou
    fun start(scope: CoroutineScope, onClientConnected: (BluetoothLink) -> Unit) {
        check(!isRunning) { "Servidor já está rodando" }

        val adapter = requireReadyAdapter(appContext)

        // "Secure" = só aceita aparelhos PAREADOS, e o tráfego é criptografado
        // com a chave trocada no pareamento.
        val server = adapter.listenUsingRfcommWithServiceRecord(
            RfcommConfig.SERVICE_NAME,
            RfcommConfig.SERVICE_UUID,
        )
        serverSocket = server

        // launch { } inicia uma COROUTINE: um "mini-thread" leve que roda em
        // paralelo. Dispatchers.IO = pool de threads próprio para operações
        // que ficam bloqueadas esperando (rede, disco). Assim o accept()
        // nunca trava a tela do app.
        acceptJob = scope.launch(Dispatchers.IO) {
            // isActive = false quando a coroutine foi cancelada.
            while (isActive) {
                // `try` também é expressão em Kotlin: devolve o valor do
                // bloco que executou.
                val socket = try {
                    server.accept() // BLOQUEIA aqui até um cliente conectar
                } catch (e: IOException) {
                    // Acontece quando stop() fecha o serverSocket: o accept()
                    // é destravado com erro. Hora de sair do loop.
                    break
                }
                onClientConnected(BluetoothLink(socket))
            }
        }
    }

    /**
     * Para de aceitar NOVOS clientes. Os links já entregues continuam
     * abertos: fechá-los é responsabilidade de quem os recebeu.
     */
    fun stop() {
        // Fechar o serverSocket é a ÚNICA forma de destravar um accept()
        // bloqueado. Cancelar a coroutine sozinho não basta, porque o
        // accept() é uma chamada bloqueante do Java que não "ouve" o
        // cancelamento das coroutines.
        runCatching { serverSocket?.close() }
        acceptJob?.cancel()
        serverSocket = null
        acceptJob = null
    }
}
