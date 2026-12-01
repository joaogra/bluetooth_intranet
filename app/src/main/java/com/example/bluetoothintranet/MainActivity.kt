package com.example.bluetoothintranet

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.bluetoothintranet.ui.theme.BluetoothIntranetTheme
import com.example.feature_vpn_ui.VpnMainScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BluetoothIntranetTheme {
                VpnMainScreen()
            }
        }
    }
}