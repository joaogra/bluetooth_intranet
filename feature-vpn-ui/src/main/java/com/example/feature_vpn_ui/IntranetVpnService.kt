package com.example.feature_vpn_ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.core_contracts.LocalPacketPort
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole
import com.example.core_contracts.StarBluetoothTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Serviço VPN responsável por configurar e manter o túnel TUN da intranet Bluetooth.
 */
class IntranetVpnService : VpnService() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private var tunInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Recebido ACTION_STOP. Encerrando túnel VPN.")
                stopTunnel()
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                val roleName = intent?.getStringExtra(EXTRA_ROLE) ?: NodeRole.CLIENT.name
                val role = runCatching { NodeRole.valueOf(roleName) }.getOrDefault(NodeRole.CLIENT)
                val virtualIp = intent?.getStringExtra(EXTRA_VIRTUAL_IP)
                    ?: defaultVirtualIpFor(role)
                val allowedPackages = intent?.getStringArrayListExtra(EXTRA_ALLOWED_PACKAGES)
                    ?.toSet()
                    .orEmpty()

                startTunnel(
                    role = role,
                    virtualIp = virtualIp,
                    allowedPackages = allowedPackages
                )
                return START_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    private fun startTunnel(
        role: NodeRole,
        virtualIp: String,
        allowedPackages: Set<String> = emptySet()
    ) {
        // Garante fechamento de túnel anterior antes de reconfigurar.
        closeTunInterface()
        serviceJob.cancelChildren()

        promoteToForeground(role = role, virtualIp = virtualIp)

        val builder = Builder()
            .setSession("BluetoothIntranet (${role.name})")
            .addAddress(virtualIp, SUBNET_PREFIX_LENGTH)
            .addRoute(DEFAULT_ROUTE_ADDRESS, DEFAULT_ROUTE_PREFIX_LENGTH)
            .addDnsServer(DEFAULT_DNS_SERVER)
            .setMtu(NetworkConstants.VIRTUAL_MTU)

        val filteredPackages = allowedPackages.filter { it != packageName }
        if (filteredPackages.isNotEmpty()) {
            filteredPackages.forEach { allowedPkg ->
                try {
                    builder.addAllowedApplication(allowedPkg)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Pacote permitido não encontrado: $allowedPkg", e)
                }
            }
        } else {
            try {
                builder.addDisallowedApplication(packageName)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Não foi possível excluir o próprio pacote da VPN.", e)
            }
        }

        val established = builder.establish()
        if (established == null) {
            Log.e(TAG, "Falha ao estabelecer interface TUN (permissão não concedida ou revogada).")
            stopTunnel()
            return
        }

        tunInterface = established
        _isRunning.value = true
        _packetsSent.value = 0L
        _packetsReceived.value = 0L
        startPacketLoops(established)
        Log.i(
            TAG,
            "Túnel TUN iniciado: role=$role, ip=$virtualIp/$SUBNET_PREFIX_LENGTH, mtu=${NetworkConstants.VIRTUAL_MTU}"
        )
    }

    private fun startPacketLoops(tunFd: ParcelFileDescriptor) {
        val port = localPacketPort
        val inputStream = FileInputStream(tunFd.fileDescriptor)
        val outputStream = FileOutputStream(tunFd.fileDescriptor)

        // Loop de leitura: TUN -> LocalPacketPort
        serviceScope.launch {
            val buffer = ByteArray(NetworkConstants.VIRTUAL_MTU)
            try {
                while (isActive) {
                    val length = inputStream.read(buffer)
                    if (length > 0) {
                        val packet = buffer.copyOf(length)
                        _packetsSent.update { it + 1 }
                        port.onOutboundIpPacket(packet)
                    } else if (length < 0) {
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.i(TAG, "Leitura do túnel TUN encerrada: ${e.message}")
            } finally {
                runCatching { inputStream.close() }
            }
        }

        // Loop de escrita: LocalPacketPort -> TUN
        serviceScope.launch {
            try {
                port.inboundIpPackets.collect { packet ->
                    if (packet.isNotEmpty()) {
                        outputStream.write(packet)
                        _packetsReceived.update { it + 1 }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.i(TAG, "Escrita no túnel TUN encerrada: ${e.message}")
            } finally {
                runCatching { outputStream.close() }
            }
        }
    }

    private fun stopTunnel() {
        serviceJob.cancelChildren()
        closeTunInterface()
        _isRunning.value = false
        _packetsSent.value = 0L
        _packetsReceived.value = 0L
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTunInterface() {
        try {
            tunInterface?.close()
        } catch (e: IOException) {
            Log.w(TAG, "Erro ao fechar descritor TUN.", e)
        } finally {
            tunInterface = null
        }
    }

    private fun promoteToForeground(role: NodeRole, virtualIp: String) {
        createNotificationChannel()
        val notification = buildNotification(role = role, virtualIp = virtualIp)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Bluetooth Intranet VPN",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém o túnel virtual da intranet Bluetooth ativo em segundo plano."
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(role: NodeRole, virtualIp: String): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val roleLabel = if (role == NodeRole.GATEWAY) "Gateway" else "Cliente"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Bluetooth Intranet ativa ($roleLabel)")
            .setContentText("IP virtual: $virtualIp | MTU: ${NetworkConstants.VIRTUAL_MTU}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, "Desativar", stopPendingIntent)
            .build()
    }

    override fun onRevoke() {
        Log.w(TAG, "Permissão de VPN revogada pelo sistema.")
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        Log.i(TAG, "IntranetVpnService destruído.")
        closeTunInterface()
        _isRunning.value = false
        _packetsSent.value = 0L
        _packetsReceived.value = 0L
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun defaultVirtualIpFor(role: NodeRole): String = when (role) {
        NodeRole.GATEWAY -> NetworkConstants.GATEWAY_VIRTUAL_IP
        NodeRole.CLIENT -> "${NetworkConstants.SUBNET_PREFIX}2"
    }

    companion object {
        private const val TAG = "IntranetVpnService"

        const val ACTION_START = "com.example.feature_vpn_ui.action.START"
        const val ACTION_STOP = "com.example.feature_vpn_ui.action.STOP"
        const val EXTRA_ROLE = "extra_role"
        const val EXTRA_VIRTUAL_IP = "extra_virtual_ip"
        const val EXTRA_ALLOWED_PACKAGES = "extra_allowed_packages"

        private const val CHANNEL_ID = "bluetooth_intranet_vpn"
        private const val NOTIFICATION_ID = 1001

        private const val SUBNET_PREFIX_LENGTH = 24
        private const val DEFAULT_ROUTE_ADDRESS = "0.0.0.0"
        private const val DEFAULT_ROUTE_PREFIX_LENGTH = 0
        private const val DEFAULT_DNS_SERVER = "8.8.8.8"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _packetsSent = MutableStateFlow(0L)
        val packetsSent: StateFlow<Long> = _packetsSent.asStateFlow()

        private val _packetsReceived = MutableStateFlow(0L)
        val packetsReceived: StateFlow<Long> = _packetsReceived.asStateFlow()

        @Volatile
        var localPacketPort: LocalPacketPort = FakeLocalPacketPort()

        @Volatile
        var bluetoothTransport: StarBluetoothTransport? = null

        fun startIntent(
            context: Context,
            role: NodeRole,
            virtualIp: String,
            allowedPackages: Set<String> = emptySet()
        ): Intent =
            Intent(context, IntranetVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ROLE, role.name)
                putExtra(EXTRA_VIRTUAL_IP, virtualIp)
                putStringArrayListExtra(EXTRA_ALLOWED_PACKAGES, ArrayList(allowedPackages))
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, IntranetVpnService::class.java).apply {
                action = ACTION_STOP
            }
    }
}
