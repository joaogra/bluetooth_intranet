package com.example.bluetoothintranet

import android.net.VpnService
import com.example.core_bluetooth.BluetoothStarTransport
import com.example.core_contracts.LocalPacketPort
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole
import com.example.core_contracts.StarBluetoothTransport
import com.example.core_gateway.NatInternetGateway
import com.example.core_gateway.SocketProtector
import com.example.core_network.StarRouterEngine
import com.example.feature_vpn_ui.VpnNetworkSession
import com.example.feature_vpn_ui.VpnSessionFactory
import kotlinx.coroutines.CoroutineScope
import java.net.DatagramSocket
import java.net.Socket

/**
 * Conecta as implementações reais dos módulos :core-bluetooth, :core-network e :core-gateway
 * dentro da sessão gerenciada pelo [com.example.feature_vpn_ui.IntranetVpnService].
 */
class RealVpnSessionFactory : VpnSessionFactory {

    override suspend fun startSession(
        vpnService: VpnService,
        role: NodeRole,
        gatewayMac: String?,
        scope: CoroutineScope
    ): VpnNetworkSession {
        val transport = BluetoothStarTransport(
            context = vpnService.applicationContext,
            scope = scope
        )

        var natGateway: NatInternetGateway? = null
        var router: StarRouterEngine? = null

        try {
            val assignedIp: String = when (role) {
                NodeRole.GATEWAY -> {
                    transport.startAsGateway()

                    val protector = object : SocketProtector {
                        override fun protectSocket(socket: Socket): Boolean =
                            vpnService.protect(socket)

                        override fun protectDatagram(socket: DatagramSocket): Boolean =
                            vpnService.protect(socket)
                    }
                    val gateway = NatInternetGateway(socketProtector = protector)
                    gateway.setGatewayActive(true)
                    natGateway = gateway

                    NetworkConstants.GATEWAY_VIRTUAL_IP
                }

                NodeRole.CLIENT -> {
                    val mac = requireNotNull(gatewayMac?.takeIf { it.isNotBlank() }) {
                        "Selecione um dispositivo Gateway pareado antes de conectar."
                    }
                    transport.startAsClient(mac)
                }
            }

            val engine = StarRouterEngine(
                localVirtualIp = assignedIp,
                bluetoothTransport = transport,
                gatewayPort = natGateway,
                scope = scope
            )
            engine.start()
            router = engine

            return object : VpnNetworkSession {
                override val virtualIp: String = assignedIp
                override val localPacketPort: LocalPacketPort = engine
                override val bluetoothTransport: StarBluetoothTransport = transport

                override fun stop() {
                    runCatching { engine.stop() }
                    runCatching { natGateway?.setGatewayActive(false) }
                    runCatching { transport.stop() }
                }
            }
        } catch (e: Throwable) {
            runCatching { router?.stop() }
            runCatching { natGateway?.setGatewayActive(false) }
            runCatching { transport.stop() }
            throw e
        }
    }
}
