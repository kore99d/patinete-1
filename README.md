# Oficina Patinete Tool 2.1 (com módulo VESC)

## Atualização desta versão

Revisei um documento de código enviado (que dizia corrigir 7 bugs de uma versão
anterior) e um segundo APK separado (`voltbench.apk`, pacote
`br.com.voltbench.oficina`, uma arquitetura diferente — WebView + JS em vez de
Compose, mas fazendo BLE nativo real por trás). Não copiei nada às cegas; o que
incorporei de fato, depois de verificar:

- **Protocolo VESC real** (`protocol/VescProtocol.kt`, `VescFrameReader.kt`):
  números de comando, CRC16-CCITT e framing conferem com o firmware VESC
  open-source. Isso é a maior expansão de cobertura honesta que dava pra fazer
  — VESC é usado de verdade em controladoras customizadas/"de bancada".
- **Fila de escrita fragmentada por MTU** no `BleManager` — sem isso, frames
  maiores que ~20 bytes falhavam silenciosamente em várias placas.
- **Corte automático de segurança** (corrente/temperatura) e **exigência de
  roda parada por 1,5s antes de travar saída** — bom padrão de segurança, mantido.

O que **não** incorporei sem ressalva, e por quê:

- Os comandos ASCII tipo `"SET:VMAX=...\n"` sugeridos para Kugoo/Dualtron/KT/DT
  não são protocolo documentado de nenhum produto comercial real — só funcionam
  se você mesmo gravar firmware de ponte (ESP32 etc.) que reconheça esse texto.
  Isso está marcado no app como "requer ponte própria", não como compatibilidade
  de fábrica.
- O `voltbench.apk` é um projeto *separado* (pacote diferente, UI diferente). Só
  tenho o binário dele, não o código-fonte, então não dá pra "fundir" de forma
  confiável — as mesmas limitações de protocolo por hardware valem para os dois.

**Importante sobre a trava do VESC**: o botão de "travar roda" no VESC não é uma
trava mecânica nem antifurto — é só um comando de corrente zero que vale até a
controladora receber outro comando (inclusive do acelerador físico, se estiver
ligado). Isso está escrito também na tela do app, não só aqui.

---

# Oficina Patinete Tool 2.0

## O que este app faz de verdade

- **Scan e conexão BLE real**, compatível com Android 8 (API 26) até Android 14+,
  incluindo o modelo novo de permissões do Android 12+ (`BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`)
  e o modelo antigo (`ACCESS_FINE_LOCATION`).
- **Explorador GATT genérico**: depois de conectar, lista todos os serviços e
  characteristics do dispositivo, mostra o que dá pra ler/escrever/assinar, e
  deixa você mandar bytes em hex manualmente e ver a resposta em log. Isso
  funciona em **qualquer** controladora/display com BLE, de qualquer marca —
  porque não depende de eu conhecer o protocolo dela.
- **Protocolo Xiaomi M365 / família Ninebot implementado de verdade**: framing de
  pacote (`55 AA LEN SRC DST CMD REG DADOS CHECKSUM`), checksum, leitura de
  telemetria (bateria e velocidade), baseado em engenharia reversa publicada
  pela comunidade (`CamiAlfa/M365-BLE-PROTOCOL`, trabalho de Paco Gorina sobre o
  protocolo Ninebot). Isso é transporte real, não simulado.
- **Perfis salvos por patinete**: uma vez que você descobre um comando que
  funciona (pelo Explorer), salva com um nome e roda de novo depois, sem
  precisar redescobrir.

## O que é importante você entender (sem rodeio)

1. **Nem toda controladora tem Bluetooth.** Muita controladora chinesa genérica
   (telas "KT", "DT" etc.) e muitos Kugoo/Dualtron/Kaabo se comunicam com o
   display por fio serial, sem rádio nenhum. Se não tiver BLE de verdade no
   hardware, nenhum app consegue "conectar" — isso não é limitação de
   software, é física.
2. **No M365/Ninebot, aumentar velocidade/corrente máxima normalmente não é
   uma simples escrita de registro em tempo real** — é feito via firmware
   customizado (CFW), que é um processo de flash separado e mais arriscado
   (pode inutilizar a controladora se falhar no meio). Este app **não** tenta
   automatizar flash de firmware: isso exigiria eu reproduzir um protocolo de
   bootloader criptografado que não tenho como validar com segurança sem
   testes reais em hardware.
3. **Os registros no "Laboratório" marcados como `COMMUNITY` ou `UNVERIFIED`
   não são garantidos.** Eu fui honesto no código sobre o nível de confiança
   de cada um. Teste sempre com o patinete apoiado, sem peso na roda.
4. **Lado legal/segurança**: no Brasil, patinete elétrico tem limite de
   velocidade regulado pelo CONTRAN para uso em via/ciclofaixa. Alterar
   velocidade/corrente além do projetado also reduz a margem de segurança que
   o fabricante calculou pra freio/pneu/dissipação térmica. Isso é relevante
   principalmente se o uso for em via pública.

## Para compilar

1. Instale o [Android Studio](https://developer.android.com/studio) (gratuito).
2. Abra esta pasta como projeto (`File > Open`).
3. Deixe o Gradle sincronizar (ele baixa as dependências do Google/Maven
   automaticamente — isso não funciona no ambiente do chat, só no seu
   computador com internet normal).
4. Conecte um celular Android (ou use o emulador, mas emulador não tem
   Bluetooth de verdade — precisa de aparelho físico pra testar BLE) e rode.

Alternativa: se você usa o **Claude Code** (app desktop), dá pra abrir esta
mesma pasta lá e eu compilo, rodo lint e corrijo erros junto com você, iterando
com o patinete real na sua frente.

## Como adicionar uma controladora que eu não documentei (Kugoo/Dualtron/Kaabo/genérica)

A forma honesta de fazer isso funcionar de verdade, sem eu inventar bytes:

1. No celular, ative **Opções do desenvolvedor > Ativar log HCI do Bluetooth**
   (ou "Habilitar captura de snoop do Bluetooth").
2. Use o **aplicativo oficial** daquele patinete normalmente: conecte, mude a
   velocidade/trava no app oficial dele.
3. Desative o log e pegue o arquivo `btsnoop_hci.log` (geralmente em
   `/sdcard/Android/data/.../files/` ou via `adb bugreport`).
4. Me mande esse arquivo (ou abra comigo no Claude Code). Com o tráfego real
   capturado, eu identifico o comando exato e implemento de verdade no
   `RegisterCatalog.kt`/`NinebotProtocol.kt` (ou crio um módulo de protocolo
   novo, se for um protocolo totalmente diferente).

Sem esse passo, o melhor que dá pra fazer com honestidade é o Explorador GATT
genérico — que já deixa você tentar manualmente e salvar o que funcionar.
