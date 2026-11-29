package com.example.core_bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context

/**
 * Um aparelho Bluetooth que já foi pareado com este celular.
 *
 * `data class` = classe feita só para guardar dados. O Kotlin gera sozinho
 * equals(), hashCode(), toString() e copy(). Comparar dois BluetoothPeer com
 * `==` compara os CAMPOS, não o endereço de memória.
 *
 * @property name nome amigável ("Galaxy do João"), escolhido pelo dono do aparelho.
 * @property macAddress endereço físico (camada 2) do rádio, ex: "AA:BB:CC:11:22:33".
 *   É ele que usamos para abrir a conexão RFCOMM na Etapa 2.
 */
data class BluetoothPeer(
    val name: String,
    val macAddress: String,
)

/**
 * Estado do Bluetooth neste aparelho.
 * `enum class` = tipo com um conjunto fechado de valores possíveis.
 */
enum class BluetoothAvailability {
    /** O aparelho não tem rádio Bluetooth (ex: emulador). */
    UNSUPPORTED,

    /** Faltam permissões. A tela deve pedir [BluetoothPermissions.required]. */
    MISSING_PERMISSION,

    /** O rádio existe, mas está desligado nas configurações. */
    DISABLED,

    /** Tudo certo: dá para listar pareados e (na Etapa 2) conectar. */
    READY,
}

/**
 * Consulta o rádio Bluetooth do celular: se ele existe, se está ligado e
 * quais aparelhos já estão pareados.
 *
 * @param context qualquer Context do Android. Guardamos só o applicationContext,
 *   que vive enquanto o app vive. Guardar uma Activity aqui causaria memory leak.
 */
class BluetoothDiscovery(context: Context) {

    // `private val` = propriedade somente leitura, visível só dentro da classe.
    private val appContext: Context = context.applicationContext

    /**
     * O BluetoothAdapter representa o rádio Bluetooth físico do celular.
     *
     * O `?` em `BluetoothAdapter?` significa que o valor PODE ser null.
     * Aqui ele é null quando o aparelho não tem Bluetooth.
     * `?.` (safe call) = "se não for null, acessa; se for null, devolve null".
     */
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    /** Descobre em que estado o Bluetooth está agora. */
    fun availability(): BluetoothAvailability = when {
        // `when` sem argumento funciona como uma cadeia de if/else if:
        // a primeira condição verdadeira decide o resultado.
        adapter == null -> BluetoothAvailability.UNSUPPORTED
        !BluetoothPermissions.hasAll(appContext) -> BluetoothAvailability.MISSING_PERMISSION
        // Aqui o Kotlin já sabe que `adapter` não é null (por causa da 1ª linha).
        // Isso se chama "smart cast".
        !adapter.isEnabled -> BluetoothAvailability.DISABLED
        else -> BluetoothAvailability.READY
    }

    /**
     * Lista os aparelhos já PAREADOS com este celular.
     *
     * Pareamento é a "apresentação" entre dois rádios: eles trocam uma chave
     * secreta (o PIN de 6 dígitos que aparece na tela) e passam a se
     * reconhecer. Isso é feito UMA vez, nas configurações do Android. Depois
     * disso, o nosso app só precisa do MAC para conectar, sem novo pop-up.
     *
     * @throws IllegalStateException se o Bluetooth não estiver [BluetoothAvailability.READY].
     */
    // O Android Lint não consegue perceber que checamos a permissão dentro de
    // availability(). Esta anotação desliga o aviso falso neste método.
    @SuppressLint("MissingPermission")
    fun listPairedDevices(): List<BluetoothPeer> {
        val state = availability()
        // `check(condição) { mensagem }`: se a condição for falsa, lança
        // IllegalStateException com a mensagem. É um jeito curto de validar.
        check(state == BluetoothAvailability.READY) {
            "Bluetooth não está pronto: $state" // "$state" insere o valor no texto
        }

        // `?: return emptyList()` (operador Elvis): se o lado esquerdo for
        // null, executa o lado direito. Aqui nunca deve acontecer, mas o
        // compilador exige que o caso null seja tratado.
        val radio = adapter ?: return emptyList()

        // bondedDevices = conjunto de BluetoothDevice pareados.
        // `map { }` transforma cada item: BluetoothDevice -> BluetoothPeer.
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
