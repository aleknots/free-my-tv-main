# Free My TV — versão tvOS (1.2-tvos)

Versão própria do [Free My TV](https://github.com/simbasjungles/free-my-tv) (v1.2.0), feita para uma TCL Smart TV Pro
(Android TV 11). Ela traz a tela inicial do Free My TV com o **Top Shelf** do Apple TV
(tvOS) e a escolha das entradas HDMI.

---

## O que tem de novo

### 1. Top Shelf (Prateleira Superior), como no Apple TV
- Ao parar sobre um app da prateleira (Netflix, Prime Video, Disney+, Apple TV, Globoplay, Mercado Play…), o topo
  da tela mostra em **tela cheia** os títulos daquele app: foto, nome, tipo, ano e descrição em português.
- Os títulos trocam sozinhos a cada 9 segundos. Os pontinhos embaixo mostram em qual você está.
- **↑** no controle vai para o título: **← →** troca de título e **OK** no botão **Abrir** abre o app.
- Enquanto a foto aparece, a prateleira fica com vidro escuro, os textos ficam brancos e o relógio vai para o canto
  superior direito, como no tvOS.
- Apps sem conteúdo (YouTube, Kick, Fun Play) mostram a tela normal: relógio e clima, ou a tela "Para você" com os
  destaques.
- Liga e desliga em **Free My TV → Ajustes do Início → Prateleira Superior**.

**De onde vêm os títulos:**
- **Primeiro, da própria TV:** o "Continuar assistindo" e as fileiras que os apps publicam. Funciona em TVs que
  liberam esses dados.
- **Nesta TCL, do TMDB:** ela só libera esses dados para os apps de sistema (Google TV, Assistente e TV da TCL).
  Por isso os títulos vêm do TMDB, um banco de filmes aberto: são as séries e os filmes **em alta naquele serviço no
  Brasil**, atualizados a cada 6 horas. Isso exige uma chave gratuita do TMDB (veja o passo 8).
- **Limitação:** com títulos do TMDB, o **Abrir** abre a tela inicial do app, e não a página do título. O TMDB não
  sabe o endereço interno de cada título dentro do Netflix e dos outros apps.

### 2. Escolha das entradas (HDMI e TV ao Vivo)
- Em **Free My TV → Ajustes do Início → Entradas**:
  - **Mostrar entradas:** liga ou desliga a fileira de entradas inteira na gaveta da tela inicial (↓ a partir dos apps).
  - **TV ao Vivo, HDMI 1, HDMI 2, HDMI 3:** mostra ou esconde cada uma.
- A linha **Entradas** dos Ajustes do Início mostra *Todos*, *Alguns* ou *Desligado*.

### 3. Gaveta: atalhos abaixo do clima, uso de RAM e "Liberar memória"
A gaveta abre com **↓** a partir dos apps.
- **Atalhos abaixo do clima:** em **Ajustes do Início → Atalhos abaixo do clima**. Ligado, a gaveta fica na ordem
  Entradas → clima e cotações → Atalhos, e a prateleira de apps sobe um pouco para caber tudo. Com duas fileiras,
  **↑ ↓** pula entre elas e **← →** anda dentro da mesma fileira.
- **Cartão "Memória" (no estilo do Armazenamento do iOS):** um cartão de vidro no fim da fileira de Atalhos, da
  mesma altura dos botões. Tem "Memória" à esquerda, "1,4 GB de 2,0 GB" à direita e, embaixo, uma barra em cápsula
  com a RAM em uso, nas cores do app: branca no tema escuro e à noite, escura no claro. Se a fileira estiver cheia
  (entradas e atalhos juntos), aparece numa linha só, alinhada à direita do título "Atalhos". Atualiza a cada
  3 segundos enquanto a gaveta está aberta.
- **Botão "Liberar memória":** fica nos Atalhos e fecha todos os apps que ficaram em segundo plano. Usa o ADB da
  própria TV (`am kill-all` e `am kill` para cada app), então **não fecha** o que está na tela nem o que está tocando.
  No fim, avisa quantos MB foram liberados. No teste, a memória livre subiu de 472 MB para 596 MB.

### 4. Vidro líquido (como no iOS 26/27)
- Fica em **Ajustes do Início → Vidro líquido**, logo abaixo do Tema. Vem desligado.
- Nesta TV (Android 11) o vidro é desenhado sem o shader de Liquid Glass, que só existe no Android 13+. Por isso o
  padrão é um vidro quase opaco. Ligada, a opção imita o Liquid Glass:
  - vidro mais transparente, deixando ver o fundo desfocado;
  - **efeito de lente** em todo o vidro: o fundo aparece um pouco ampliado de ponta a ponta, sem formar um quadrado
    menor dentro da barra;
  - **brilho nas bordas**: um contorno claro mais forte em cima, onde bate a luz, e de novo embaixo, como reflexo.
- **Opacidade do vidro**, logo abaixo: um controle deslizante no estilo do iOS, de 0% a 100%, de 10 em 10. O padrão
  é 40%. **0%**: vidro totalmente transparente (só o brilho nas bordas); **50%**: vidro fosco, com o fundo desfocado;
  **100%**: vidro sólido, totalmente opaco. **←** deixa o vidro mais transparente e **→** mais opaco. Só funciona com o Vidro líquido ligado; desligado,
  aparece como *Indisponível*.
- Vale para a barra de apps (o Dock), os botões redondos do topo e os cards e botões da gaveta.
- Em TVs com Android 13 ou mais novo, a opção usa o shader de Liquid Glass de verdade também nos cards da gaveta.

### 5. Outras mudanças
- A versão aparece como **Free My TV 1.2-tvos** nas configurações.
- Os 23 textos novos estão traduzidos em todos os 25 idiomas do app (português feito à mão; os demais revisados
  e validados com `python3 tools/translate.py --check`).
- `build-local.sh`: compila e instala com um comando só (veja abaixo).

### Validação (01/12/2026)
`bash tools/check.sh` passa por inteiro no Ubuntu/WSL2 com JDK 17, build-tools 34.0.0 e android-34: gera o
`FreeMyTV.apk`, o pacote da LG (`FreeMyTV-webos.ipk`) e o da Samsung (`FreeMyTV-tizen.wgt`), valida os 327 textos
de todos os catálogos e confere que o `web/` só usa ES5. É o mesmo teste do workflow `check.yml` nos pull requests.

### Arquivos alterados (para quem for mexer no código)
| Arquivo | O que mudou |
|---|---|
| `app/src/io/freemytv/TopShelf.java` | **Novo.** Lê o conteúdo dos apps na TV, busca os títulos em alta no TMDB e prepara as imagens |
| `app/src/io/freemytv/HomeView.java` | Desenho do Top Shelf, transição das fotos, botão Abrir, navegação ↑ ← → e TalkBack; gaveta com atalhos embaixo, barra de RAM e "Liberar memória" |
| `app/src/io/freemytv/SettingsActivity.java` | Linhas *Prateleira Superior*, *Entradas* e *Atalhos abaixo do clima*, e a tela das entradas |
| `app/src/io/freemytv/Prefs.java` | Novas opções: entradas visíveis, Top Shelf e atalhos abaixo do clima |
| `app/src/io/freemytv/HomeApps.java` | Gaveta com as entradas escolhidas e o atalho "Liberar memória"; abrir um título pelo endereço do app |
| `app/src/io/freemytv/Recs.java` | A chamada ao TMDB pode ser usada pelo Top Shelf |
| `app/src/io/freemytv/Scene.java` | Vidro líquido sem shader: lente na borda, brilho nas bordas e vidro mais claro |
| `app/AndroidManifest.xml` | Permissões `READ_EPG_DATA` e `KILL_BACKGROUND_PROCESSES`, e versão `1.2-tvos` |
| `app/assets/i18n/pt.json` | Textos novos em português |

O histórico completo está no git do projeto (`git log`).

---

## Arquivos importantes (guarde cópias!)

| Arquivo | Para que serve | No git? |
|---|---|---|
| `freemytv.keystore` | A **chave que assina** o app. As atualizações precisam ser assinadas com ela, senão o Android recusa e é preciso desinstalar tudo. | **Não** (é secreta) |
| `config.properties` | A configuração: cidade, região BR, reais e °C. | **Não** (pode conter chaves) |
| `FreeMyTV.apk` | O app compilado, pronto para instalar. | Não |

Faça uma cópia de `freemytv.keystore` e `config.properties` num lugar seguro, como um pendrive ou a sua nuvem.
A chave do TMDB **não** fica em nenhum arquivo: ela é digitada na TV e salva só nela.

---

## Como instalar do zero

Você vai precisar de:
- A TV e o PC na **mesma rede Wi-Fi**. IP da TV (exemplo): `192.168.1.50`. Se for outro, rode com `TV=<ip-da-tv>:5555 ./build-local.sh install`.
- Este PC com Windows e o **Git para Windows**, que traz o Git Bash.

### Passo 1 — Ligar a depuração na TV
Na TV, abra **Configurações → Sistema → Sobre** e aperte 7 vezes em **Build do Android TV OS**. Depois abra
**Configurações → Sistema → Opções do desenvolvedor** e ligue a **Depuração USB**.

### Passo 2 — Ferramentas no PC
Já estão instaladas, em versões portáteis numa pasta só:
- `C:\Users\<voce>\Downloads\platform-tools\adb.exe`: o adb
- `C:\Users\<voce>\android-dev\jdk-17.0.20.1+1`: o Java 17
- `C:\Users\<voce>\android-dev\sdk`: o Android SDK, com build-tools 34.0.0 e android-34

Num PC novo, instale o JDK 17 (Temurin), as *Android command-line tools* com `build-tools;34.0.0` e
`platforms;android-34`, e o adb. Depois ajuste os caminhos no topo do `build-local.sh`.

### Passo 3 — Configuração
O `config.properties` já está pronto:
```
tmdb_region=BR
latitude=-23.5505
longitude=-46.6333
city=São Paulo
currency=BRL
temperature=C
```
Num PC novo, a primeira compilação cria o arquivo a partir do `config.example.properties`. Depois é só preencher
esses valores.

### Passo 4 — Compilar e instalar
No **Git Bash**, dentro da pasta do projeto:
```bash
./build-local.sh install
```
Isso compila o `FreeMyTV.apk`, assinado com o `freemytv.keystore`, e instala na TV. Para só compilar, use
`./build-local.sh`.

> **Se a TV estiver com a versão oficial do Free My TV instalada:** as assinaturas são diferentes, então é
> preciso desinstalar a oficial antes. **Mas antes de desinstalar**, abra o Free My TV oficial na TV e vá em
> **Tela Inicial → Original**. Senão os apps que ele desativou continuam desativados. Depois:
> ```bash
> adb uninstall io.freemytv
> ```

### Passo 5 — Liberar a inicialização automática (TCL)
A TCL bloqueia apps de fora de rodarem em segundo plano. Rode no PC:
```bash
adb shell appops set io.freemytv APP_AUTO_START allow
```
Na TV, deixe também o gerenciamento automático desligado: **Protetor de Segurança (Safety Guard) → Protetor de
Permissão → Permissão de Inicialização Automática → Gestor automóvel: Fechadas**. Ele já foi desligado nesta TV.

### Passo 6 — Rede Wi-Fi
Se a rede foi salva na configuração inicial da TV, o Free My TV se recusa a ativar, para não apagar a rede. Nesse
caso, em **Configurações → Rede e Internet**, toque na rede, escolha **Esquecer** e conecte de novo digitando a
senha. Isso já foi feito nesta TV.

### Passo 7 — Ativar o Free My TV como tela inicial
Na TV, abra **Free My TV → Tela Inicial → Free My TV**. Quando aparecer *"Permitir depuração USB?"*, marque
**Sempre permitir** e confirme.

> Na TCL, se a tela piscar e voltar para a tela do Google TV, espere 1 ou 2 minutos e aperte Home. Se o Free My
> TV abrir, deu certo.

### Passo 8 — Chave do TMDB (para o Top Shelf)
1. Crie uma conta grátis em [themoviedb.org](https://www.themoviedb.org/signup).
2. Vá em **Configurações → API** e peça uma chave do tipo *Developer*. No formulário:
   - **Nome da aplicação:** `TV`
   - **URL da aplicação:** `https://github.com/simbasjungles/free-my-tv`
   - **Tipo de utilização:** Personal, ou Desktop Application
   - **Resumo:** "Uso pessoal: tela inicial da minha TV."
   - Seus dados de contato e o aceite dos termos.
3. Copie a **API Key** (a curta) ou o **API Read Access Token** (o longo, que começa com `eyJ`).
4. Na TV, abra **Free My TV → Ajustes do Início → Chave do TMDB**, escaneie o QR code com o celular (na mesma rede
   Wi-Fi), cole a chave e envie. Ou então digite a chave com o controle.
5. Volte à tela inicial e pare sobre o Netflix. Em alguns segundos aparece o Top Shelf.

> A chave é pessoal e secreta: não coloque em arquivos do git nem mande para ninguém.

### Passo 9 — Ajustes finais (opcional)
Todos ficam em **Free My TV → Ajustes do Início**:
- **Entradas:** escolha quais HDMI aparecem.
- **Prateleira Superior:** liga ou desliga o Top Shelf.
- **Atalhos abaixo do clima:** muda a ordem da gaveta.
- **Vidro líquido:** o visual de vidro do iOS 26/27 nas barras e botões.
- **Opacidade do vidro:** o vidro mais transparente ou mais opaco.
- **Prateleira**, no menu principal: escolha e ordene os apps.

---

## Atualizar depois de mexer no código
```bash
./build-local.sh install
```
Atualizações assinadas com o mesmo `freemytv.keystore` instalam por cima e mantêm as configurações e a chave do
TMDB.

## Voltar para a tela original da TV
Na TV, abra **Free My TV → Tela Inicial → Original**. Tudo o que o Free My TV desativou volta ao normal. Só depois
disso, se quiser, desinstale com `adb uninstall io.freemytv`.

## Problemas comuns
| Problema | Solução |
|---|---|
| O Top Shelf não aparece | Confira a chave do TMDB (*Ajustes do Início → Chave do TMDB*) e se a *Prateleira Superior* está ligada. Os títulos chegam alguns segundos depois de abrir a tela inicial. |
| Depois de reiniciar, a tela do Google TV volta | Rode `adb shell appops set io.freemytv APP_AUTO_START allow` e confira o *Gestor automóvel* do Safety Guard (passo 5). |
| `adb install` falha com *signatures do not match* | Existe outra versão assinada com outra chave. Faça o *Original* e o `adb uninstall io.freemytv` do passo 4. |
| Ver o que o app está fazendo | `adb logcat -s FreeMyTV` (procure por "top shelf"). |
| Perdi o `freemytv.keystore` | Gere outro compilando de novo. A TV vai exigir *Original* + desinstalar + instalar, e as configurações se perdem. |

---

## Ajustes feitos na TV fora do app (para referência)
- **Animações do sistema em 0.25x**, para uma navegação mais rápida.
- **AdGuard DNS como DNS privado** (`dns.adguard-dns.com`), que bloqueia anúncios e rastreadores.
- **Apps de anúncios, rastreio e extras da TCL desativados** (nenhum foi desinstalado): bi, logkit, messagebox,
  overseasappshow, esticker, waterfall, channelplus, smartalexa, gamebar, usercenter, manual, galeria, navegador,
  MultiScreen, miracast, feedback do Google, smartconnect e webview_shell. Para reativar qualquer um:
  `adb shell pm enable <pacote>`.
- **SmartTube** (YouTube sem anúncios) instalado. O YouTube oficial foi mantido.
- **Protetor de tela do Google (Modo Ambiente)** reativado.
