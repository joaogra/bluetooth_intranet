package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Cliente RFCOMM que roda nos nós OFFLINE (as pontas da estrela).
 * Cada cliente abre UMA única conexão: com o Gateway.
 */
internal class RfcommClient(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * Conecta ao Gateway pelo endereço MAC (vindo de
     * [BluetoothDiscovery.listPairedDevices]).
     *
     * `suspend` = função que pode PAUSAR sem bloquear a thread de quem chamou.
     * Só pode ser chamada de dentro de uma coroutine. Para quem chama, ela
     * parece uma função normal que "demora um pouco" e depois devolve o link.
     *
     * @throws IOException se a conexão falhar (Gateway fora de alcance, servidor
     *   não iniciado, aparelho não pareado...).
     */
    @SuppressLint("MissingPermission") // requireReadyAdapter já verificou
    suspend fun connect(gatewayMac: String): BluetoothLink =
        // withContext(Dispatchers.IO) { } = executa o bloco numa thread de I/O
        // e devolve o resultado da última linha do bloco.
        withContext(Dispatchers.IO) {
            val adapter = requireReadyAdapter(appContext)
            val gateway = adapter.getRemoteDevice(gatewayMac)

            // Se o celular estiver procurando aparelhos (descoberta), o rádio
            // fica ocupado e a conexão fica lenta ou falha. A documentação do
            // Android manda sempre cancelar antes de conectar.
            adapter.cancelDiscovery()

            // Cria o socket apontando para o serviço com o NOSSO UUID.
            // Ainda não conectou: só preparou.
            val socket = gateway.createRfcommSocketToServiceRecord(RfcommConfig.SERVICE_UUID)

            try {
                // Agora sim: consulta o SDP do Gateway, descobre o canal e
                // conecta. BLOQUEIA até conectar ou falhar (alguns segundos).
                socket.connect()
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw IOException("Falha ao conectar no Gateway $gatewayMac: ${e.message}", e)
            }

            BluetoothLink(socket) // última linha = valor devolvido pelo withContext
        }
}
