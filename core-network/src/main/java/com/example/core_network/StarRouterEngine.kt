package com.example.core_network

import com.example.core_contracts.InternetGatewayPort
import com.example.core_contracts.LocalPacketPort
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.ReceivedBluetoothFrame
import com.example.core_contracts.StarBluetoothTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class StarRouterEngine(
    private val localVirtualIp: String,
    private val bluetoothTransport: StarBluetoothTransport,
    private val gatewayPort: InternetGatewayPort? = null,
    private val scope: CoroutineScope
) : LocalPacketPort {

    private val _inboundIpPackets = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val inboundIpPackets: Flow<ByteArray> = _inboundIpPackets.asSharedFlow()

    private var routingJob: Job? = null

    private val isGateway: Boolean
        get() = localVirtualIp == NetworkConstants.GATEWAY_VIRTUAL_IP

    // inicia a escuta dos quadros bluetooth e das respostas da internet
    fun start (){
        if (routingJob?.isActive == true) return

        routingJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                // rotina escutando o bluetooth
                bluetoothTransport.receivedFrames.collect { received ->
                    try {
                        handleIncomingBluetoothFrame(received)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Isola falhas de um pacote individual para não derrubar o loop do roteador.
                    }
                }
            }

            if(isGateway && gatewayPort != null) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    // se é o Gatway, tb escuta oq vem da internet
                    gatewayPort.internetResponses.collect { responseIpv4 ->
                        try {
                            handleInternetResponse(responseIpv4)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Isola falhas de encaminhamento para não encerrar a escuta da internet.
                        }
                    }
                }
            }

        }
    }

    fun stop(){
        routingJob?.cancel()
        routingJob = null
    }


    // Pacote gerado por um aplicativo do próprio dispositivo
    override suspend fun onOutboundIpPacket(rawIpv4: ByteArray){
        val header = Ipv4Inspector.inspect(rawIpv4) ?: return
        val dstIp = header.destinationIp

        when {
            // Pacote que gerei é pra mim mesmo
            dstIp == localVirtualIp -> {
                _inboundIpPackets.emit(rawIpv4)
            }

            // Esse dispositivo é o Gateway
            isGateway -> {
                if (isIntranetIp(dstIp)) {
                    // Destino esta na intranet -> manda o pacote pelo bluetooth
                    sendIpv4OverBluetooth(targetPhysicalIp = dstIp, finalDstIp = dstIp, rawIpv4 = rawIpv4)
                } else {

                    // Destino externo -> repassa pro outro módulo
                    gatewayPort?.forwardToInternet(rawIpv4)
                }
            }

            // Dispotivo é cliente -> tudo vai fisicamente pro Gateway
            else -> {
                sendIpv4OverBluetooth(
                    targetPhysicalIp = NetworkConstants.GATEWAY_VIRTUAL_IP,
                    finalDstIp = dstIp,
                    rawIpv4 = rawIpv4
                )
            }
        }
    }

    // Frame recebido do bluetooth de outro dispositivo

    private suspend fun handleIncomingBluetoothFrame(received: ReceivedBluetoothFrame){

        val frame = OverlayFrameCodec.decode(received.payload) ?: return


        if (frame.type != FrameType.IPV4_DATA) return

        val innerIpv4 = frame.payload
        val header = Ipv4Inspector.inspect(innerIpv4)?: return
        val dstIp = header.destinationIp

        when {
            // O pacote é pra mim -> Entrega pro SO
            dstIp == localVirtualIp -> {
                _inboundIpPackets.emit(innerIpv4)
            }

            // Sou o Gateway e o destino esta na intranet -> Manda pelo bluetooth
            isGateway && isIntranetIp(dstIp)-> {
                sendIpv4OverBluetooth(targetPhysicalIp = dstIp, finalDstIp = dstIp, rawIpv4 = innerIpv4)
            }

            // Sou o gateway e algum cliente quer usar a internet -> mando pra internet
            isGateway && !isIntranetIp(dstIp) -> {
                gatewayPort?.forwardToInternet(innerIpv4)
            }
        }


    }


    // Resposta da internet -> manda pro destinatário
    private suspend fun handleInternetResponse(rawIpv4: ByteArray) {

        val header = Ipv4Inspector.inspect(rawIpv4) ?: return
        val dstIp = header.destinationIp

        if(dstIp == localVirtualIp){
            _inboundIpPackets.emit(rawIpv4)
        }
        else if (isIntranetIp(dstIp)) {
            sendIpv4OverBluetooth(targetPhysicalIp = dstIp, finalDstIp = dstIp, rawIpv4 = rawIpv4)
        }
    }

    // Encapsula o pacote no protocolo criado e manda por bluetooth
    private suspend fun sendIpv4OverBluetooth(
        targetPhysicalIp: String,
        finalDstIp: String,
        rawIpv4: ByteArray
    ) {
        val overlayFrame = OverlayFrame(
            FrameType.IPV4_DATA,
            sourceVirtualIp = localVirtualIp,
            destinationVirtualIp = finalDstIp,
            payload = rawIpv4
        )

        val encodedBytes = OverlayFrameCodec.encode(overlayFrame)
        bluetoothTransport.sendFrame(targetVirtualIp = targetPhysicalIp, frame = encodedBytes)

    }

    private fun isIntranetIp(ip: String): Boolean {
        return ip.startsWith(NetworkConstants.SUBNET_PREFIX) && ip != NetworkConstants.GATEWAY_VIRTUAL_IP
    }

}

