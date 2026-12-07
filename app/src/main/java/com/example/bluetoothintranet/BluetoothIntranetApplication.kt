package com.example.bluetoothintranet

import android.app.Application
import com.example.feature_vpn_ui.IntranetVpnService

/**
 * Ponto de inicialização do aplicativo que registra a pilha real de rede
 * (:core-bluetooth + :core-network + :core-gateway) no [IntranetVpnService].
 */
class BluetoothIntranetApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        IntranetVpnService.sessionFactory = RealVpnSessionFactory()
    }
}
