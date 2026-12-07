# :core-bluetooth — Transporte Bluetooth (Integrante 3)

Liga os celulares por **Bluetooth Clássico (RFCOMM)** em topologia estrela, separa os quadros no stream e distribui os IPs virtuais `10.0.0.2..254`.

## API pública

Só estas classes ficam visíveis fora do módulo. Sockets, framing e handshake são `internal`.

| Classe | Para quê |
|---|---|
| `BluetoothPermissions` | `required`: permissões que a tela deve pedir. `hasAll(ctx)` / `missing(ctx)`. |
| `BluetoothDiscovery` | `availability()` (`READY`, `DISABLED`, `MISSING_PERMISSION`, `UNSUPPORTED`) e `listPairedDevices()`. |
| `BluetoothPeer` | Nome e MAC de um aparelho pareado. |
| `BluetoothStarTransport` | Implementa `StarBluetoothTransport`. Tem `startAsGateway()`, `startAsClient(mac)`, `stop()` e `myVirtualIp`. |
| `GatewayRejectedException` | O cliente tentou entrar com a rede cheia (7 clientes). |

## Como integrar (`:app`)

Adicione `implementation(project(":core-bluetooth"))`. O `:core-contracts` e as coroutines vêm junto.

**Pré-requisitos:**
- os aparelhos já estão **pareados** nas configurações do Android;
- as `BluetoothPermissions.required` foram concedidas;
- o Bluetooth está ligado (`availability() == READY`).

### Gateway

```kotlin
val transport = BluetoothStarTransport(context, scope)
transport.startAsGateway()                       // aceita clientes em segundo plano
val meuIp = NetworkConstants.GATEWAY_VIRTUAL_IP  // "10.0.0.1"

val router = StarRouterEngine(meuIp, transport, gatewayPort, scope)
router.start()
// Pedro: configurar TUN com addAddress(meuIp, 24)
```

### Cliente

```kotlin
val gateway = BluetoothDiscovery(context).listPairedDevices()
    .first { /* aparelho escolhido pelo usuário na tela */ }

val transport = BluetoothStarTransport(context, scope)
val meuIp = transport.startAsClient(gateway.macAddress) // suspende até receber o IP

val router = StarRouterEngine(meuIp, transport, null, scope)
router.start()
// Pedro: configurar TUN com addAddress(meuIp, 24)
```

**Ordem importante no cliente:** o IP só é conhecido **depois** do `startAsClient`. Por isso, a TUN e o `StarRouterEngine` devem ser criados depois dele. Os quadros que chegarem nesse meio tempo ficam guardados numa fila de até 64 quadros, e nenhum se perde.

**Desconexão:**
- Quando um cliente perde o Gateway, `connectedIps` fica vazio e `myVirtualIp` vira `null`. Para reconectar, basta chamar `startAsClient` de novo.
- No Gateway, o IP de um cliente que saiu volta para a faixa livre.

**Encerramento:** chame `transport.stop()`. Se o `scope` for cancelado, o transporte também se desliga sozinho.

## Comportamentos que o `:core-network` precisa saber

- **`sendFrame(ip, quadro)`:** envia para um vizinho direto. Devolve `false` se o IP não está conectado.
  - No cliente, o único vizinho é `10.0.0.1`.
  - No Gateway, os vizinhos são os clientes.
- **`receivedFrames`:** é uma fila com **um único consumidor**. Só o roteador deve coletá-la.
- **`ReceivedBluetoothFrame.senderVirtualIp`:** é o **vizinho** de onde o quadro veio pelo rádio, e não o autor do pacote. No cliente, vale sempre `10.0.0.1`. A origem real está no cabeçalho do quadro.
- **O handshake de IP é feito aqui.** É o primeiro quadro de cada conexão, com tipo `0xA0`/`0xA1`, e é consumido antes de chegar em `receivedFrames`. O roteador nunca o vê, então os tipos `HANDSHAKE_REQ`/`HANDSHAKE_ACK` do `OverlayFrameCodec` não são necessários.
- **Tamanho máximo do quadro:** 65.535 bytes (prefixo de 2 bytes). O maior quadro real tem 521 bytes (MTU 512 + cabeçalho 9).

## Limites

- **Máximo de 7 clientes**, por causa da piconet do Bluetooth Clássico.
- Só aceita aparelhos **pareados**, com conexão RFCOMM *secure* (criptografada).
- O emulador não tem Bluetooth: o teste real exige celulares físicos.

## Testes

Os testes JUnit em `src/test/` rodam no PC, sem celular: `StreamFramerTest`, `HandshakeTest` e `VirtualIpPoolTest`.
