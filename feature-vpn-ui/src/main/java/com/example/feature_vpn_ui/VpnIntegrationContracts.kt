package com.example.feature_vpn_ui

import android.net.VpnService
import com.example.core_contracts.LocalPacketPort
import com.example.core_contracts.NodeRole
import com.example.core_contracts.StarBluetoothTransport
import kotlinx.coroutines.CoroutineScope

/**
 * Representa uma sessão de rede ativa (transporte Bluetooth + roteador estrela + NAT no Gateway).
 */
interface VpnNetworkSession {
    val virtualIp: String
    val localPacketPort: LocalPacketPort
    val bluetoothTransport: StarBluetoothTransport
    fun stop()
}

/**
 * Fábrica injetada pelo módulo :app para instanciar e conectar os módulos reais
 * (:core-bluetooth, :core-network e :core-gateway) dentro do ciclo de vida do [IntranetVpnService].
 */
fun interface VpnSessionFactory {
    suspend fun startSession(
        vpnService: VpnService,
        role: NodeRole,
        gatewayMac: String?,
        scope: CoroutineScope
    ): VpnNetworkSession
}

enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

enum class BluetoothUiStatus {
    UNSUPPORTED,
    MISSING_PERMISSION,
    DISABLED,
    READY
}

data class PairedBluetoothDevice(
    val name: String,
    val macAddress: String
)

/**
 * Ponte desacoplada para a UI consultar permissões, disponibilidade e dispositivos pareados
 * providos pelo módulo :core-bluetooth (injetada pelo :app).
 */
interface BluetoothUiController {
    val requiredPermissions: Array<String>
    fun checkStatus(): BluetoothUiStatus
    fun listPairedDevices(): List<PairedBluetoothDevice>
}
