# Guia: instalar o Muse Watch com ajuda de uma IA

Este guia é para quem **não programa**. Uma IA que roda comandos no seu computador faz a parte
técnica, e você só segue o que ela pedir no relógio e no celular.

[← Voltar ao README](../README.md)

## Qual IA usar

- **Recomendado: [Claude Code](https://claude.com/claude-code)**, no aplicativo Claude para
  computador (aba **Code**) ou no terminal. Ele roda os comandos no seu computador, lê os erros e
  corrige sozinho.
- Outras IAs com acesso ao terminal também servem (por exemplo, assistentes dentro do
  VS Code). Uma IA só de chat também ajuda, mas aí **você** copia e cola cada comando.

> [!WARNING]
> **Nunca cole o seu token do SDK (`mgst_…`) num chat público, num print ou num repositório.**
> Mande o token só pelo comando do passo 4, no seu próprio computador. Se ele vazar, apague-o em
> [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens) e crie outro.

## Antes de começar

Tenha em mãos:

1. O Galaxy Watch carregado e no mesmo Wi-Fi do computador.
2. O celular com o app da Muse e a sua conta.
3. Um token do SDK criado em [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens).

No relógio, ligue o modo de desenvolvedor (a IA não consegue fazer isto por você):

1. **Configurações > Sobre o relógio > Software** e toque **7 vezes** em "Versão do software".
2. **Opções do desenvolvedor**: ligue **Depuração ADB** e **Depuração por Wi-Fi**.

## Os pedidos, etapa por etapa

Copie cada texto abaixo e mande para a IA, um de cada vez. Espere ela terminar antes do próximo.

### Etapa 1: preparar o computador

```text
Quero instalar no meu Galaxy Watch o app Muse Watch: https://github.com/Danrleyhsz/muse-galaxy-watch
Leia o README desse repositório. Depois instale no meu computador o adb (Android SDK
Platform Tools), se ainda não tiver, e confira se ele funciona. Me explique em português,
passo a passo e de forma simples, o que você está fazendo. Não mude nenhuma outra
configuração do meu computador sem me perguntar.
```

### Etapa 2: conectar o relógio

No relógio, abra **Depuração por Wi-Fi > Parear novo dispositivo** e deixe a tela aberta.

```text
Agora conecte o adb ao meu relógio por Wi-Fi. A tela "Parear novo dispositivo" do relógio
mostra: IP e porta de pareamento = [ESCREVA AQUI], código = [ESCREVA AQUI]. Depois do
pareamento, use a porta que aparece na tela principal de "Depuração por Wi-Fi" para o
adb connect: [ESCREVA AQUI]. Confirme com "adb devices" que o relógio aparece.
```

### Etapa 3: instalar o app

```text
Baixe o APK da última versão em
https://github.com/Danrleyhsz/muse-galaxy-watch/releases/latest e instale no relógio com
"adb install -r -g". Depois abra o app no relógio e me diga o que apareceu.
```

Prefere compilar o código em vez de baixar o APK?

```text
Clone https://github.com/Danrleyhsz/muse-galaxy-watch, instale o que faltar para compilar
(JDK 17 e Android SDK; me pergunte antes de baixar coisas grandes), rode
"./gradlew assembleDebug" e instale o APK gerado no relógio com "adb install -r -g".
Se der erro, leia a mensagem e corrija.
```

### Etapa 4: o token

Este passo você faz **sem a IA ver o token**. Abra um terminal e rode (troque pelo seu token):

```powershell
adb shell am start -n com.musewatch/.MainActivity --es sdk_token mgst_SEU_TOKEN
```

Se a IA roda comandos por você, peça assim, sem colar o token no chat:

```text
Me dê o comando para eu mesmo mandar o meu token do SDK ao app do relógio, como está no
README. Eu vou rodar no meu terminal; não me peça o token.
```

### Etapa 5: parear (você faz no relógio e no celular)

1. No celular: deixe a **Localização ligada** e ative, no app da Muse,
   **Configurações > Dispositivos > Dispositivos da comunidade**.
2. No relógio: abra o **Muse** e toque na tela para parear.
3. No app da Muse: **Configurações > Dispositivos > +**, escolha `MuseGadgetXXXXXX` e, na tela de
   Wi-Fi, **"Use current connection"**.

Se não aparecer:

```text
O app da Muse no celular não encontra o relógio para parear. Leia a seção "Problemas comuns"
do README e me ajude a descobrir o motivo. Pode olhar os registros do app no relógio com
"adb logcat", filtrando por com.musewatch.
```

### Etapa 6: extras (opcional)

```text
Ative no meu relógio, como explica a etapa 6 do README: (1) a permissão para as imagens da Muse
abrirem a tela, (2) a Muse como assistente no botão Home e (3) a exceção de economia de
bateria para a conexão não cair. Antes de cada comando, me diga o que ele muda e como
desfazer.
```

## Se algo der errado

Mande para a IA o que aconteceu, com as suas palavras:

```text
O app Muse Watch no meu relógio está com este problema: [DESCREVA]. Leia o README de
https://github.com/Danrleyhsz/muse-galaxy-watch (principalmente "Problemas comuns" e
"Limites conhecidos"), olhe os registros com "adb logcat" filtrando por com.musewatch e
python, e me diga a causa e a solução. Não mostre nem me peça o meu token.
```

## Quer mudar o app?

A IA também consegue alterar o código. Exemplos de pedidos:

- "Mude a cor dos meus balões para verde e reinstale no relógio."
- "Faça a Muse ouvir de novo até 3 vezes seguidas, em vez de 2."
- "Diminua o volume mínimo da fala, porque ela não me ouve quando falo baixo."

Peça sempre que ela **compile, instale e teste no relógio**, e que explique o que mudou.
