package com.example.core_bluetooth

import java.io.IOException

/** O Gateway recusou a conexão porque a rede já tem o máximo de clientes. */
class GatewayRejectedException :
    IOException("Gateway recusou a conexão: limite de ${RfcommConfig.MAX_CLIENTS} clientes atingido")

/**
 * Handshake de IP virtual, executado no primeiro quadro de cada conexão.
 *
 *   CLIENTE                          GATEWAY
 *   connect()  ───────────────────►  accept()
 *                                    reserva IP no VirtualIpPool
 *              ◄─── [A0][0A 00 00 02]   ASSIGN: "você é 10.0.0.2"
 *   (quadros seguintes: tráfego do :core-network)
 *
 *   Rede cheia:
 *              ◄─── [A1]             REJECT, e a conexão é fechada
 *
 * Usa o mesmo framing dos dados. Como é sempre o primeiro quadro e é consumido
 * pelo transporte, nunca chega ao :core-network.
 */
internal object Handshake {

    private val TYPE_ASSIGN: Byte = 0xA0.toByte()
    private val TYPE_REJECT: Byte = 0xA1.toByte()

    /** Gateway: envia o IP atribuído. Quadro de 5 bytes: [tipo][4 bytes do IP]. */
    fun sendAssignment(writer: FrameWriter, ip: String) {
        writer.writeFrame(byteArrayOf(TYPE_ASSIGN) + Ipv4.toBytes(ip))
    }

    /** Gateway: avisa que a rede está cheia. */
    fun sendRejection(writer: FrameWriter) {
        writer.writeFrame(byteArrayOf(TYPE_REJECT))
    }

    /**
     * Cliente: aguarda o primeiro quadro do Gateway e devolve o IP atribuído.
     *
     * @throws GatewayRejectedException se a rede estiver cheia.
     * @throws IOException se o quadro não seguir o protocolo ou a conexão cair.
     */
    fun awaitAssignment(reader: FrameReader): String {
        val frame = reader.readFrame()
        return when {
            frame.size == 5 && frame[0] == TYPE_ASSIGN -> Ipv4.fromBytes(frame, offset = 1)
            frame.size == 1 && frame[0] == TYPE_REJECT -> throw GatewayRejectedException()
            else -> throw IOException("Handshake inválido: esperava ASSIGN, recebeu ${frame.size} bytes")
        }
    }
}

/** Conversão de IPv4 entre texto ("10.0.0.2") e os 4 bytes transmitidos. */
internal object Ipv4 {

    /** @throws IllegalArgumentException se o texto não for um IPv4 válido. */
    fun toBytes(ip: String): ByteArray {
        val parts = ip.split(".")
        require(parts.size == 4) { "IP inválido: $ip" }
        return ByteArray(4) { i ->
            val n = parts[i].toIntOrNull()
            require(n != null && n in 0..255) { "IP inválido: $ip" }
            n.toByte()
        }
    }

    /** Lê 4 bytes a partir de [offset]. Cada byte é tratado sem sinal (200, não -56). */
    fun fromBytes(bytes: ByteArray, offset: Int = 0): String =
        (0 until 4).joinToString(".") { i ->
            (bytes[offset + i].toInt() and 0xFF).toString()
        }
}
