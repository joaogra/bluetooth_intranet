package com.example.core_contracts

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Representa um quadro já delimitado recebido pelo rádio Bluetooth.
 */
data class ReceivedBluetoothFrame(
    val senderVirtualIp: String,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReceivedBluetoothFrame) return false
        return senderVirtualIp == other.senderVirtualIp && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * senderVirtualIp.hashCode() + payload.contentHashCode()
}

interface StarBluetoothTransport {
    /**
     * Conjunto atualizado em tempo real dos IPs virtuais conectados fisicamente.
     * - No Cliente: contém apenas ["10.0.0.1"] quando conectado.
     * - No Gateway: contém os IPs de todos os clientes ativos (ex: ["10.0.0.2", "10.0.0.3"]).
     */
    val connectedIps: StateFlow<Set<String>>

    /**
     * Envia um quadro já serializado diretamente para o IP virtual de destino.
     * Retorna true se o envio para o socket ocorreu com sucesso.
     */
    suspend fun sendFrame(targetVirtualIp: String, frame: ByteArray): Boolean

    /**
     * Fluxo contínuo de quadros recebidos via Bluetooth.
     */
    val receivedFrames: Flow<ReceivedBluetoothFrame>
}