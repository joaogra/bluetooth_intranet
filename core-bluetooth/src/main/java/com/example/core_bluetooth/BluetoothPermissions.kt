package com.example.core_bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Centraliza QUAIS permissões de Bluetooth o app precisa e se elas já foram
 * concedidas.
 *
 * Este módulo NÃO mostra o pop-up de permissão: pedir permissão exige uma
 * Activity (uma tela), e telas são responsabilidade do :feature-vpn-ui / :app.
 * Quem fizer a tela usa [required] para saber o que pedir.
 *
 * `object` em Kotlin = uma classe com uma única instância (singleton).
 * Usa-se direto pelo nome: `BluetoothPermissions.hasAll(context)`.
 */
object BluetoothPermissions {

    /**
     * Lista de permissões que precisam ser pedidas ao usuário em tempo de execução.
     *
     * - Android 12+ (API 31, código "S"): BLUETOOTH_CONNECT e BLUETOOTH_SCAN.
     * - Android 11 ou inferior: nenhuma. As permissões antigas são concedidas
     *   na instalação, então a lista fica vazia.
     *
     * Em Kotlin, `if` é uma EXPRESSÃO: ele devolve um valor, que vai direto
     * para a variável. (Não existe o operador ternário `a ? b : c` do Java.)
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

    /** Retorna as permissões de [required] que o usuário ainda NÃO concedeu. */
    fun missing(context: Context): List<String> =
        // `filter { ... }` percorre a lista e mantém só os itens em que o bloco
        // devolve true. `it` é o nome automático do item atual dentro do bloco.
        required.filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) !=
                PackageManager.PERMISSION_GRANTED
        }

    /** true se todas as permissões necessárias já foram concedidas. */
    fun hasAll(context: Context): Boolean = missing(context).isEmpty()
}
