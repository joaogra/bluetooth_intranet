package com.example.bluetoothintranet

import android.content.Context
import com.example.core_bluetooth.BluetoothAvailability
import com.example.core_bluetooth.BluetoothDiscovery
import com.example.core_bluetooth.BluetoothPermissions
import com.example.feature_vpn_ui.BluetoothUiController
import com.example.feature_vpn_ui.BluetoothUiStatus
import com.example.feature_vpn_ui.PairedBluetoothDevice

/**
 * Adapta a API pública do módulo :core-bluetooth para o contrato de UI do :feature-vpn-ui.
 */
class AndroidBluetoothUiController(context: Context) : BluetoothUiController {

    private val discovery = BluetoothDiscovery(context.applicationContext)

    override val requiredPermissions: Array<String>
        get() = BluetoothPermissions.required

    override fun checkStatus(): BluetoothUiStatus = when (discovery.availability()) {
        BluetoothAvailability.UNSUPPORTED -> BluetoothUiStatus.UNSUPPORTED
        BluetoothAvailability.MISSING_PERMISSION -> BluetoothUiStatus.MISSING_PERMISSION
        BluetoothAvailability.DISABLED -> BluetoothUiStatus.DISABLED
        BluetoothAvailability.READY -> BluetoothUiStatus.READY
    }

    override fun listPairedDevices(): List<PairedBluetoothDevice> =
        discovery.listPairedDevices().map { peer ->
            PairedBluetoothDevice(
                name = peer.name,
                macAddress = peer.macAddress
            )
        }
}
