package com.example.core_bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import java.util.UUID

/**
 * Configurações compartilhadas por servidor (Gateway) e cliente.
 *
 * Por que existe um UUID?
 * No TCP/IP, um serviço é identificado por uma PORTA (ex: HTTP = 80).
 * No Bluetooth Clássico, o serviço é identificado por um UUID: um número de
 * 128 bits. O servidor "anuncia" esse UUID no SDP (Service Discovery
 * Protocol, uma espécie de lista de serviços do aparelho). O cliente pergunta
 * ao SDP do outro aparelho: "em qual canal RFCOMM está o serviço com este
 * UUID?". Recebe o número do canal (1 a 30) e conecta nele.
 *
 * Por isso os DOIS lados precisam usar exatamente o mesmo UUID.
 * Este valor foi gerado aleatoriamente só para o nosso app.
 */
internal object RfcommConfig {
    val SERVICE_UUID: UUID = UUID.fromString("b7e4a6f2-3c91-4d58-9a0e-5f1c2d3e4a6b")

    /** Nome legível do serviço, registrado no SDP junto com o UUID. */
    const val SERVICE_NAME = "BluetoothIntranet"

    /**
     * Limite do Bluetooth Clássico: um aparelho "mestre" (o Gateway) consegue
     * manter no máximo 7 "escravos" ativos ao mesmo tempo. Essa pequena rede
     * se chama PICONET. É o limite físico da nossa estrela.
     */
    const val MAX_CLIENTS = 7
}

/**
 * Devolve o rádio Bluetooth pronto para uso ou lança exceção explicando o motivo.
 *
 * `internal` = visível só dentro deste módulo (:core-bluetooth). Os outros
 * integrantes não enxergam esta função.
 */
internal fun requireReadyAdapter(context: Context): BluetoothAdapter {
    val state = BluetoothDiscovery(context).availability()
    check(state == BluetoothAvailability.READY) { "Bluetooth não está pronto: $state" }

    // `!!` = "garanto que não é null; se for, lança exceção".
    // Aqui é seguro: se o adapter fosse null, o estado seria UNSUPPORTED e o
    // check acima já teria falhado.
    return context.getSystemService(BluetoothManager::class.java)!!.adapter
}
