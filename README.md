# Bluetooth Intranet & Gateway (Arquitetura Estrela)

Aplicativo Android desenvolvido para a disciplina de **Redes de Computadores** que cria uma intranet local transparente (Camadas 2 e 3) utilizando **Bluetooth Clássico (RFCOMM)** e `VpnService`. Apenas um dispositivo conectado à internet (**Gateway**) compartilha o acesso externo com os demais dispositivos offline conectados diretamente a ele.

---

## 🏗️ Arquitetura e Módulos

O projeto é dividido em módulos independentes conectados por interfaces em `:core-contracts`, permitindo desenvolvimento e testes paralelos:

* **`:core-contracts`** — Interfaces e modelos compartilhados entre os módulos (`LocalPacketPort`, `StarBluetoothTransport`, `InternetGatewayPort`, `NodeRole`, `NetworkConstants`).
* **`:feature-vpn-ui`** — Interface virtual (`IntranetVpnService` / `TUN`), telas Jetpack Compose (`VpnMainScreen`), filtro de aplicativos e painel de diagnóstico.
* **`:core-network`** — Encapsulamento de quadros (`OverlayFrameCodec`), inspeção IPv4 (`Ipv4Inspector`) e encaminhamento Estrela (`StarRouterEngine`).
* **`:core-bluetooth`** — Gerenciamento de permissões/descoberta (`BluetoothPermissions`, `BluetoothDiscovery`), conexões RFCOMM multi-cliente (`BluetoothStarTransport`), delimitação de quadros (*framing*) e handshake de IP virtual (`10.0.0.2..254`).
* **`:core-gateway`** — Tradução de pacotes IPv4 crus (UDP e TCP) para internet real (`NatInternetGateway` com proteção de sockets via `VpnService.protect`).
* **`:app`** — Módulo integrador (`BluetoothIntranetApplication`, `RealVpnSessionFactory`, `AndroidBluetoothUiController`) que instancia e conecta os módulos reais.

---

## 📋 Roteiro de Implementação por Integrante

### 👤 Integrante 1 — Interface Virtual e UI (`:feature-vpn-ui`) -> Pedro José
**Objetivo:** Capturar o tráfego IPv4 do sistema operacional Android e exibir o status da rede.

- [x] **Etapa 1 (Permissões e UI Base):** Criar a tela principal em Jetpack Compose com seletor de modo (*Cliente* vs. *Gateway*), botão de ativar/desativar rede e solicitação de permissão `VpnService.prepare()`.
- [x] **Etapa 2 (Configuração do Túnel TUN):** Estender `VpnService` configurando o IP virtual do nó (`10.0.0.X/24`), rota padrão (`0.0.0.0/0`), DNS (`8.8.8.8`) e **MTU = 512 bytes**.
- [x] **Etapa 3 (Leitura e Escrita de Pacotes):** Implementar *Coroutines* lendo pacotes IPv4 crus do `FileInputStream` (enviando para `LocalPacketPort`) e escrevendo respostas no `FileOutputStream`.
- [x] **Etapa 4 (Filtro e Diagnóstico):** Adicionar opção de filtrar apps permitidos (`addAllowedApplication`) e exibir contadores de pacotes enviados/recebidos na tela.

---

### 👤 Integrante 2 — Protocolo e Encaminhamento Estrela (`:core-network`) -> João Granatto
**Objetivo:** Gerenciar a sub-rede virtual (`10.0.0.0/24`), encapsular pacotes e direcionar o tráfego.

- [x] **Etapa 1 (Codec de Quadros):** Criar o serializador/desserializador do cabeçalho próprio (`[Tipo: 1B] [IP_Origem: 4B] [IP_Destino: 4B] [Payload IPv4]`).
- [x] **Etapa 2 (Inspetor IPv4):** Implementar leitura dos bytes 12 a 19 do cabeçalho IPv4 cru para extrair IP de origem e destino sem bibliotecas externas.
- [x] **Etapa 3 (Motor de Encaminhamento Estrela):**
    - Se destino == IP local $\rightarrow$ entrega ao `LocalPacketPort` (SO).
    - Se destino $\in$ `10.0.0.2..254` (Intranet) $\rightarrow$ envia via `StarBluetoothTransport` ao cliente correspondente.
    - Se destino é externo $\rightarrow$ envia ao Gateway (`10.0.0.1`) ou aciona `InternetGatewayPort` (caso este nó seja o Gateway).
- [x] **Etapa 4 (Testes Unitários):** Criar suíte JUnit simulando troca de pacotes entre 3 nós virtuais em memória.

---

### 👤 Integrante 3 — Transporte Bluetooth e Framing (`:core-bluetooth`)
**Objetivo:** Estabelecer enlaces físicos RFCOMM estáveis e garantir a integridade dos quadros.

- [x] **Etapa 1 (Permissões e Descoberta):** Solicitar permissões de Bluetooth do Android (`BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`) e listar dispositivos pareados.
- [x] **Etapa 2 (Sockets RFCOMM):** Implementar servidor multi-cliente no Gateway (`BluetoothServerSocket`) e cliente ponto a ponto nos demais nós (`BluetoothSocket`).
- [x] **Etapa 3 (Stream Framer):** Implementar leitura e escrita com prefixo de tamanho de **2 bytes** (`DataInputStream.readFully`) para evitar fragmentação ou junção de quadros no stream contínuo.
- [x] **Etapa 4 (Handshake de IP Virtual):** Ao conectar, atribuir automaticamente um IP livre da faixa `10.0.0.2..254` ao cliente e registrá-lo no mapa `IP <-> BluetoothSocket`.

---

### 👤 Integrante 4 — Saída para Internet / NAT (`:core-gateway`)
**Objetivo:** Traduzir pacotes IPv4 crus recebidos pelo Gateway em conexões reais com a internet.

- [x] **Etapa 1 (Integração Nativa / Proxy):** Implementar tradutor de pacotes IPv4/UDP/TCP em *user-space* (`NatInternetGateway`) no módulo `:core-gateway`.
- [x] **Etapa 2 (Proteção de Loop):** Garantir que todos os sockets abertos para a internet real (`Socket` e `DatagramSocket`) utilizem `vpnService.protect(...)` para não retornarem ao túnel virtual.
- [x] **Etapa 3 (Fluxo Bidirecional NAT):** Receber pacotes IPv4 externos via `InternetGatewayPort.forwardToInternet()`, despachar pela interface Wi-Fi/4G e emitir os pacotes IPv4 de resposta no `Flow` de retorno respeitando o `MTU = 512`.
- [x] **Etapa 4 (Validação Isolada):** Criar testes unitários para inspeção de cabeçalhos IPv4, limites de MTU e geração de respostas TCP/UDP.

---

## 🛠️ Como Compilar e Rodar os Testes

### Compilar o APK de Debug
```bash
# Windows (PowerShell/CMD)
.\gradlew.bat :app:assembleDebug

# Linux / macOS
./gradlew :app:assembleDebug
```
O APK gerado fica em `app/build/outputs/apk/debug/app-debug.apk`.

### Executar Todos os Testes Unitários (31 testes)
```bash
# Windows
.\gradlew.bat :core-network:test :core-bluetooth:testDebugUnitTest :core-gateway:testDebugUnitTest :app:testDebugUnitTest

# Linux / macOS
./gradlew :core-network:test :core-bluetooth:testDebugUnitTest :core-gateway:testDebugUnitTest :app:testDebugUnitTest
```

---

## 📱 Como Usar nos Celulares

> **Pré-requisito:** o teste completo requer **2 ou mais celulares Android físicos** (emuladores não possuem rádio Bluetooth Clássico) previamente **pareados** nas configurações de Bluetooth do Android.

1. **Celular Gateway (com Wi-Fi ou 4G ativo):**
   - Abra o app, selecione o modo **Gateway** e toque em **Ativar Rede**.
   - Conceda as permissões de Bluetooth, Notificações e VPN.
   - O nó assume o IP `10.0.0.1` e passa a aceitar até 7 clientes pareados.
2. **Celular Cliente (offline — apenas Bluetooth ligado):**
   - Abra o app, selecione o modo **Cliente** e escolha o celular Gateway na lista de dispositivos pareados.
   - *(Opcional)* Use o **Filtro de Aplicativos** para limitar o tráfego a um navegador específico.
   - Toque em **Ativar Rede** e aceite a permissão de VPN.
   - O Cliente recebe automaticamente um IP virtual (`10.0.0.2`, `.3`, ...) via handshake e pode acessar a intranet e a internet através do Gateway.

---

## 🔀 Fluxo de Trabalho no Git

1. A branch `main` contém apenas código compilável.
2. Cada integrante trabalha na sua própria branch (`feat/vpn-ui`, `feat/core-network`, `feat/core-bluetooth`, `feat/core-gateway`).
3. Não alterar interfaces em `:core-contracts` sem alinhar com toda a equipe.
