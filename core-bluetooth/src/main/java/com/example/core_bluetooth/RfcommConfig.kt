package com.example.core_bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import java.util.UUID

/** Configurações compartilhadas pelo servidor (Gateway) e pelo cliente. */
internal object RfcommConfig {
    /**
     * Identificador do serviço RFCOMM (equivale à "porta" no TCP).
     * O servidor registra este UUID no SDP do aparelho; o cliente consulta o SDP
     * do Gateway para descobrir em qual canal RFCOMM o serviço está.
     * Os dois lados precisam usar exatamente o mesmo valor.
     */
    val SERVICE_UUID: UUID = UUID.fromString("b7e4a6f2-3c91-4d58-9a0e-5f1c2d3e4a6b")

    /** Nome do serviço registrado no SDP junto com o UUID. */
    const val SERVICE_NAME = "BluetoothIntranet"

    /**
     * Máximo de clientes simultâneos. No Bluetooth Clássico, um mestre (o Gateway)
     * mantém no máximo 7 escravos ativos por piconet.
     */
    const val MAX_CLIENTS = 7
}

/**
 * Devolve o rádio Bluetooth pronto para uso.
 *
 * @throws IllegalStateException se o Bluetooth não estiver [BluetoothAvailability.READY].
 */
internal fun requireReadyAdapter(context: Context): BluetoothAdapter {
    val state = BluetoothDiscovery(context).availability()
    check(state == BluetoothAvailability.READY) { "Bluetooth não está pronto: $state" }
    return context.getSystemService(BluetoothManager::class.java)!!.adapter
}
