package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context

/**
 * Aparelho Bluetooth já pareado com este celular.
 *
 * @property name nome amigável do aparelho (para exibir na tela).
 * @property macAddress endereço físico do rádio, ex: "AA:BB:CC:11:22:33".
 *   É o valor passado para [BluetoothStarTransport.startAsClient].
 */
data class BluetoothPeer(
    val name: String,
    val macAddress: String,
)

/** Estado do Bluetooth neste aparelho. */
enum class BluetoothAvailability {
    /** O aparelho não tem rádio Bluetooth (ex: emulador). */
    UNSUPPORTED,

    /** Faltam permissões: a tela deve pedir [BluetoothPermissions.required]. */
    MISSING_PERMISSION,

    /** O rádio está desligado: a tela pode pedir para ligar com `BluetoothAdapter.ACTION_REQUEST_ENABLE`. */
    DISABLED,

    /** Pronto para listar pareados e conectar. */
    READY,
}

/**
 * Consulta o rádio Bluetooth: se existe, se está ligado e quais aparelhos estão pareados.
 *
 * O pareamento é feito manualmente pelo usuário nas configurações do Android
 * (troca do PIN entre os dois aparelhos). O app só lê a lista resultante.
 *
 * Uso:
 * ```
 * val discovery = BluetoothDiscovery(context)
 * if (discovery.availability() == BluetoothAvailability.READY) {
 *     val pareados = discovery.listPairedDevices() // mostrar na tela para escolher o Gateway
 * }
 * ```
 */
class BluetoothDiscovery(context: Context) {

    private val appContext: Context = context.applicationContext

    /** Rádio Bluetooth do aparelho; null se não houver Bluetooth. */
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    /** Estado atual do Bluetooth. */
    fun availability(): BluetoothAvailability = when {
        adapter == null -> BluetoothAvailability.UNSUPPORTED
        !BluetoothPermissions.hasAll(appContext) -> BluetoothAvailability.MISSING_PERMISSION
        !adapter.isEnabled -> BluetoothAvailability.DISABLED
        else -> BluetoothAvailability.READY
    }

    /**
     * Aparelhos pareados com este celular, ordenados por nome.
     *
     * @throws IllegalStateException se o Bluetooth não estiver [BluetoothAvailability.READY].
     */
    @SuppressLint("MissingPermission") // permissão verificada em availability()
    fun listPairedDevices(): List<BluetoothPeer> {
        val state = availability()
        check(state == BluetoothAvailability.READY) { "Bluetooth não está pronto: $state" }

        val radio = adapter ?: return emptyList()

        return radio.bondedDevices
            .map { device ->
                BluetoothPeer(
                    name = device.name ?: "(sem nome)",
                    macAddress = device.address,
                )
            }
            .sortedBy { it.name }
    }
}
