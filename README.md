# Bluetooth Intranet & Gateway (Arquitetura Estrela)

Aplicativo Android desenvolvido para a disciplina de **Redes de Computadores** que cria uma intranet local transparente (Camadas 2 e 3) utilizando **Bluetooth Clássico (RFCOMM)** e `VpnService`. Apenas um dispositivo conectado à internet (**Gateway**) compartilha o acesso externo com os demais dispositivos offline conectados diretamente a ele.

---

## 🏗️ Arquitetura e Módulos

O projeto é dividido em módulos independentes conectados por interfaces em `:core-contracts`, permitindo desenvolvimento e testes paralelos:

* **`:core-contracts`** — Interfaces e modelos compartilhados entre os módulos.
* **`:feature-vpn-ui`** — Interface virtual (`VpnService` / `TUN`) e telas do aplicativo.
* **`:core-network`** — Encapsulamento de quadros, inspeção IPv4 e encaminhamento Estrela.
* **`:core-bluetooth`** — Gerenciamento de conexões RFCOMM e delimitação de quadros (*framing*).
* **`:core-gateway`** — Tradução de pacotes IPv4 crus para internet real (NAT em *user-space*).
* **`:app`** — Módulo integrador que instancia e conecta os módulos reais.

---

## 📋 Roteiro de Implementação por Integrante

### 👤 Integrante 1 — Interface Virtual e UI (`:feature-vpn-ui`) -> Pedro José
**Objetivo:** Capturar o tráfego IPv4 do sistema operacional Android e exibir o status da rede.

- [ ] **Etapa 1 (Permissões e UI Base):** Criar a tela principal em Jetpack Compose com seletor de modo (*Cliente* vs. *Gateway*), botão de ativar/desativar rede e solicitação de permissão `VpnService.prepare()`.
- [ ] **Etapa 2 (Configuração do Túnel TUN):** Estender `VpnService` configurando o IP virtual do nó (`10.0.0.X/24`), rota padrão (`0.0.0.0/0`), DNS (`8.8.8.8`) e **MTU = 512 bytes**.
- [ ] **Etapa 3 (Leitura e Escrita de Pacotes):** Implementar *Coroutines* lendo pacotes IPv4 crus do `FileInputStream` (enviando para `LocalPacketPort`) e escrevendo respostas no `FileOutputStream`.
- [ ] **Etapa 4 (Filtro e Diagnóstico):** Adicionar opção de filtrar apps permitidos (`addAllowedApplication`) e exibir contadores de pacotes enviados/recebidos na tela.

---

### 👤 Integrante 2 — Protocolo e Encaminhamento Estrela (`:core-network`) -> João Granatto
**Objetivo:** Gerenciar a sub-rede virtual (`10.0.0.0/24`), encapsular pacotes e direcionar o tráfego.

- [ ] **Etapa 1 (Codec de Quadros):** Criar o serializador/desserializador do cabeçalho próprio (`[Tipo: 1B] [IP_Origem: 4B] [IP_Destino: 4B] [Payload IPv4]`).
- [ ] **Etapa 2 (Inspetor IPv4):** Implementar leitura dos bytes 12 a 19 do cabeçalho IPv4 cru para extrair IP de origem e destino sem bibliotecas externas.
- [ ] **Etapa 3 (Motor de Encaminhamento Estrela):**
    - Se destino == IP local $\rightarrow$ entrega ao `LocalPacketPort` (SO).
    - Se destino $\in$ `10.0.0.2..254` (Intranet) $\rightarrow$ envia via `StarBluetoothTransport` ao cliente correspondente.
    - Se destino é externo $\rightarrow$ envia ao Gateway (`10.0.0.1`) ou aciona `InternetGatewayPort` (caso este nó seja o Gateway).
- [ ] **Etapa 4 (Testes Unitários):** Criar suíte JUnit simulando troca de pacotes entre 3 nós virtuais em memória.

---

### 👤 Integrante 3 — Transporte Bluetooth e Framing (`:core-bluetooth`)
**Objetivo:** Estabelecer enlaces físicos RFCOMM estáveis e garantir a integridade dos quadros.

- [ ] **Etapa 1 (Permissões e Descoberta):** Solicitar permissões de Bluetooth do Android (`BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`) e listar dispositivos pareados.
- [ ] **Etapa 2 (Sockets RFCOMM):** Implementar servidor multi-cliente no Gateway (`BluetoothServerSocket`) e cliente ponto a ponto nos demais nós (`BluetoothSocket`).
- [ ] **Etapa 3 (Stream Framer):** Implementar leitura e escrita com prefixo de tamanho de **2 bytes** (`DataInputStream.readFully`) para evitar fragmentação ou junção de quadros no stream contínuo.
- [ ] **Etapa 4 (Handshake de IP Virtual):** Ao conectar, atribuir automaticamente um IP livre da faixa `10.0.0.2..254` ao cliente e registrá-lo no mapa `IP <-> BluetoothSocket`.

---

### 👤 Integrante 4 — Saída para Internet / NAT (`:core-gateway`)
**Objetivo:** Traduzir pacotes IPv4 crus recebidos pelo Gateway em conexões reais com a internet.

- [ ] **Etapa 1 (Integração Nativa / Proxy):** Integrar biblioteca de pilha TCP/IP em *user-space* (`hev-socks5-tunnel` ou `tun2socks` via JNI) ou tradutor de sockets no módulo `:core-gateway`.
- [ ] **Etapa 2 (Proteção de Loop):** Garantir que todos os sockets abertos para a internet real utilizem `vpnService.protect(socket)` para não retornarem ao túnel virtual.
- [ ] **Etapa 3 (Fluxo Bidirecional NAT):** Receber pacotes IPv4 externos via `InternetGatewayPort.forwardToInternet()`, despachar pela interface Wi-Fi/4G e emitir os pacotes IPv4 de resposta no `Flow` de retorno.
- [ ] **Etapa 4 (Validação Isolada):** Testar resolução DNS (UDP porta 53) e requisições HTTP/HTTPS (TCP portas 80/443) em um dispositivo isolado.

---

## 🔀 Fluxo de Trabalho no Git

1. A branch `main` contém apenas código compilável.
2. Cada integrante trabalha na sua própria branch (`feat/vpn-ui`, `feat/core-network`, `feat/core-bluetooth`, `feat/core-gateway`).
3. Não alterar interfaces em `:core-contracts` sem alinhar com toda a equipe.
