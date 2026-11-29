package com.example.core_bluetooth

import com.example.core_contracts.NetworkConstants

/**
 * Distribui os IPs virtuais da sub-rede 10.0.0.0/24 aos clientes (um DHCP simplificado).
 * Usado apenas no Gateway.
 *
 *   10.0.0.0          -> endereço da rede (reservado)
 *   10.0.0.1          -> Gateway
 *   10.0.0.2 a .254   -> clientes (faixa distribuída)
 *   10.0.0.255        -> broadcast (reservado)
 *
 * Sempre entrega o menor IP livre. Mesmo com 253 IPs disponíveis, limita a
 * [maxClients] (7, limite da piconet Bluetooth).
 */
internal class VirtualIpPool(
    private val firstHost: Int = 2,
    private val lastHost: Int = 254,
    private val maxClients: Int = RfcommConfig.MAX_CLIENTS,
) {
    /** Último octeto dos IPs em uso. */
    private val inUse = mutableSetOf<Int>()

    /** Reserva o menor IP livre ("10.0.0.2"), ou null se a rede estiver cheia. */
    @Synchronized
    fun allocate(): String? {
        if (inUse.size >= maxClients) return null
        val host = (firstHost..lastHost).firstOrNull { it !in inUse } ?: return null
        inUse += host
        return NetworkConstants.SUBNET_PREFIX + host
    }

    /** Devolve o IP à faixa livre (cliente desconectou). IPs desconhecidos são ignorados. */
    @Synchronized
    fun release(ip: String) {
        val host = ip.removePrefix(NetworkConstants.SUBNET_PREFIX).toIntOrNull() ?: return
        inUse -= host
    }

    @Synchronized
    fun reset() = inUse.clear()
}
