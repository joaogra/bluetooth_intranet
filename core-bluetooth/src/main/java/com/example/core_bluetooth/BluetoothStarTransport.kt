package com.example.core_bluetooth

import android.content.Context
import com.example.core_contracts.NetworkConstants
import com.example.core_contracts.NodeRole
import com.example.core_contracts.ReceivedBluetoothFrame
import com.example.core_contracts.StarBluetoothTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Implementação REAL do contrato [StarBluetoothTransport]. É esta classe que
 * o :app entrega ao módulo do João (:core-network).
 *
 * Junta tudo das etapas anteriores:
 *   Etapa 2 (RfcommServer/Client) -> abre os enlaces
 *   Etapa 3 (FrameReader/Writer)  -> separa os quadros
 *   Etapa 4 (Handshake + pool)    -> dá um IP para cada enlace
 *
 * O resultado é uma TABELA "IP virtual -> enlace", parecida com a tabela ARP
 * de uma rede Ethernet (que liga IP -> MAC). Quando o João pede "envie para
 * 10.0.0.3", olhamos a tabela e sabemos em qual socket escrever.
 *
 * `: StarBluetoothTransport` = esta classe IMPLEMENTA a interface. `override`
 * marca cada membro que a interface exige.
 *
 * @param scope escopo das coroutines de leitura. Normalmente o do VpnService:
 *   quando ele é cancelado, o transporte se desliga sozinho (ver [watchScope]).
 */
class BluetoothStarTransport(
    context: Context,
    private val scope: CoroutineScope,
) : StarBluetoothTransport {

    private val server = RfcommServer(context)
    private val client = RfcommClient(context)
    private val ipPool = VirtualIpPool()

    /** Um vizinho direto: o enlace e o escritor de quadros dele. */
    private class Peer(val link: BluetoothLink, val writer: FrameWriter)

    /**
     * A tabela IP -> vizinho.
     * - No Gateway: um item por cliente ("10.0.0.2" -> link do cliente A, ...).
     * - No Cliente: um item só ("10.0.0.1" -> link do Gateway).
     *
     * ConcurrentHashMap = mapa que aguenta várias threads lendo e escrevendo
     * ao mesmo tempo (cada cliente tem sua coroutine de leitura).
     */
    private val peers = ConcurrentHashMap<String, Peer>()

    // @Volatile = toda thread sempre enxerga o valor mais recente da variável.
    @Volatile
    private var role: NodeRole? = null

    private var scopeWatcher: Job? = null

    // ---------- Flows expostos ----------
    //
    // Padrão comum em Kotlin: uma versão Mutable PRIVADA (só nós alteramos)
    // e uma versão somente leitura PÚBLICA (os outros só observam).

    /**
     * StateFlow = "variável observável": sempre tem um valor atual, e quem
     * está observando é avisado a cada mudança. Ideal para estado
     * (quem está conectado agora).
     */
    private val _connectedIps = MutableStateFlow<Set<String>>(emptySet())
    override val connectedIps: StateFlow<Set<String>> = _connectedIps.asStateFlow()

    /**
     * Channel = uma FILA entre coroutines: as leituras do Bluetooth colocam
     * quadros de um lado, e o roteador do João tira do outro.
     *
     * Por que não um SharedFlow? Um SharedFlow DESCARTA itens quando ainda
     * ninguém está ouvindo. O roteador do João só é criado DEPOIS que o
     * cliente recebe o IP no handshake, então os primeiros quadros poderiam
     * se perder. A fila guarda até 64 quadros até alguém começar a ler. Se
     * encher, a leitura do Bluetooth espera (isso se chama backpressure).
     *
     * Detalhe: com Channel, cada quadro vai para UM único coletor. Está
     * certo aqui, porque só o roteador consome estes quadros.
     */
    private val frameQueue = Channel<ReceivedBluetoothFrame>(capacity = 64)
    override val receivedFrames: Flow<ReceivedBluetoothFrame> = frameQueue.receiveAsFlow()

    /**
     * IP virtual DESTE aparelho (null enquanto desconectado).
     * Gateway: sempre 10.0.0.1. Cliente: o IP recebido no handshake.
     *
     * Não faz parte do contrato, mas o :app precisa dele para configurar a
     * interface TUN do Pedro (addAddress) e o StarRouterEngine do João.
     */
    private val _myVirtualIp = MutableStateFlow<String?>(null)
    val myVirtualIp: StateFlow<String?> = _myVirtualIp.asStateFlow()

    // ======================= GATEWAY =======================

    /** Liga o modo Gateway: começa a aceitar clientes e distribuir IPs. */
    @Synchronized
    fun startAsGateway() {
        check(role == null) { "Transporte já iniciado como $role" }
        role = NodeRole.GATEWAY
        _myVirtualIp.value = NetworkConstants.GATEWAY_VIRTUAL_IP
        watchScope()

        server.start(scope) { link ->
            // Cada cliente ganha sua própria coroutine. Assim o loop de
            // accept() fica livre para receber o próximo imediatamente.
            scope.launch(Dispatchers.IO) { acceptClient(link) }
        }
    }

    private suspend fun acceptClient(link: BluetoothLink) {
        val writer = link.frameWriter()

        val ip = ipPool.allocate()
        if (ip == null) {
            // Rede cheia: avisa o cliente e desliga.
            runCatching { Handshake.sendRejection(writer) }
            link.close()
            return
        }

        try {
            Handshake.sendAssignment(writer, ip)
        } catch (e: IOException) {
            // Cliente caiu durante o handshake: devolve o IP.
            link.close()
            ipPool.release(ip)
            return
        }

        val peer = Peer(link, writer)
        register(ip, peer)
        readLoop(ip, peer, link.frameReader()) // fica aqui até o cliente desconectar
    }

    // ======================= CLIENTE =======================

    /**
     * Liga o modo Cliente: conecta no Gateway e espera receber um IP.
     * Se a conexão cair depois, basta chamar de novo para reconectar.
     *
     * @param gatewayMac MAC do Gateway (de BluetoothDiscovery.listPairedDevices).
     * @return o IP virtual recebido (ex: "10.0.0.2").
     * @throws GatewayRejectedException se a rede estiver cheia.
     * @throws IOException se não conseguir conectar.
     */
    suspend fun startAsClient(gatewayMac: String): String {
        synchronized(this) {
            check(role == null) { "Transporte já iniciado como $role" }
            role = NodeRole.CLIENT // reserva o papel enquanto conecta
        }

        try {
            val link = client.connect(gatewayMac)
            val reader = link.frameReader()

            val myIp = try {
                withContext(Dispatchers.IO) { Handshake.awaitAssignment(reader) }
            } catch (e: IOException) {
                link.close()
                throw e // `throw` repassa o erro para quem chamou
            }

            _myVirtualIp.value = myIp
            watchScope()

            // No cliente, o único vizinho é o Gateway.
            val gatewayIp = NetworkConstants.GATEWAY_VIRTUAL_IP
            val peer = Peer(link, link.frameWriter())
            register(gatewayIp, peer)
            scope.launch(Dispatchers.IO) { readLoop(gatewayIp, peer, reader) }

            return myIp
        } catch (e: Throwable) {
            // Qualquer falha (inclusive cancelamento): libera o papel para
            // permitir uma nova tentativa, e repassa o erro.
            role = null
            throw e
        }
    }

    // ================== ENVIO E RECEBIMENTO ==================

    /**
     * Envia um quadro ao vizinho dono de [targetVirtualIp].
     * Devolve false se o IP não está conectado ou a conexão caiu.
     *
     * No CLIENTE, só "10.0.0.1" existe na tabela. Quem decide mandar TUDO
     * para o Gateway é o motor de encaminhamento do João, não nós.
     */
    override suspend fun sendFrame(targetVirtualIp: String, frame: ByteArray): Boolean {
        val peer = peers[targetVirtualIp] ?: return false

        return withContext(Dispatchers.IO) {
            try {
                peer.writer.writeFrame(frame)
                true
            } catch (e: IOException) {
                unregister(targetVirtualIp, peer)
                false
            }
        }
    }

    /**
     * Lê quadros de um vizinho sem parar, colocando cada um na [frameQueue].
     * Termina quando a conexão cai (EOFException/IOException).
     *
     * Atenção: `senderVirtualIp` é o VIZINHO de onde o quadro veio pelo
     * rádio, não necessariamente quem criou o pacote. No cliente, todo quadro
     * vem de "10.0.0.1", mesmo que o pacote IP original seja do 10.0.0.3.
     */
    private suspend fun readLoop(ip: String, peer: Peer, reader: FrameReader) {
        try {
            while (true) {
                val frame = reader.readFrame() // bloqueia até chegar um quadro
                frameQueue.send(ReceivedBluetoothFrame(ip, frame))
            }
        } catch (e: IOException) {
            // O outro lado desconectou (ou chamamos stop()). Fim normal.
        } finally {
            // `finally` SEMPRE executa, com ou sem erro: garante a limpeza.
            unregister(ip, peer)
        }
    }

    // ===================== TABELA DE VIZINHOS =====================

    private fun register(ip: String, peer: Peer) {
        peers[ip] = peer
        publishIps()
    }

    private fun unregister(ip: String, peer: Peer) {
        // remove(ip, peer) só remove se o valor ainda for ESTE peer.
        // Evita apagar por engano um cliente novo que já recebeu o mesmo IP.
        if (!peers.remove(ip, peer)) return

        peer.link.close()
        when (role) {
            NodeRole.GATEWAY -> ipPool.release(ip) // IP volta para a faixa livre
            NodeRole.CLIENT -> { // perdemos o Gateway: volta ao estado inicial
                _myVirtualIp.value = null
                role = null
            }
            null -> Unit // já parado
        }
        publishIps()
    }

    private fun publishIps() {
        _connectedIps.value = peers.keys.toSet()
    }

    // ======================= PARADA =======================

    /**
     * Desliga tudo: para de aceitar clientes e fecha todos os enlaces.
     * Depois disso, dá para chamar startAsGateway/startAsClient de novo.
     */
    @Synchronized
    fun stop() {
        scopeWatcher?.cancel()
        scopeWatcher = null
        server.stop()
        role = null
        // Fechar o link destrava o readFrame() bloqueado com IOException,
        // e cada readLoop termina sozinho.
        peers.values.forEach { it.link.close() }
        peers.clear()
        ipPool.reset()
        publishIps()
        _myVirtualIp.value = null
        // Descarta quadros antigos que ficaram na fila.
        while (frameQueue.tryReceive().isSuccess) Unit
    }

    /**
     * Garante que o transporte se desliga quando o [scope] é cancelado
     * (ex: o VpnService foi encerrado), mesmo que ninguém chame [stop].
     *
     * Por que é necessário? accept() e readFrame() são chamadas bloqueantes
     * do Java e não percebem o cancelamento das coroutines. Só fechar os
     * sockets destrava elas. Esta coroutine fica "dormindo" em
     * awaitCancellation() e, quando o escopo é cancelado, o `finally` chama stop().
     */
    private fun watchScope() {
        if (scopeWatcher != null) return
        scopeWatcher = scope.launch {
            try {
                awaitCancellation() // dorme até ser cancelada
            } finally {
                // Só desliga se foi o ESCOPO que morreu. Se foi o próprio
                // stop() que cancelou esta coroutine, não há nada a fazer.
                if (!scope.isActive) stop()
            }
        }
    }
}
