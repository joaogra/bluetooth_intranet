# Plano de Implementação — Integrante 1 (`:feature-vpn-ui`)

**Responsável:** Pedro José  
**Objetivo:** Capturar o tráfego IPv4 do sistema operacional Android via `VpnService` (`TUN`), integrar com `:core-contracts` (`LocalPacketPort`, `NetworkConfig`, `StarBluetoothTransport`) e construir a interface em Jetpack Compose.

---

## Contratos de Integração (`:core-contracts`)

- `LocalPacketPort` (`core-contracts/.../LocalPacketPort.kt`)
  - `suspend fun onOutboundIpPacket(rawIpv4: ByteArray)` — recebe pacotes capturados do `TUN`.
  - `val inboundIpPackets: Flow<ByteArray>` — entrega pacotes de resposta para escrita no `TUN`.
- `NetworkConfig` (`core-contracts/.../NetworkConfig.kt`)
  - `NodeRole` (`GATEWAY`, `CLIENT`)
  - `NetworkConstants` (`SUBNET_PREFIX = "10.0.0."`, `GATEWAY_VIRTUAL_IP = "10.0.0.1"`, `VIRTUAL_MTU = 512`)
- `StarBluetoothTransport` (`core-contracts/.../StarBluetoothTransport.kt`)
  - `val connectedIps: StateFlow<Set<String>>` — lista de IPs virtuais conectados na rede estrela para exibição na UI.

---

## Etapa 0 — Preparação do Módulo e Infraestrutura de Teste Isolado

- [x] **0.1 Habilitar Jetpack Compose no módulo `:feature-vpn-ui`**
  - Adicionar `id("org.jetbrains.kotlin.plugin.compose")` em `feature-vpn-ui/build.gradle.kts`.
  - Habilitar `buildFeatures { compose = true }`.
  - Adicionar dependências (`compose-bom`, `material3`, `ui`, `ui-tooling-preview`, `activity-compose`, `lifecycle-runtime-ktx`).
- [x] **0.2 Conectar `:feature-vpn-ui` ao módulo `:app`**
  - Adicionar `implementation(project(":feature-vpn-ui"))` em `app/build.gradle.kts`.
  - Chamar a tela principal do `:feature-vpn-ui` em `app/src/main/java/com/example/bluetoothintranet/MainActivity.kt`.
  - *(Atenção equipe)* Corrigir typo em `settings.gradle.kts` (`:core-bluethooth` -> `:core-bluetooth`).
- [x] **0.3 Criar `FakeLocalPacketPort` para desenvolvimento isolado**
  - Implementar `LocalPacketPort` em memória/log para permitir testar o `VpnService` e os contadores da UI antes da integração com `:core-network`.

---

## Etapa 1 — Permissões, Manifest e UI Base

- [x] **1.1 Declarar `VpnService` no Manifest**
  - Em `feature-vpn-ui/src/main/AndroidManifest.xml`, registrar o `<service>` com `android:permission="android.permission.BIND_VPN_SERVICE"` e `<intent-filter>` `android.net.VpnService`.
  - Adicionar permissões de notificação/serviço em primeiro plano (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` e `POST_NOTIFICATIONS` para Android 13/14+).
- [x] **1.2 Modelar o estado da interface (`VpnUiState`)**
  - Campos: `role: NodeRole`, `isVpnActive: Boolean`, `virtualIp: String`, `packetsSent: Long`, `packetsReceived: Long`, `allowedPackages: Set<String>`, `connectedIps: Set<String>`.
- [x] **1.3 Construir tela principal em Jetpack Compose**
  - Seletor de modo (`NodeRole.GATEWAY` vs `NodeRole.CLIENT`).
  - Exibição do IP virtual atual (`10.0.0.X`) e status da VPN.
  - Botão de ativar/desativar rede.
- [x] **1.4 Implementar fluxo de permissão `VpnService.prepare()`**
  - Usar `rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult())`.
  - Se `VpnService.prepare(context)` retornar uma `Intent`, solicitar autorização ao usuário antes de iniciar o serviço; se retornar `null`, iniciar diretamente.

---

## Etapa 2 — Configuração do Túnel TUN (`VpnService`)

- [ ] **2.1 Criar `IntranetVpnService : VpnService()`**
  - Tratar `onStartCommand` com ações `ACTION_START` e `ACTION_STOP`, recebendo `NodeRole` e o IP virtual (`10.0.0.X`).
- [ ] **2.2 Configurar `VpnService.Builder`**
  - `addAddress("10.0.0.X", 24)`
  - `addRoute("0.0.0.0", 0)`
  - `addDnsServer("8.8.8.8")`
  - `setMtu(NetworkConstants.VIRTUAL_MTU)` (`512`)
  - Chamar `establish()` e guardar o `ParcelFileDescriptor`.
- [ ] **2.3 Gerenciar ciclo de vida e encerramento seguro**
  - Implementar `onRevoke()` e `onDestroy()` para cancelar o `CoroutineScope` do serviço, fechar o `ParcelFileDescriptor` e atualizar o estado da UI para inativo.
- [ ] **2.4 Configurar Foreground Service (estabilidade no Samsung/One UI)**
  - Criar canal de notificação e chamar `startForeground(...)` ao subir a VPN para evitar que o sistema encerre o serviço em segundo plano.

---

## Etapa 3 — Leitura e Escrita de Pacotes (Coroutines + `LocalPacketPort`)

- [ ] **3.1 Abrir streams do descritor TUN**
  - Instanciar `FileInputStream(tunFd.fileDescriptor)` e `FileOutputStream(tunFd.fileDescriptor)`.
- [ ] **3.2 Coroutine de leitura (`TUN -> LocalPacketPort`)**
  - Em `Dispatchers.IO`, alocar buffer compatível com `VIRTUAL_MTU` (`512` bytes), ler com `input.read(buffer)` e, quando `length > 0`, enviar `buffer.copyOf(length)` para `localPacketPort.onOutboundIpPacket(...)`.
- [ ] **3.3 Coroutine de escrita (`LocalPacketPort -> TUN`)**
  - Em `Dispatchers.IO`, coletar `localPacketPort.inboundIpPackets` e gravar os bytes no `FileOutputStream`.
- [ ] **3.4 Tratamento de erros de I/O e cancelamento**
  - Capturar `IOException` ao encerrar o túnel sem gerar crash e garantir fechamento dos streams no `finally`.

---

## Etapa 4 — Filtro de Apps e Diagnóstico

- [ ] **4.1 Filtro de aplicativos permitidos**
  - Permitir escolher apps na UI e aplicar `builder.addAllowedApplication(packageName)` na criação do túnel (ou `addDisallowedApplication(context.packageName)` quando nenhum filtro restrito estiver ativo, evitando loop de tráfego do próprio app).
- [ ] **4.2 Contadores de pacotes em tempo real**
  - Expor `StateFlow` com contadores de pacotes enviados e recebidos (atualizados nos loops da Etapa 3) e observar `StarBluetoothTransport.connectedIps`.
- [ ] **4.3 Painel de diagnóstico na UI e teste no aparelho Samsung**
  - Exibir contadores e IPs conectados na tela Compose.
  - Validar captura de pacotes com o `FakeLocalPacketPort` via USB (`adb`) no celular Samsung.
