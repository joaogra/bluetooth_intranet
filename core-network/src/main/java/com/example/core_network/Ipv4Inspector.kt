package com.example.core_network

data class Ipv4HeaderInfo(
    val version: Int,
    val headerLengthBytes: Int,
    val totalLenghtBytes: Int,
    val protocol: Int,
    val sourceIp: String,
    val destinationIp: String
)

object Ipv4Inspector{

    private const val MIN_IPV4_HEADER_SIZE = 20

    fun inspect(rawPacket: ByteArray) : Ipv4HeaderInfo? {

        // verifica se o tamanho do pacote é válido (pelo menos 20 bytes de cabeçalho)
        if (rawPacket.size < MIN_IPV4_HEADER_SIZE)
            return null

        val firstByte = rawPacket[0].toInt() and 0xFF
        val version = firstByte ushr 4
        if (version != 4) return null

        val ihl = firstByte and 0x0F
        val headerLength = ihl * 4
        if (rawPacket.size < headerLength) return null

        val totalLenght = ((rawPacket[2].toInt() and 0xFF) shl 8) or (rawPacket[3].toInt() and 0xFF)

        val protocol = rawPacket[9].toInt() and 0xFF

        val sourceIp = extractIpString(rawPacket, offset = 12)
        val destinationIp = extractIpString (rawPacket, offset = 16)

        return Ipv4HeaderInfo(
            version = version,
            headerLengthBytes = headerLength,
            totalLenghtBytes = totalLenght,
            protocol = protocol,
            sourceIp = sourceIp,
            destinationIp = destinationIp
        )

    }

    private fun extractIpString(packet: ByteArray, offset: Int): String {

        val b1 = packet[offset].toInt() and 0xff
        val b2 = packet[offset + 1].toInt() and 0xff
        val b3 = packet[offset + 2].toInt() and 0xff
        val b4 = packet[offset + 3].toInt() and 0xff

        return "$b1.$b2.$b3.$b4"

    }

    fun ipStringToBytes(ip: String): ByteArray {

        val parts = ip.split(".")
        require(parts.size == 4) {"Endereço IPv4 inválido: $ip"}
        return ByteArray(4) { index ->
            val value = parts[index].toInt()
            require(value in 0..255) {"Octeto fora do intervalo: $value"}
            value.toByte()
        }

    }



}

