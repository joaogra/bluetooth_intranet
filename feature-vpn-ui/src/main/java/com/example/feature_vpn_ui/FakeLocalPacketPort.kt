package com.example.feature_vpn_ui

import android.util.Log
import com.example.core_contracts.LocalPacketPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Implementação fake de [LocalPacketPort] para desenvolvimento e testes isolados
 * do módulo :feature-vpn-ui antes da integração com :core-network.
 */
class FakeLocalPacketPort : LocalPacketPort {

    private val _outboundPacketCount = MutableStateFlow(0L)
    val outboundPacketCount: StateFlow<Long> = _outboundPacketCount.asStateFlow()

    private val _inboundIpPackets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val inboundIpPackets: Flow<ByteArray> = _inboundIpPackets.asSharedFlow()

    override suspend fun onOutboundIpPacket(rawIpv4: ByteArray) {
        _outboundPacketCount.update { it + 1 }
        Log.d(TAG, "Pacote IPv4 capturado (${rawIpv4.size} bytes), total=${_outboundPacketCount.value}")
    }

    /**
     * Permite simular a chegada de um pacote de resposta para escrita no túnel TUN.
     */
    suspend fun emitTestInboundPacket(rawIpv4: ByteArray) {
        _inboundIpPackets.emit(rawIpv4)
    }

    companion object {
        private const val TAG = "FakeLocalPacketPort"
    }
}
