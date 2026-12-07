package com.example.feature_vpn_ui

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LaunchableApp(
    val appName: String,
    val packageName: String
)

/**
 * Versão conectada ao [IntranetVpnService] e ao [BluetoothUiController], gerenciando
 * permissões de Bluetooth, Notificações e [VpnService.prepare], seleção do Gateway pareado,
 * filtro de aplicativos e painel de diagnóstico em tempo real.
 */
@Composable
fun VpnMainScreen(
    bluetoothController: BluetoothUiController? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isServiceRunning by IntranetVpnService.isRunning.collectAsState()
    val connectionState by IntranetVpnService.connectionState.collectAsState()
    val activeVirtualIp by IntranetVpnService.activeVirtualIp.collectAsState()
    val packetsSent by IntranetVpnService.packetsSent.collectAsState()
    val packetsReceived by IntranetVpnService.packetsReceived.collectAsState()
    val connectedIps by IntranetVpnService.connectedIps.collectAsState()
    val serviceError by IntranetVpnService.errorMessage.collectAsState()

    var uiState by remember { mutableStateOf(VpnUiState()) }
    var localError by remember { mutableStateOf<String?>(null) }

    val refreshBluetoothState: () -> Unit = {
        if (bluetoothController != null) {
            val status = bluetoothController.checkStatus()
            val devices = if (status == BluetoothUiStatus.READY) {
                runCatching { bluetoothController.listPairedDevices() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val currentSelection = uiState.selectedGatewayMac
            val validSelection = when {
                currentSelection != null && devices.any { it.macAddress == currentSelection } -> currentSelection
                devices.size == 1 -> devices.first().macAddress
                else -> null
            }
            uiState = uiState.copy(
                bluetoothStatus = status,
                pairedDevices = devices,
                selectedGatewayMac = validSelection
            )
        }
    }

    LaunchedEffect(bluetoothController) {
        refreshBluetoothState()
    }

    val startVpnService = {
        IntranetVpnService.clearError()
        localError = null
        val intent = IntranetVpnService.startIntent(
            context = context,
            role = uiState.role,
            virtualIp = if (uiState.role == NodeRole.GATEWAY) NetworkConstants.GATEWAY_VIRTUAL_IP else null,
            gatewayMac = if (uiState.role == NodeRole.CLIENT) uiState.selectedGatewayMac else null,
            allowedPackages = uiState.allowedPackages
        )
        ContextCompat.startForegroundService(context, intent)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService()
        } else {
            localError = "Permissão de VPN negada pelo usuário."
        }
    }

    val launchVpnPrepareOrStart = {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            startVpnService()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        // Mesmo que notificações sejam negadas, seguimos com a preparação da VPN.
        launchVpnPrepareOrStart()
    }

    val requestNotificationsAndStartVpn = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchVpnPrepareOrStart()
        }
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshBluetoothState()
    }

    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshBluetoothState()
    }

    val displayedIp = activeVirtualIp ?: when (uiState.role) {
        NodeRole.GATEWAY -> NetworkConstants.GATEWAY_VIRTUAL_IP
        NodeRole.CLIENT -> "Atribuído pelo Gateway"
    }

    VpnMainScreen(
        state = uiState.copy(
            isVpnActive = isServiceRunning,
            connectionState = connectionState,
            virtualIp = displayedIp,
            packetsSent = packetsSent,
            packetsReceived = packetsReceived,
            connectedIps = connectedIps,
            errorMessage = serviceError ?: localError
        ),
        onRoleSelected = { newRole ->
            localError = null
            IntranetVpnService.clearError()
            uiState = uiState.copy(role = newRole)
        },
        onGatewaySelected = { mac ->
            localError = null
            IntranetVpnService.clearError()
            uiState = uiState.copy(selectedGatewayMac = mac)
        },
        onRefreshBluetooth = {
            localError = null
            refreshBluetoothState()
        },
        onRequestBluetoothPermission = {
            val perms = bluetoothController?.requiredPermissions ?: emptyArray()
            if (perms.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(perms)
            } else {
                refreshBluetoothState()
            }
        },
        onRequestEnableBluetooth = {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        },
        onAllowedPackagesChanged = { updatedPackages ->
            uiState = uiState.copy(allowedPackages = updatedPackages)
        },
        onToggleVpn = {
            if (isServiceRunning || connectionState == VpnConnectionState.CONNECTING) {
                context.startService(IntranetVpnService.stopIntent(context))
            } else {
                refreshBluetoothState()
                val btStatus = bluetoothController?.checkStatus() ?: BluetoothUiStatus.READY
                when (btStatus) {
                    BluetoothUiStatus.UNSUPPORTED -> {
                        localError = "Este dispositivo não possui rádio Bluetooth."
                    }

                    BluetoothUiStatus.MISSING_PERMISSION -> {
                        localError = "Conceda as permissões de Bluetooth para continuar."
                        val perms = bluetoothController?.requiredPermissions ?: emptyArray()
                        if (perms.isNotEmpty()) {
                            bluetoothPermissionLauncher.launch(perms)
                        }
                    }

                    BluetoothUiStatus.DISABLED -> {
                        localError = "Ligue o Bluetooth antes de ativar a rede."
                        enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    }

                    BluetoothUiStatus.READY -> {
                        if (uiState.role == NodeRole.CLIENT && uiState.selectedGatewayMac == null) {
                            localError = "Selecione um aparelho pareado para atuar como Gateway."
                        } else {
                            localError = null
                            requestNotificationsAndStartVpn()
                        }
                    }
                }
            }
        },
        modifier = modifier
    )
}

/**
 * Tela principal de controle da VPN em Jetpack Compose.
 */
@Composable
fun VpnMainScreen(
    state: VpnUiState,
    onRoleSelected: (NodeRole) -> Unit,
    onGatewaySelected: (String) -> Unit = {},
    onRefreshBluetooth: () -> Unit = {},
    onRequestBluetoothPermission: () -> Unit = {},
    onRequestEnableBluetooth: () -> Unit = {},
    onAllowedPackagesChanged: (Set<String>) -> Unit = {},
    onToggleVpn: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAppPicker by remember { mutableStateOf(false) }
    val controlsEnabled = !state.isBusyOrActive

    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Bluetooth Intranet",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            StatusCard(state = state)

            if (state.errorMessage != null) {
                ErrorCard(message = state.errorMessage)
            }

            RoleSelectorCard(
                selectedRole = state.role,
                enabled = controlsEnabled,
                onRoleSelected = onRoleSelected
            )

            BluetoothGatewayCard(
                state = state,
                enabled = controlsEnabled,
                onGatewaySelected = onGatewaySelected,
                onRefreshBluetooth = onRefreshBluetooth,
                onRequestBluetoothPermission = onRequestBluetoothPermission,
                onRequestEnableBluetooth = onRequestEnableBluetooth
            )

            AppFilterCard(
                allowedPackages = state.allowedPackages,
                enabled = controlsEnabled,
                onOpenPicker = { showAppPicker = true },
                onClearFilter = { onAllowedPackagesChanged(emptySet()) }
            )

            DiagnosticsCard(state = state)

            Spacer(modifier = Modifier.height(4.dp))

            val buttonText = when (state.connectionState) {
                VpnConnectionState.CONNECTED -> "Desativar Rede"
                VpnConnectionState.CONNECTING -> "Cancelar Conexão"
                VpnConnectionState.DISCONNECTED ->
                    if (state.isVpnActive) "Desativar Rede" else "Ativar Rede"
            }

            Button(
                onClick = onToggleVpn,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = if (state.isBusyOrActive) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Text(
                    text = buttonText,
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            selectedPackages = state.allowedPackages,
            onDismiss = { showAppPicker = false },
            onConfirm = { newSelection ->
                onAllowedPackagesChanged(newSelection)
                showAppPicker = false
            }
        )
    }
}

@Composable
private fun StatusCard(state: VpnUiState) {
    val statusText = when {
        state.connectionState == VpnConnectionState.CONNECTING -> "Status: Conectando..."
        state.isVpnActive || state.connectionState == VpnConnectionState.CONNECTED -> "Status: Conectado"
        else -> "Status: Desconectado"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (state.isVpnActive || state.connectionState == VpnConnectionState.CONNECTED) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "IP Virtual: ${state.virtualIp}",
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = "Modo atual: ${if (state.role == NodeRole.GATEWAY) "Gateway (com internet)" else "Cliente (offline)"}",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
private fun BluetoothGatewayCard(
    state: VpnUiState,
    enabled: Boolean,
    onGatewaySelected: (String) -> Unit,
    onRefreshBluetooth: () -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onRequestEnableBluetooth: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.role == NodeRole.CLIENT) {
                        "Gateway Bluetooth (Pareados)"
                    } else {
                        "Servidor Bluetooth (Gateway)"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = onRefreshBluetooth,
                    enabled = enabled
                ) {
                    Text("Atualizar")
                }
            }

            when (state.bluetoothStatus) {
                BluetoothUiStatus.UNSUPPORTED -> {
                    Text(
                        text = "Este aparelho não possui hardware Bluetooth (ex.: emulador).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                BluetoothUiStatus.MISSING_PERMISSION -> {
                    Text(
                        text = "Permissões de Bluetooth são necessárias para listar aparelhos pareados e abrir conexões RFCOMM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onRequestBluetoothPermission,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Conceder permissões Bluetooth")
                    }
                }

                BluetoothUiStatus.DISABLED -> {
                    Text(
                        text = "O Bluetooth está desligado. Ligue o rádio para iniciar a rede.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onRequestEnableBluetooth,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Ligar Bluetooth")
                    }
                }

                BluetoothUiStatus.READY -> {
                    if (state.role == NodeRole.GATEWAY) {
                        Text(
                            text = "Bluetooth pronto. Ao ativar, este celular aceitará conexões RFCOMM de até 7 clientes pareados e distribuirá IPs na faixa 10.0.0.2..254.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (state.pairedDevices.isEmpty()) {
                        Text(
                            text = "Nenhum aparelho pareado encontrado. Pareie este celular com o celular Gateway nas configurações do Android e toque em Atualizar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "Selecione o aparelho pareado que está rodando em modo Gateway:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            state.pairedDevices.forEach { peer ->
                                val isSelected = peer.macAddress == state.selectedGatewayMac
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = enabled) {
                                            onGatewaySelected(peer.macAddress)
                                        }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = { onGatewaySelected(peer.macAddress) },
                                        enabled = enabled
                                    )
                                    Column(modifier = Modifier.padding(start = 8.dp)) {
                                        Text(
                                            text = peer.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = peer.macAddress,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleSelectorCard(
    selectedRole: NodeRole,
    enabled: Boolean,
    onRoleSelected: (NodeRole) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Modo do Dispositivo",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RoleOptionButton(
                    title = "Cliente",
                    subtitle = "Offline\n(recebe internet)",
                    selected = selectedRole == NodeRole.CLIENT,
                    enabled = enabled,
                    onClick = { onRoleSelected(NodeRole.CLIENT) },
                    modifier = Modifier.weight(1f)
                )
                RoleOptionButton(
                    title = "Gateway",
                    subtitle = "Com internet\n(compartilha rede)",
                    selected = selectedRole == NodeRole.GATEWAY,
                    enabled = enabled,
                    onClick = { onRoleSelected(NodeRole.GATEWAY) },
                    modifier = Modifier.weight(1f)
                )
            }
            if (!enabled) {
                Text(
                    text = "Desative a rede para alterar o modo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RoleOptionButton(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = when {
        selected && enabled -> MaterialTheme.colorScheme.primary
        selected && !enabled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        !selected && enabled -> MaterialTheme.colorScheme.surface
        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
    }
    val contentColor = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    }
    val borderColor = when {
        selected && enabled -> MaterialTheme.colorScheme.primary
        selected && !enabled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        enabled -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.aspectRatio(2.5f / 3f),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(width = if (selected) 2.dp else 1.5.dp, color = borderColor),
        shadowElevation = if (selected && enabled) 4.dp else 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = contentColor.copy(alpha = if (selected) 0.9f else 0.75f)
            )
        }
    }
}

@Composable
private fun AppFilterCard(
    allowedPackages: Set<String>,
    enabled: Boolean,
    onOpenPicker: () -> Unit,
    onClearFilter: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Filtro de Aplicativos",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (allowedPackages.isEmpty()) {
                    "Capturando todos os apps (exceto este aplicativo)."
                } else {
                    "Capturando apenas ${allowedPackages.size} app(s): ${allowedPackages.joinToString(", ")}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenPicker,
                    enabled = enabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Selecionar apps")
                }
                if (allowedPackages.isNotEmpty()) {
                    TextButton(
                        onClick = onClearFilter,
                        enabled = enabled
                    ) {
                        Text("Limpar")
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsCard(state: VpnUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Diagnóstico da Rede",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Pacotes enviados (TUN → Rede):",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = state.packetsSent.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Pacotes recebidos (Rede → TUN):",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = state.packetsReceived.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = if (state.connectedIps.isEmpty()) {
                    "Nós Bluetooth conectados: nenhum"
                } else {
                    "Nós Bluetooth conectados: ${state.connectedIps.joinToString(", ")}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AppPickerDialog(
    selectedPackages: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var tempSelection by remember(selectedPackages) { mutableStateOf(selectedPackages) }

    LaunchedEffect(Unit) {
        apps = loadLaunchableApps(context)
    }

    val filteredApps = remember(apps, searchQuery) {
        if (searchQuery.isBlank()) {
            apps
        } else {
            val q = searchQuery.trim().lowercase()
            apps.filter {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Selecionar aplicativos") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Buscar por nome ou pacote") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        val checked = app.packageName in tempSelection
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    tempSelection = if (checked) {
                                        tempSelection - app.packageName
                                    } else {
                                        tempSelection + app.packageName
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    tempSelection = if (isChecked) {
                                        tempSelection + app.packageName
                                    } else {
                                        tempSelection - app.packageName
                                    }
                                }
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = app.appName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(tempSelection) }) {
                Text("Aplicar (${tempSelection.size})")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        }
    )
}

private suspend fun loadLaunchableApps(context: Context): List<LaunchableApp> =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .asSequence()
            .mapNotNull { resolveInfo ->
                val pkg = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = resolveInfo.loadLabel(pm).toString()
                LaunchableApp(appName = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.appName.lowercase() }
            .toList()
    }

@Preview(showBackground = true)
@Composable
private fun VpnMainScreenClientPreview() {
    MaterialTheme {
        VpnMainScreen(
            state = VpnUiState(
                role = NodeRole.CLIENT,
                isVpnActive = false,
                pairedDevices = listOf(
                    PairedBluetoothDevice("Pixel Gateway", "AA:BB:CC:11:22:33")
                ),
                selectedGatewayMac = "AA:BB:CC:11:22:33"
            ),
            onRoleSelected = {},
            onToggleVpn = {}
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun VpnMainScreenGatewayActivePreview() {
    MaterialTheme {
        VpnMainScreen(
            state = VpnUiState(
                role = NodeRole.GATEWAY,
                isVpnActive = true,
                connectionState = VpnConnectionState.CONNECTED,
                virtualIp = NetworkConstants.GATEWAY_VIRTUAL_IP,
                packetsSent = 42,
                packetsReceived = 18,
                connectedIps = setOf("10.0.0.2", "10.0.0.3")
            ),
            onRoleSelected = {},
            onToggleVpn = {}
        )
    }
}
