package com.example.core_contracts

import kotlinx.coroutines.flow.Flow

interface LocalPacketPort {
    /**
     * Chamado pelo VpnService toda vez que um aplicativo do celular gera
     * um pacote IPv4 cru saindo para a rede.
     */
    suspend fun onOutboundIpPacket(rawIpv4: ByteArray)

    /**
     * Fluxo contínuo de pacotes IPv4 destinados a este dispositivo.
     * O VpnService escuta esse Flow e escreve os bytes na interface TUN.
     */
    val inboundIpPackets: Flow<ByteArray>
}