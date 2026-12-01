package com.example.feature_vpn_ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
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
 * Versão conectada ao [IntranetVpnService] com fluxo de permissão [VpnService.prepare],
 * filtro de aplicativos e painel de diagnóstico em tempo real.
 */
@Composable
fun VpnMainScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isServiceRunning by IntranetVpnService.isRunning.collectAsState()
    val packetsSent by IntranetVpnService.packetsSent.collectAsState()
    val packetsReceived by IntranetVpnService.packetsReceived.collectAsState()
    val bluetoothTransport = IntranetVpnService.bluetoothTransport
    val connectedIps by if (bluetoothTransport != null) {
        bluetoothTransport.connectedIps.collectAsState()
    } else {
        remember { mutableStateOf(emptySet()) }
    }

    var uiState by remember { mutableStateOf(VpnUiState()) }

    val startVpnService = {
        val intent = IntranetVpnService.startIntent(
            context = context,
            role = uiState.role,
            virtualIp = uiState.virtualIp,
            allowedPackages = uiState.allowedPackages
        )
        ContextCompat.startForegroundService(context, intent)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService()
        }
    }

    VpnMainScreen(
        state = uiState.copy(
            isVpnActive = isServiceRunning,
            packetsSent = packetsSent,
            packetsReceived = packetsReceived,
            connectedIps = connectedIps
        ),
        onRoleSelected = { newRole ->
            val defaultIp = when (newRole) {
                NodeRole.GATEWAY -> NetworkConstants.GATEWAY_VIRTUAL_IP
                NodeRole.CLIENT -> "${NetworkConstants.SUBNET_PREFIX}2"
            }
            uiState = uiState.copy(role = newRole, virtualIp = defaultIp)
        },
        onAllowedPackagesChanged = { updatedPackages ->
            uiState = uiState.copy(allowedPackages = updatedPackages)
        },
        onToggleVpn = {
            if (isServiceRunning) {
                context.startService(IntranetVpnService.stopIntent(context))
            } else {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    startVpnService()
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
    onAllowedPackagesChanged: (Set<String>) -> Unit = {},
    onToggleVpn: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAppPicker by remember { mutableStateOf(false) }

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

            RoleSelectorCard(
                selectedRole = state.role,
                enabled = !state.isVpnActive,
                onRoleSelected = onRoleSelected
            )

            AppFilterCard(
                allowedPackages = state.allowedPackages,
                enabled = !state.isVpnActive,
                onOpenPicker = { showAppPicker = true },
                onClearFilter = { onAllowedPackagesChanged(emptySet()) }
            )

            DiagnosticsCard(state = state)

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onToggleVpn,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = if (state.isVpnActive) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                }
            ) {
                Text(
                    text = if (state.isVpnActive) "Desativar Rede" else "Ativar Rede",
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (state.isVpnActive) {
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
                text = if (state.isVpnActive) "Status: Conectado" else "Status: Desconectado",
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
            apps.filter {
                it.appName.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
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
            state = VpnUiState(role = NodeRole.CLIENT, isVpnActive = false),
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
