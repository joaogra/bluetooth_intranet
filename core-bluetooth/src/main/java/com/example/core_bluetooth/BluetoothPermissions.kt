package com.example.core_bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Permissões de Bluetooth que o app precisa pedir em tempo de execução.
 *
 * Este módulo não mostra o pop-up de permissão, porque isso exige uma Activity.
 * A tela deve pedir [required] (ex: com `ActivityResultContracts.RequestMultiplePermissions`)
 * antes de usar [BluetoothDiscovery] ou [BluetoothStarTransport].
 *
 * Uso:
 * ```
 * val faltando = BluetoothPermissions.missing(context)
 * if (faltando.isNotEmpty()) launcher.launch(faltando.toTypedArray())
 * ```
 */
object BluetoothPermissions {

    /**
     * Permissões a pedir ao usuário.
     * - Android 12+ (API 31): BLUETOOTH_CONNECT e BLUETOOTH_SCAN.
     * - Android 11 ou inferior: nenhuma (as permissões antigas são concedidas na instalação).
     */
    val required: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            )
        } else {
            emptyArray()
        }

    /** Permissões de [required] que ainda não foram concedidas. */
    fun missing(context: Context): List<String> =
        required.filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) !=
                PackageManager.PERMISSION_GRANTED
        }

    /** true se todas as permissões necessárias já foram concedidas. */
    fun hasAll(context: Context): Boolean = missing(context).isEmpty()
}
