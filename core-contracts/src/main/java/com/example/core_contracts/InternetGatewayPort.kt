package com.example.core_contracts

import kotlinx.coroutines.flow.Flow

interface InternetGatewayPort {
    /**
     * Indica se este aparelho está rodando no modo Gateway (com acesso à internet real).
     */
    val isGatewayActive: Boolean

    /**
     * Recebe um pacote IPv4 cru vindo de um cliente da intranet com destino externo
     * (ex: 8.8.8.8) e o despacha para a internet real via NAT.
     */
    suspend fun forwardToInternet(rawIpv4: ByteArray)

    /**
     * Fluxo de pacotes IPv4 de resposta vindos da internet real, prontos para
     * serem roteados de volta ao cliente de origem via Bluetooth.
     */
    val internetResponses: Flow<ByteArray>
}