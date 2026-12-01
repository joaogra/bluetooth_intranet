# Guia Rápido — Depuração por Wi-Fi (Samsung + ADB)

Pré-requisitos:
- Celular (Android 11+) e PC conectados na **mesma rede Wi-Fi**.
- **Opções do desenvolvedor** ativadas no Samsung (*Configurações → Sobre o telefone → Informações do software → tocar 7x em Número de compilação*).
- `adb` disponível no `PATH` (`C:\Android\Sdk\platform-tools`).

---

## 1. Ativar Depuração por Wi-Fi no celular

1. Acesse **Configurações → Opções do desenvolvedor**.
2. Ative a chave **Depuração por Wi-Fi**.
3. **Toque no texto "Depuração por Wi-Fi"** para abrir a tela de detalhes.

---

## 2. Pareamento (apenas na primeira vez)

1. Na tela de *Depuração por Wi-Fi*, toque em **Parear o dispositivo com um código de pareamento**.
2. Anote o **IP:PORTA** de pareamento e o **código de 6 dígitos**.
3. No terminal do PC, execute:

```powershell
adb pair 192.168.X.X:PORTA_PAREAMENTO
```

4. Digite o código de 6 dígitos quando solicitado.

---

## 3. Conectar ao dispositivo

1. Na tela principal de *Depuração por Wi-Fi*, anote o **Endereço IP e porta** exibidos no topo (a porta é diferente da usada no pareamento).
2. No terminal do PC, execute:

```powershell
adb connect 192.168.X.X:PORTA_CONEXAO
```

3. Verifique se o aparelho aparece listado:

```powershell
adb devices
```

---

## 4. Comandos úteis no dia a dia

- Compilar e instalar o app no celular conectado:
  ```powershell
  .\gradlew :app:installDebug
  ```
- Ver logs em tempo real:
  ```powershell
  adb logcat -s IntranetVpnService
  ```
- Desconectar sessão Wi-Fi:
  ```powershell
  adb disconnect 192.168.X.X:PORTA_CONEXAO
  ```
