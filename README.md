<div align="center">

# Muse Watch

**A Muse (Meta) no seu Galaxy Watch: fale com ela pelo pulso, veja o avatar animado e deixe
ela usar os sensores do relógio.**

[![Licença Apache 2.0](https://img.shields.io/badge/licen%C3%A7a-Apache%202.0-blue)](LICENSE)
![Wear OS 4+](https://img.shields.io/badge/Wear%20OS-4%2B-4285F4?logo=wearos&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)
![Python 3.11](https://img.shields.io/badge/Python-3.11%20(Chaquopy)-3776AB?logo=python&logoColor=white)
![Testado no Galaxy Watch7](https://img.shields.io/badge/testado-Galaxy%20Watch7-1428A0?logo=samsung&logoColor=white)

<img src="docs/images/capa.png" alt="Tela principal, Muse pensando, aviso de ação e tela ouvindo" width="100%">

[Baixar o APK](https://github.com/Danrleyhsz/muse-galaxy-watch/releases/latest) ·
[Instalar passo a passo](#instalação-passo-a-passo) ·
[Montar com ajuda de uma IA](docs/GUIA-COM-IA.md) ·
[English summary](#english-summary)

</div>

> [!IMPORTANT]
> **Projeto independente e não oficial.** Não é feito, apoiado nem mantido pela Meta. Ele usa
> o [Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk), que é oficial
> e de código aberto. "Muse" e "Meta" são marcas dos seus donos e aparecem aqui só para
> dizer com o que o app é compatível.

## O que ele faz

| | Função | Como funciona |
|---|---|---|
| 🗣️ | **Conversar por voz** | Toque no microfone, fale e ela entende sozinha quando você parou. A resposta aparece em balões e é falada **com a voz oficial da Muse**. |
| 🔁 | **Conversa contínua** | Depois da resposta, o relógio volta a ouvir por alguns segundos (no máximo 2 vezes seguidas, para o barulho da sala não entrar em ciclo). |
| ⌨️ | **Teclado** | Pergunte digitando; a resposta vem em texto. |
| 👋 | **"Hey Muse"** | Com a tela apagada ou em outro app, diga "Hey Muse" e ela acende já ouvindo. Usa o detector oficial do SDK, compilado para o relógio. |
| ⌚ | **Botão do relógio** | Segure o botão Home para abrir a Muse ouvindo (como assistente padrão). |
| 🧸 | **Avatar animado** | O avatar da **sua** Muse, de corpo inteiro, com as animações de acordar, conectando e trabalhando. Os vídeos vêm da sua conta e atualizam sozinhos. |
| 🖼️ | **Imagens da Muse** | Peça "me mostra uma foto de um cachorro no relógio": ela cria ou acha a imagem e o relógio mostra em tela cheia. Um toque fecha. |
| 📍 | **Avisos de ação** | Mostra o que a Muse está fazendo, como "❤️ Verificando batimento" ou "📍 Verificando localização". |
| 🧩 | **Atalhos** | Complicação para o mostrador e um bloco (tile), os dois abrindo a Muse já ouvindo. |
| 🔋 | **Economia** | O processador só fica acordado quando precisa (timer, alarme ou Hey Muse ligado). |

### O que a Muse pode fazer no seu relógio

Ao conectar, o relógio oferece estes comandos para a Muse. Ela usa quando a conversa pede:

| Comando | O que faz | Exemplo |
|---|---|---|
| `watch.heart_rate` | Mede o batimento cardíaco | "Qual o meu batimento agora?" |
| `watch.steps` | Passos de hoje | "Quantos passos eu dei hoje?" |
| `watch.battery` | Bateria do relógio | "Quanto de bateria tem o relógio?" |
| `watch.location` | Localização GPS do relógio | "Onde eu estou?" |
| `watch.find` | Toca e vibra o relógio | "Cadê meu relógio?" |
| `watch.timer` / `watch.timer_cancel` | Timer com alarme e notificação | "Põe um timer de 5 minutos." |
| `watch.message` | Mostra uma mensagem no pulso | "Me lembra no relógio de beber água." |
| `display.show_image` | Mostra uma imagem em tela cheia (mesmo nome e formato do comando do firmware oficial) | "Me mostra uma foto de um gato no relógio." |

A imagem vem do computador da Muse pela mesma conexão criptografada da conversa, sem precisar
de link público.

### Telas

<table>
<tr>
<td align="center" width="33%"><img src="docs/images/main.png" width="200"><br><sub><b>Tela principal</b><br>avatar de corpo inteiro; os botões somem sozinhos</sub></td>
<td align="center" width="33%"><img src="docs/images/ouvindo.png" width="200"><br><sub><b>Ouvindo</b><br>✕ cancela, ↑ envia na hora</sub></td>
<td align="center" width="33%"><img src="docs/images/pensando.png" width="200"><br><sub><b>Pensando</b><br>o avatar trabalha enquanto ela responde</sub></td>
</tr>
<tr>
<td align="center" width="33%"><img src="docs/images/aviso-de-acao.png" width="200"><br><sub><b>Aviso de ação</b><br>o que ela está fazendo no relógio</sub></td>
<td align="center" width="33%"><img src="docs/images/resposta.png" width="200"><br><sub><b>Resposta</b><br>balões e rolagem pela coroa</sub></td>
<td align="center" width="33%"><img src="docs/images/teclado.png" width="200"><br><sub><b>Teclado</b><br>perguntas digitadas</sub></td>
</tr>
<tr>
<td align="center" colspan="3"><img src="docs/images/imagem.png" width="30%"><br><sub><b>Imagem da Muse</b><br>tela cheia; um toque fecha</sub></td>
</tr>
</table>

Na tela principal, **deslize para a esquerda** para ver a conversa e **para a direita** para
voltar.

## O que você precisa

- Um **Galaxy Watch com Wear OS 4 ou mais novo** (testado no Galaxy Watch7). Outros relógios
  Wear OS 4+ devem funcionar, mas não foram testados.
- Um celular Android com o **app da Muse** e uma conta na Muse.
- Um **token do SDK**, criado em [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens).
- Um computador (Windows, Mac ou Linux) com o **adb**, que vem nas
  [Android SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools).
  O computador e o relógio precisam estar no mesmo Wi-Fi.

## Instalação passo a passo

### 1. Ligue a depuração no relógio

1. No relógio: **Configurações > Sobre o relógio > Software** e toque **7 vezes** em
   "Versão do software". Aparece "Modo de desenvolvedor ativado".
2. Volte e entre em **Opções do desenvolvedor**. Ligue **Depuração ADB** e **Depuração por Wi-Fi**.
3. Toque em **Depuração por Wi-Fi > Parear novo dispositivo**. O relógio mostra um IP, uma porta e
   um código.

### 2. Conecte o computador ao relógio

No computador, com o adb instalado (troque pelos números que o relógio mostrou):

```powershell
adb pair IP_DO_RELOGIO:PORTA_DE_PAREAMENTO
```

Digite o código do relógio. Depois conecte pela porta que aparece na tela principal de
"Depuração por Wi-Fi" (ela é diferente da porta de pareamento):

```powershell
adb connect IP_DO_RELOGIO:PORTA
```

### 3. Instale o app

Baixe o `muse-watch.apk` da [última versão](https://github.com/Danrleyhsz/muse-galaxy-watch/releases/latest)
e instale:

```powershell
adb install -r -g muse-watch.apk
```

O `-g` já concede as permissões (microfone, sensores, localização, Bluetooth). Se preferir
compilar você mesmo, veja [Compilar a partir do código](#compilar-a-partir-do-código).

### 4. Mande o seu token do SDK para o relógio

O token é comprido demais para digitar no relógio, então ele vai pelo adb (troque pelo seu token):

```powershell
adb shell am start -n com.musewatch/.MainActivity --es sdk_token mgst_SEU_TOKEN
```

O token fica salvo só dentro do app, no relógio. **Nunca publique o seu token.** Se ele vazar,
apague-o no site e crie outro.

### 5. Pareie com a Muse

1. No celular, deixe a **Localização ligada**. Sem ela, o Android bloqueia a busca por Bluetooth do
   app da Muse.
2. No app da Muse, ative **Configurações > Dispositivos > Dispositivos da comunidade**.
3. Abra o **Muse** no relógio e toque na tela para parear. O nome Bluetooth do relógio muda para
   `MuseGadgetXXXXXX` durante o pareamento e volta ao normal no fim.
4. No app da Muse: **Configurações > Dispositivos > +**, escolha `MuseGadgetXXXXXX` e, na tela de
   Wi-Fi, escolha **"Use current connection"**.

Pronto: o avatar aparece, e você já pode tocar no microfone e falar.

### 6. Opcional: "Hey Muse", botão do relógio e bateria

**Hey Muse.** Para a tela acender sozinha quando você disser "Hey Muse", o app precisa da
permissão de "sobrepor outros apps":

```powershell
adb shell appops set com.musewatch SYSTEM_ALERT_WINDOW allow
```

Para desligar, troque `allow` por `deny`.

**Botão do relógio.** Para abrir a Muse segurando o botão Home, deixe o app como assistente padrão:

```powershell
adb shell cmd role add-role-holder android.app.role.ASSISTANT com.musewatch
```
```powershell
adb shell settings put global setting_home_key_long_press googlevoiceassistant/googlevoiceassistant
```

Para voltar à Bixby:

```powershell
adb shell settings put global setting_home_key_long_press com.samsung.android.bixby.agent/com.samsung.android.bixby.WinkService
```

**Conexão estável.** Para a conexão com a Muse não cair quando o relógio economiza energia (Doze):

```powershell
adb shell dumpsys deviceidle whitelist +com.musewatch
```

Para desfazer, use `-com.musewatch`.

**Atalhos.** No mostrador, toque e segure > Personalizar > escolha um espaço de complicação >
**Muse**. Para o bloco, deslize até o fim dos blocos, toque em **+** e escolha **Muse**.

## Compilar a partir do código

Requisitos: **JDK 17** e o **Android SDK** (o jeito mais fácil é instalar o
[Android Studio](https://developer.android.com/studio)). O Gradle, as bibliotecas e o Python do
Chaquopy são baixados sozinhos na primeira compilação.

```powershell
git clone https://github.com/Danrleyhsz/muse-galaxy-watch.git
```
```powershell
cd muse-galaxy-watch
```
```powershell
./gradlew assembleDebug
```

O APK sai em `app/build/outputs/apk/debug/app-debug.apk`. No Android Studio, basta abrir a pasta,
escolher o relógio e clicar em **Run**.

### Testar a parte Python no computador

```powershell
pip install cryptography websockets==15.0.1 certifi
```
```powershell
python tools/test_watch_main.py
```

O teste faz o papel do app da Muse num pareamento completo e confere os comandos, a voz e o
avatar, sem rede e sem Bluetooth.

## Como funciona

```mermaid
flowchart LR
    subgraph Relogio["Galaxy Watch (este app)"]
        UI["MainActivity<br>telas, microfone, teclado"]
        SVC["MuseService<br>Bluetooth, sensores, Hey Muse"]
        PY["Python (Chaquopy)<br>Muse Gadget SDK oficial"]
        UI <--> PY
        SVC <--> PY
    end
    Celular["App da Muse<br>(celular)"] -- "pareamento por Bluetooth" --> SVC
    PY <-- "conexão criptografada (Noise)" --> Nuvem["Nuvem da Muse"]
```

- **`app/src/main/python/musegadget/`**: o cliente Linux do SDK oficial, **copiado sem alterações**.
  Ele cuida da criptografia do pareamento, da sessão segura com a nuvem da Muse e do registro
  dos comandos.
- **[Chaquopy](https://chaquo.com/chaquopy/)**: roda esse Python dentro do app Android.
- **`watch_main.py`**: liga o SDK ao relógio. Troca o BlueZ e o shell do Linux pelo Bluetooth e
  pelos sensores do Wear OS, pede a voz da Muse e baixa o avatar.
- **`MuseService.kt`**: servidor Bluetooth do pareamento, sensores, timers e o "Hey Muse" em
  segundo plano.
- **`MainActivity.kt`**, **`ChatUi.kt`**: as telas, inspiradas no app oficial da Meta para relógio
  (cores, tamanhos e posições medidos), com ícones e código próprios.
- **`AvatarView.kt`**: toca o vídeo do avatar com um shader OpenGL. Ele enquadra o corpo inteiro e
  recorta o fundo branco das animações que só existem com fundo claro, sem deixar contorno. No
  avatar pequeno, cada pixel junta 9 amostras do vídeo, para a borda não ficar serrilhada.
- **`ImageActivity.kt`**: mostra em tela cheia as imagens que a Muse manda (`display.show_image`).
- **`libmuse_wakeword.so`**: o detector oficial do "Hey Muse", compilado sem mudanças a partir de
  `linux/wakeword/build.sh` do SDK com o Android NDK r27c (32 e 64 bits).

## Privacidade e segurança

- O relógio conversa **direto com a Muse**: nenhum servidor intermediário, nenhum dado vai para
  terceiros.
- O token do SDK e as chaves do pareamento ficam só no armazenamento privado do app, no relógio.
- O "Hey Muse" roda **no próprio relógio**. Nada é enviado até ele ouvir a frase ou você tocar no
  microfone.
- Gravações sem fala (só silêncio ou ruído baixo) não são enviadas.

## Problemas comuns

| Problema | Solução |
|---|---|
| O app da Muse não acha o relógio | Ligue a Localização do celular e ative "Dispositivos da comunidade". Toque na tela do relógio para parear de novo (ou toque longo). |
| "Conectando…" não sai | Confira o Wi-Fi do relógio e se o token foi enviado (passo 4). Um token novo exige parear de novo. |
| Ela não ouve uma fala baixa | O limite de silêncio (`SILENCE_LEVEL` em `MainActivity.kt`) foi estimado. Diminua o valor. |
| O Hey Muse não abre a tela | Rode o comando `appops` do passo 6 e confira a permissão de microfone. |
| A conexão cai com a tela apagada | Rode o comando `deviceidle whitelist` do passo 6. |
| O batimento falha | O relógio precisa estar bem ajustado no pulso; fora do pulso o sensor não mede. |

## Limites conhecidos

- **Sem chamada de voz ao vivo.** O SDK tem `voice_call.py`, mas o servidor recusa
  `/api/voice/realtime` para dispositivos da comunidade (HTTP 403). Só a Meta pode liberar isso.
- **Voz:** a resposta é pedida em modo voz e o áudio vem de `/api/voice/tts-stream`. Se esse
  endereço falhar, o relógio lê a resposta com a voz do próprio relógio.
- **Hey Muse:** a Meta informa que o modelo foi treinado e medido com vozes sintéticas. No
  Galaxy Watch7 funcionou com voz real em português. Ouvir o tempo todo usa cerca de 7% de um
  núcleo do processador, então a bateria dura menos.
- **Passos** contam a partir da primeira leitura do dia feita pelo app; no primeiro dia o número
  pode ficar abaixo do Samsung Health.
- **Python 3.11:** o Chaquopy 3.12 não tem versão 32 bits, e o Galaxy Watch7 roda Android 32 bits.

## Montar com ajuda de uma IA

Não programa? O [guia com IA](docs/GUIA-COM-IA.md) traz o passo a passo e os textos prontos
para pedir ajuda ao **Claude** (Claude Code) ou a outra IA em cada etapa: instalar as
ferramentas, conectar o relógio, instalar o app, parear e resolver problemas.

## Projetos parecidos

Outras pessoas também levaram a Muse para o pulso, cada uma de um jeito. Vale conhecer:

| Projeto | Plataforma | Como funciona |
|---|---|---|
| [arvindavidson/lux-watch](https://github.com/arvindavidson/lux-watch) | Galaxy Watch | O mais completo da lista. Reescreve o protocolo do SDK em Kotlin e tem mostrador próprio, mensagens e imagens da Muse e chamada ao vivo (em beta). |
| [willbilec/muse-for-wear-os](https://github.com/willbilec/muse-for-wear-os) | Wear OS | Mensagens de voz gravadas no relógio, com a resposta lida pela voz do Android. Em desenvolvimento. |
| [Moldman570/muse-watch](https://github.com/Moldman570/muse-watch) | Wear OS | Segurar para falar e soltar para enviar. Protótipo baseado no Muse r1, de Cameron Pak. |
| [hypery11/muse-gadget-everywhere](https://github.com/hypery11/muse-gadget-everywhere) | Celular, tablet e TV Android | Também roda o SDK em Python com o Chaquopy, mas para telas maiores. |
| [taichman/muse-watch](https://github.com/taichman/muse-watch) | Apple Watch | Segurar para falar, com um Mac fazendo a ponte com a Muse. |

**O que este projeto traz de diferente:** o "Hey Muse" com o detector oficial do SDK, a resposta
sempre falada com a voz oficial da Muse, os comandos que usam os sensores do relógio (batimento,
passos, localização, achar o relógio e timer) e o cliente oficial em Python rodando **sem
alterações**, o que facilita acompanhar as atualizações do SDK.

## Créditos e licença

- [Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk) da Meta (Apache 2.0):
  o cliente Python e o detector do "Hey Muse".
- [Chaquopy](https://chaquo.com/chaquopy/) (MIT): Python dentro do Android.
- Detalhes de terceiros em [NOTICE](NOTICE).

Este projeto é distribuído sob a [Licença Apache 2.0](LICENSE).

---

## English summary

**Muse Watch** is an unofficial Wear OS app that turns a Samsung Galaxy Watch (Wear OS 4+, tested
on a Galaxy Watch7) into a Muse gadget, built on Meta's open-source
[Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk). The SDK's Python client
runs unchanged inside the app through Chaquopy.

- Talk by voice and hear replies in **Muse's own voice**, with follow-up listening and a keyboard.
- **"Hey Muse"** wake word, using the SDK's official detector compiled for the watch with the NDK.
- Your Muse's **animated avatar**, full body, with a UI modelled on Meta's watch app, and an OpenGL
  shader that cleanly removes white backdrops.
- Commands Muse can use on your wrist: heart rate, steps, battery, GPS location, find my watch,
  timers, messages and full-screen pictures (`display.show_image`, read from Muse's VM over the
  encrypted link).
- Home-button assistant, watch-face complication and tile.

Similar projects (lux-watch, muse-for-wear-os and others) are listed under
[Projetos parecidos](#projetos-parecidos).

Install: enable ADB over Wi-Fi on the watch, `adb install -r -g muse-watch.apk`, send your SDK
token with `adb shell am start -n com.musewatch/.MainActivity --es sdk_token mgst_…`, then pair from
the Muse app (Settings > Devices > +). Build with `./gradlew assembleDebug` (JDK 17 + Android SDK).
Licensed under Apache 2.0. Not affiliated with Meta.
