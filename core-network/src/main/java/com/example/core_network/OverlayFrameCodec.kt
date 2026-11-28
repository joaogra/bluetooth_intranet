package com.example.core_network


// Tipo de quadro que vai trafegar na rede
enum class FrameType(val code: Byte) {
    IPV4_DATA(0x01), // Pacote com dados
    HANDSHAKE_REQ(0x02), // Cliente que acabou de chegar pedindo ip
    HANDSHAKE_ACK(0x03); // Gateway Respondendo com o ip

    companion object {
        fun fromCode(code: Byte): FrameType? {
            return entries.find { it.code == code }
        }
    }

}

// Formato do frame
data class OverlayFrame(
    val type: FrameType,
    val sourceVirtualIp: String,
    val destinationVirtualIp: String,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if(other !is OverlayFrame) return false
        return type == other.type &&
                sourceVirtualIp == other.sourceVirtualIp &&
                destinationVirtualIp == other.destinationVirtualIp &&
                payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + sourceVirtualIp.hashCode()
        result = 31 * result + destinationVirtualIp.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

//Classe que empacote e desempacota os quadros da Rede
object OverlayFrameCodec {

    const val HEADER_SIZE = 9 // 1B TIpo + 4B origem + 4B destino

    fun encode (frame: OverlayFrame): ByteArray {

        val srcBytes = Ipv4Inspector.ipStringToBytes(frame.sourceVirtualIp)
        val dstBytes = Ipv4Inspector.ipStringToBytes(frame.destinationVirtualIp)

        val packet = ByteArray(HEADER_SIZE + frame.payload.size)

        packet[0] = frame.type.code

        srcBytes.copyInto(destination = packet, destinationOffset = 1)
        dstBytes.copyInto(destination = packet, destinationOffset = 5)

        frame.payload.copyInto(destination = packet, destinationOffset = HEADER_SIZE)

        return packet
    }

    fun decode (rawFrame: ByteArray): OverlayFrame? {
        if (rawFrame.size < HEADER_SIZE) return null

        val type = FrameType.fromCode(rawFrame[0]) ?: return null

        val srcIp = Ipv4Inspector.ipByteToString(rawFrame, offset = 1)
        val dstIp = Ipv4Inspector.ipByteToString(rawFrame, offset = 5)

        val payload = rawFrame.copyOfRange(fromIndex = HEADER_SIZE, toIndex = rawFrame.size)

        return OverlayFrame(
            type = type,
            sourceVirtualIp = srcIp,
            destinationVirtualIp = dstIp,
            payload = payload
        )

    }


}
