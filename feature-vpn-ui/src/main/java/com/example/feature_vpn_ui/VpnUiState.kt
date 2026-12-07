package com.example.feature_vpn_ui

import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole

/**
 * Estado imutável da tela principal da VPN e rede estrela.
 */
data class VpnUiState(
    val role: NodeRole = NodeRole.CLIENT,
    val isVpnActive: Boolean = false,
    val connectionState: VpnConnectionState = VpnConnectionState.DISCONNECTED,
    val virtualIp: String = "Aguardando Gateway",
    val packetsSent: Long = 0L,
    val packetsReceived: Long = 0L,
    val allowedPackages: Set<String> = emptySet(),
    val connectedIps: Set<String> = emptySet(),
    val bluetoothStatus: BluetoothUiStatus = BluetoothUiStatus.READY,
    val pairedDevices: List<PairedBluetoothDevice> = emptyList(),
    val selectedGatewayMac: String? = null,
    val errorMessage: String? = null
) {
    val isBusyOrActive: Boolean
        get() = isVpnActive || connectionState != VpnConnectionState.DISCONNECTED
}
