package com.example.feature_vpn_ui

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole

/**
 * Versão com estado local e fluxo de permissão [VpnService.prepare] para uso direto.
 * O disparo do serviço real será conectado na Etapa 2.
 */
@Composable
fun VpnMainScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var uiState by remember { mutableStateOf(VpnUiState()) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            uiState = uiState.copy(isVpnActive = true)
        }
    }

    VpnMainScreen(
        state = uiState,
        onRoleSelected = { newRole ->
            val defaultIp = when (newRole) {
                NodeRole.GATEWAY -> NetworkConstants.GATEWAY_VIRTUAL_IP
                NodeRole.CLIENT -> "${NetworkConstants.SUBNET_PREFIX}2"
            }
            uiState = uiState.copy(role = newRole, virtualIp = defaultIp)
        },
        onToggleVpn = {
            if (uiState.isVpnActive) {
                uiState = uiState.copy(isVpnActive = false)
            } else {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    uiState = uiState.copy(isVpnActive = true)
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
    onToggleVpn: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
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

            Spacer(modifier = Modifier.weight(1f))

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
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start)
            ) {
                FilterChip(
                    selected = selectedRole == NodeRole.CLIENT,
                    onClick = { onRoleSelected(NodeRole.CLIENT) },
                    enabled = enabled,
                    label = { Text("Cliente") }
                )
                FilterChip(
                    selected = selectedRole == NodeRole.GATEWAY,
                    onClick = { onRoleSelected(NodeRole.GATEWAY) },
                    enabled = enabled,
                    label = { Text("Gateway") }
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
                virtualIp = NetworkConstants.GATEWAY_VIRTUAL_IP
            ),
            onRoleSelected = {},
            onToggleVpn = {}
        )
    }
}
