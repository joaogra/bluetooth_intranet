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
 * Implementação de [StarBluetoothTransport] sobre Bluetooth Clássico (RFCOMM).
 * É o objeto que o :app entrega ao StarRouterEngine do :core-network.
 *
 * Mantém uma tabela "IP virtual -> enlace" (papel semelhante ao ARP na Ethernet):
 * - Gateway: uma entrada por cliente ("10.0.0.2" -> enlace do cliente A, ...).
 * - Cliente: uma única entrada ("10.0.0.1" -> enlace do Gateway).
 *
 * Uso no Gateway:
 * ```
 * val transport = BluetoothStarTransport(context, scope)
 * transport.startAsGateway()
 * ```
 *
 * Uso no Cliente:
 * ```
 * val transport = BluetoothStarTransport(context, scope)
 * val meuIp = transport.startAsClient(gateway.macAddress) // ex: "10.0.0.2"
 * ```
 *
 * Pré-requisitos: aparelhos pareados, [BluetoothPermissions] concedidas e
 * Bluetooth ligado ([BluetoothAvailability.READY]).
 *
 * @param scope escopo das coroutines de leitura (ex: o do VpnService). Se for
 *   cancelado, o transporte se desliga sozinho.
 */
class BluetoothStarTransport(
    context: Context,
    private val scope: CoroutineScope,
) : StarBluetoothTransport {

    private val server = RfcommServer(context)
    private val client = RfcommClient(context)
    private val ipPool = VirtualIpPool()

    /** Vizinho direto: o enlace e seu escritor de quadros (um único por enlace). */
    private class Peer(val link: BluetoothLink, val writer: FrameWriter)

    /** Tabela IP virtual -> vizinho. Acessada pelas coroutines de leitura de cada cliente. */
    private val peers = ConcurrentHashMap<String, Peer>()

    @Volatile
    private var role: NodeRole? = null

    private var scopeWatcher: Job? = null

    private val _connectedIps = MutableStateFlow<Set<String>>(emptySet())

    /**
     * IPs dos vizinhos conectados agora.
     * Gateway: IPs dos clientes. Cliente: {"10.0.0.1"} enquanto conectado.
     */
    override val connectedIps: StateFlow<Set<String>> = _connectedIps.asStateFlow()

    /**
     * Fila de quadros recebidos. Usa Channel (e não SharedFlow) para não perder
     * quadros que chegam antes do roteador começar a coletar: no cliente, o
     * roteador só é criado depois do handshake. Guarda até 64 quadros; se
     * encher, a leitura do Bluetooth aguarda.
     *
     * Cada quadro é entregue a um único coletor: apenas o roteador deve coletar.
     */
    private val frameQueue = Channel<ReceivedBluetoothFrame>(capacity = 64)
    override val receivedFrames: Flow<ReceivedBluetoothFrame> = frameQueue.receiveAsFlow()

    private val _myVirtualIp = MutableStateFlow<String?>(null)

    /**
     * IP virtual deste aparelho, ou null enquanto desconectado.
     * Gateway: "10.0.0.1". Cliente: o IP recebido no handshake.
     * Usado para configurar a TUN (addAddress) e o StarRouterEngine.
     */
    val myVirtualIp: StateFlow<String?> = _myVirtualIp.asStateFlow()

    // ---------------------------------------------------------------- Gateway

    /** Inicia o modo Gateway: aceita clientes e distribui IPs em segundo plano. */
    @Synchronized
    fun startAsGateway() {
        check(role == null) { "Transporte já iniciado como $role" }
        role = NodeRole.GATEWAY
        _myVirtualIp.value = NetworkConstants.GATEWAY_VIRTUAL_IP
        watchScope()

        server.start(scope) { link ->
            // Uma coroutine por cliente, para o loop de accept seguir livre.
            scope.launch(Dispatchers.IO) { acceptClient(link) }
        }
    }

    /** Handshake com um novo cliente e leitura dos seus quadros até ele desconectar. */
    private suspend fun acceptClient(link: BluetoothLink) {
        val writer = link.frameWriter()

        val ip = ipPool.allocate()
        if (ip == null) {
            runCatching { Handshake.sendRejection(writer) }
            link.close()
            return
        }

        try {
            Handshake.sendAssignment(writer, ip)
        } catch (e: IOException) {
            link.close()
            ipPool.release(ip)
            return
        }

        val peer = Peer(link, writer)
        register(ip, peer)
        readLoop(ip, peer, link.frameReader())
    }

    // ---------------------------------------------------------------- Cliente

    /**
     * Inicia o modo Cliente: conecta ao Gateway e aguarda o IP do handshake.
     * Se a conexão cair depois, pode ser chamado de novo para reconectar.
     *
     * @param gatewayMac MAC do Gateway (de [BluetoothDiscovery.listPairedDevices]).
     * @return o IP virtual atribuído (ex: "10.0.0.2").
     * @throws GatewayRejectedException se a rede estiver cheia.
     * @throws IOException se não conseguir conectar.
     */
    suspend fun startAsClient(gatewayMac: String): String {
        synchronized(this) {
            check(role == null) { "Transporte já iniciado como $role" }
            role = NodeRole.CLIENT
        }

        try {
            val link = client.connect(gatewayMac)
            val reader = link.frameReader()

            val myIp = try {
                withContext(Dispatchers.IO) { Handshake.awaitAssignment(reader) }
            } catch (e: IOException) {
                link.close()
                throw e
            }

            _myVirtualIp.value = myIp
            watchScope()

            val gatewayIp = NetworkConstants.GATEWAY_VIRTUAL_IP
            val peer = Peer(link, link.frameWriter())
            register(gatewayIp, peer)
            scope.launch(Dispatchers.IO) { readLoop(gatewayIp, peer, reader) }

            return myIp
        } catch (e: Throwable) {
            role = null // libera para nova tentativa
            throw e
        }
    }

    // ------------------------------------------------------ Envio e recepção

    /**
     * Envia um quadro ao vizinho dono de [targetVirtualIp].
     * No cliente, apenas "10.0.0.1" existe; no Gateway, os IPs dos clientes.
     *
     * @return false se o IP não está conectado ou a conexão caiu durante o envio.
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
     * Lê quadros de um vizinho e os coloca em [frameQueue] até a conexão cair.
     *
     * `senderVirtualIp` é o vizinho de onde o quadro veio pelo rádio, não o autor
     * do pacote: no cliente, todo quadro vem de "10.0.0.1".
     */
    private suspend fun readLoop(ip: String, peer: Peer, reader: FrameReader) {
        try {
            while (true) {
                val frame = reader.readFrame()
                frameQueue.send(ReceivedBluetoothFrame(ip, frame))
            }
        } catch (e: IOException) {
            // Desconexão do outro lado ou stop().
        } finally {
            unregister(ip, peer)
        }
    }

    // ------------------------------------------------------ Tabela de vizinhos

    private fun register(ip: String, peer: Peer) {
        peers[ip] = peer
        publishIps()
    }

    /** Remove o vizinho, fecha o enlace e libera o IP (Gateway) ou o estado (Cliente). */
    private fun unregister(ip: String, peer: Peer) {
        // Só remove se ainda for este peer, para não apagar um cliente novo que recebeu o mesmo IP.
        if (!peers.remove(ip, peer)) return

        peer.link.close()
        when (role) {
            NodeRole.GATEWAY -> ipPool.release(ip)
            NodeRole.CLIENT -> {
                _myVirtualIp.value = null
                role = null
            }
            null -> Unit
        }
        publishIps()
    }

    private fun publishIps() {
        _connectedIps.value = peers.keys.toSet()
    }

    // ---------------------------------------------------------------- Parada

    /**
     * Para de aceitar clientes e fecha todos os enlaces.
     * Depois disso, startAsGateway/startAsClient podem ser chamados de novo.
     */
    @Synchronized
    fun stop() {
        scopeWatcher?.cancel()
        scopeWatcher = null
        server.stop()
        role = null
        // Fechar os enlaces destrava os readFrame() bloqueados e encerra cada readLoop.
        peers.values.forEach { it.link.close() }
        peers.clear()
        ipPool.reset()
        publishIps()
        _myVirtualIp.value = null
        while (frameQueue.tryReceive().isSuccess) Unit // descarta quadros antigos
    }

    /**
     * Chama [stop] quando o [scope] é cancelado. Necessário porque accept() e
     * readFrame() são bloqueantes e só são destravados fechando os sockets.
     */
    private fun watchScope() {
        if (scopeWatcher != null) return
        scopeWatcher = scope.launch {
            try {
                awaitCancellation()
            } finally {
                // Só para se foi o escopo que morreu (não o próprio stop()).
                if (!scope.isActive) stop()
            }
        }
    }
}
