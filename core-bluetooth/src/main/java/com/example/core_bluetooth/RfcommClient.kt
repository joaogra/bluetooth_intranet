package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Cliente RFCOMM que roda nos nós offline. Cada cliente abre uma única
 * conexão: com o Gateway.
 */
internal class RfcommClient(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * Conecta ao Gateway pelo MAC (obtido em [BluetoothDiscovery.listPairedDevices]).
     * Executa numa thread de I/O; pode levar alguns segundos.
     *
     * @throws IOException se a conexão falhar (Gateway fora de alcance, servidor
     *   não iniciado ou aparelho não pareado).
     */
    @SuppressLint("MissingPermission") // verificada em requireReadyAdapter
    suspend fun connect(gatewayMac: String): BluetoothLink =
        withContext(Dispatchers.IO) {
            val adapter = requireReadyAdapter(appContext)
            val gateway = adapter.getRemoteDevice(gatewayMac)

            // Descoberta ativa ocupa o rádio e deixa a conexão lenta ou instável.
            adapter.cancelDiscovery()

            val socket = gateway.createRfcommSocketToServiceRecord(RfcommConfig.SERVICE_UUID)
            try {
                // Consulta o SDP do Gateway, descobre o canal e conecta (bloqueante).
                socket.connect()
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw IOException("Falha ao conectar no Gateway $gatewayMac: ${e.message}", e)
            }

            BluetoothLink(socket)
        }
}
