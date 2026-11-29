package com.example.core_bluetooth

import com.example.core_contracts.NetworkConstants

/**
 * Distribui os IPs virtuais da sub-rede 10.0.0.0/24 para os clientes.
 * Roda SÓ no Gateway. Faz o papel de um servidor DHCP bem simplificado.
 *
 * Sub-rede 10.0.0.0/24:
 *   - "/24" = os primeiros 24 bits (10.0.0) identificam a REDE, e os últimos
 *     8 bits identificam o HOST (o aparelho). Isso dá 256 combinações (0 a 255).
 *   - 10.0.0.0   -> endereço da própria rede (reservado)
 *   - 10.0.0.1   -> Gateway (fixo, NetworkConstants.GATEWAY_VIRTUAL_IP)
 *   - 10.0.0.2 a 10.0.0.254 -> clientes   <- é esta faixa que distribuímos
 *   - 10.0.0.255 -> broadcast (reservado)
 *
 * Mesmo com 253 IPs livres, o Bluetooth Clássico só mantém 7 clientes ativos
 * por piconet. Por isso existe o limite [maxClients].
 */
internal class VirtualIpPool(
    private val firstHost: Int = 2,
    private val lastHost: Int = 254,
    private val maxClients: Int = RfcommConfig.MAX_CLIENTS,
) {
    // Guarda só o último número do IP (o "host"): 2, 3, 4...
    // mutableSetOf = conjunto que pode ser alterado e não tem repetidos.
    private val inUse = mutableSetOf<Int>()

    /**
     * Reserva o MENOR IP livre e devolve como texto ("10.0.0.2").
     * Devolve null se a rede estiver cheia.
     *
     * @Synchronized = só uma thread por vez executa este método (igual ao
     * `synchronized` do Java). Dois clientes conectando ao mesmo tempo nunca
     * recebem o mesmo IP.
     */
    @Synchronized
    fun allocate(): String? {
        if (inUse.size >= maxClients) return null

        // firstOrNull { } = primeiro número da faixa que NÃO está em uso.
        // `!in` = "não está contido em".
        val host = (firstHost..lastHost).firstOrNull { it !in inUse } ?: return null
        inUse += host // `+=` num conjunto mutável = adicionar
        return NetworkConstants.SUBNET_PREFIX + host
    }

    /** Devolve o IP para a faixa livre (o cliente desconectou). */
    @Synchronized
    fun release(ip: String) {
        // removePrefix("10.0.0.") em "10.0.0.5" -> "5". toIntOrNull -> 5.
        val host = ip.removePrefix(NetworkConstants.SUBNET_PREFIX).toIntOrNull() ?: return
        inUse -= host
    }

    @Synchronized
    fun reset() = inUse.clear()
}
