package com.example.core_bluetooth

import java.io.IOException

/**
 * O Gateway recusou a conexão porque a rede está cheia.
 * Herda de IOException para quem só trata "erro de conexão" também pegar este caso.
 */
class GatewayRejectedException :
    IOException("Gateway recusou a conexão: limite de ${RfcommConfig.MAX_CLIENTS} clientes atingido")

/**
 * Protocolo de "apresentação" executado logo depois que o enlace RFCOMM abre.
 *
 * Fluxo:
 *   CLIENTE                         GATEWAY
 *   connect()  ───────────────────► accept()
 *                                   pega IP livre no VirtualIpPool
 *              ◄─── [A0][10][0][0][2]   quadro ASSIGN: "você é 10.0.0.2"
 *   configura o IP 10.0.0.2
 *   ... a partir daqui todo quadro é tráfego normal (pacotes do João) ...
 *
 *   Se a rede estiver cheia:
 *              ◄─── [A1]            quadro REJECT
 *              ◄─── (fecha conexão)
 *
 * O handshake usa os MESMOS quadros da Etapa 3 (prefixo de 2 bytes). Ele é
 * só o conteúdo do PRIMEIRO quadro da conexão, então não conflita com o
 * cabeçalho do João, que só aparece nos quadros seguintes.
 */
internal object Handshake {

    // Um byte de "tipo" identifica a mensagem. 0xA0 e 0xA1 foram escolhidos
    // arbitrariamente. `.toByte()` é necessário porque 0xA0 = 160, que não
    // cabe no Byte do Kotlin (-128..127): ele vira -96, mas os 8 bits são os mesmos.
    private val TYPE_ASSIGN: Byte = 0xA0.toByte()
    private val TYPE_REJECT: Byte = 0xA1.toByte()

    /** Gateway: envia "seu IP é [ip]". Quadro de 5 bytes: [tipo][4 bytes do IP]. */
    fun sendAssignment(writer: FrameWriter, ip: String) {
        // `+` entre arrays = concatena os dois num array novo.
        writer.writeFrame(byteArrayOf(TYPE_ASSIGN) + Ipv4.toBytes(ip))
    }

    /** Gateway: avisa que a rede está cheia. */
    fun sendRejection(writer: FrameWriter) {
        writer.writeFrame(byteArrayOf(TYPE_REJECT))
    }

    /**
     * Cliente: espera o primeiro quadro do Gateway e devolve o IP atribuído.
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

/**
 * Conversão de IP entre texto ("10.0.0.2") e os 4 bytes que viajam na rede.
 *
 * Um IPv4 SÃO 4 bytes (32 bits). O formato "10.0.0.2" é só a forma de
 * exibir para humanos: cada número é um byte, em decimal.
 */
internal object Ipv4 {

    fun toBytes(ip: String): ByteArray {
        val parts = ip.split(".")
        require(parts.size == 4) { "IP inválido: $ip" }

        // ByteArray(4) { i -> ... } = cria 4 posições, calculando cada uma.
        return ByteArray(4) { i ->
            val n = parts[i].toIntOrNull()
            require(n != null && n in 0..255) { "IP inválido: $ip" }
            n.toByte()
        }
    }

    fun fromBytes(bytes: ByteArray, offset: Int = 0): String =
        // `0 until 4` = 0, 1, 2, 3. joinToString(".") junta tudo com pontos.
        (0 until 4).joinToString(".") { i ->
            // `and 0xFF` desfaz o sinal: o byte -56 (0xC8) volta a ser 200.
            // Sem isso, o IP 10.0.0.200 apareceria como "10.0.0.-56".
            (bytes[offset + i].toInt() and 0xFF).toString()
        }
}
