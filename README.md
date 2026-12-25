# Doc luar

Reprodutor de vídeo Android (Kotlin + Views/XML, compatível com **Android 7.0 / API 24+**) com estética inspirada no **Samsung One UI 6/7**, suporte a múltiplos motores de reprodução, **Multi-PiP** em segundo plano, detecção binária de vídeos por *magic bytes*, fila persistente, legendas externas e controles de mídia na notificação e na tela bloqueada.

Versão atual: **`1.0.beta.zero`** (`versionCode = 17`).

---

## Principais recursos

- **Interface One UI 6/7**: navegação inferior fixa (*Vídeos*, *Pastas*, *Favoritos*), temas claro/escuro, busca, ordenação, alternância grade/lista, seleção múltipla e *bottom sheets* arredondados.
- **Biblioteca e Pastas**:
  - Gerenciador de arquivos embutido com atalhos para `Downloads`, `DCIM`, `Movies` e `Android/media`.
  - Detecção de vídeos renomeados ou sem extensão usual (ex.: `clipe.shhshs`, `arquivo.nshsh`, sem extensão) por assinatura binária (*magic bytes*, lendo apenas os primeiros 512 bytes — sem ler o arquivo inteiro e sem renomear/alterar o arquivo original).
  - Varredura recursiva em largura (BFS) em todas as pastas acessíveis (`Download`, `Movies`, `DCIM`, `Pictures`, `Documents`, `Videos`, `Android/media`, subpastas, pastas personalizadas e raiz), com sondagem complementar em `MediaStore.Files` quando não há acesso total e aviso discreto na aba *Vídeos* para conceder permissão quando necessário.
  - Suporte também a variantes QuickTime/MP4 que iniciam com atoms `wide`/`free`/`skip`/`moov` (inclusive `moov` > 64 KB), MP4 HEVC com brands de vídeo e MPEG-TS/M2TS com bytes iniciais antes do sync `0x47`.
  - Deduplicação consistente entre `MediaStore` e varredura binária por URI e caminho normalizado, mantendo metadados mais completos.
  - Extração resiliente de metadados e miniaturas via `FileDescriptor` em segundo plano: usa `getScaledFrameAtTime` (API 27+), `getFrameAtIndex(0)` (API 28+), múltiplos timestamps, **fallback por software** (`SoftwareFrameDecoder` com `MediaExtractor` + `MediaCodec` `c2.android.*`/`OMX.google.*` e subamostragem direta YUV -> Bitmap para vídeos 2K/4K/60fps ou renomeados), semáforo de concorrência (`2` decoders simultâneos), cancelamento em reciclagem e cache negativo com TTL curto (`15s`).
  - Alternativa sem permissão ampla via seletor nativo do Android (SAF / Photo Picker).
- **Favoritos e Histórico separados**:
  - A aba inferior **Favoritos** exibe exclusivamente vídeos favoritados (mantendo 3 abas principais: *Vídeos*, *Pastas*, *Favoritos*).
  - Tela dedicada de **Histórico** (acessada pelo ícone discreto no cabeçalho da aba *Vídeos* ou pelo painel *Configurações*), com *Continuar assistindo*, barra de progresso, ação *Recomeçar*, lista recente, estado vazio e opção de limpar histórico.
- **Fila de reprodução avançada**:
  - Reproduzir uma pasta inteira ou seleção múltipla como fila usando playlist nativa do **Media3**.
  - Reordenar (subir/descer) e remover itens diretamente no *bottom sheet*, preservando o vídeo atual e o índice corretos.
  - Persistência local da fila e do índice atual, restaurados na abertura sem iniciar reprodução automática.
  - URIs inacessíveis ou revogadas são ignoradas com aviso claro, sem interromper o restante da fila.
- **Legendas externas (`.srt`, `.vtt`, `.ass`/`.ssa`)**:
  - Descoberta automática não recursiva na mesma pasta para arquivos locais (`file://`).
  - Seleção manual pelo seletor de documentos (`OpenDocument`), preservando URIs `content://` e solicitando permissão persistente de leitura quando o provedor suporta.
  - Matriz de compatibilidade por motor com mensagens claras sem interromper a reprodução.
  - Opção para desativar apenas a legenda externa mantendo as faixas incorporadas do vídeo intactas.
- **Controles de mídia em segundo plano (`MediaSession`)**:
  - Serviço leve em primeiro plano (`MainPlaybackService`, `foregroundServiceType="mediaPlayback"`) ligado à `MediaSession` do único `ExoPlayer` ativo (sem duplicar player).
  - Controles de *play/pause*, anterior, próximo e fechar na notificação e na tela bloqueada, além de suporte a botões de fones/acessórios compatíveis.
  - Título sanitizado na notificação (sem caminhos físicos ou parâmetros privados).
  - ID de notificação separado (`4101`) do `MultiPipOverlayService` (`4102`), evitando conflitos com Multi-PiP.
- **Motores e abertura externa**:
  - **Motor automático** (padrão), **Hardware nativo**, **FFmpeg (Software)** e **Compatibilidade (Software)**, com fallback automático para software em erros recuperáveis de decoder (ex.: vídeos 2K).
  - **Abrir no Chrome** é uma ação externa separada (no menu de opções do vídeo e no menu do player para vídeo individual), priorizando **`Content / IntentDispatcher`** (`com.google.android.apps.chrome.IntentDispatcher` com URIs `content://`, incluindo conversão automática de arquivos locais `file://` via `FileProvider` e MIME `video/*` detectado por *magic bytes*). O servidor HTTP local (*Range 206*) permanece apenas como fallback secundário caso o `IntentDispatcher` não aceite a URI; se o Chrome não estiver disponível ou falhar, exibe aviso claro e mantém o player atual funcionando.
  - Preferências legadas salvas como `"CHROME"` fazem fallback automático e seguro para **Motor automático**.
  - Painel de informações e diagnóstico compartilhável com nomes sanitizados (sem caminhos privados, e-mails ou conteúdo).
- **Multi-PiP**:
  - Múltiplas janelas flutuantes redimensionáveis sobre outros apps em segundo plano.
- **Segurança dobrada (apenas na abertura do app)**:
  - Botão **“Segurança dobrada”** na faixa rápida da aba *Vídeos* e em *Configurações*.
  - Permite ativar 1, 2 ou os 3 métodos: **Números e letras** (senha alfanumérica, mín. 4 caracteres), **Biometria** (prompt nativo do sistema) e **Padrão** (grade 3×3, mín. 4 pontos com preenchimento automático de pontos intermediários colineares).
  - Na abertura do app (e ao confirmar identidade nas configurações), quando há mais de um método ativo, o usuário escolhe livremente **qual método ativo deseja usar** — sem exigir etapas sequenciais obrigatórias.
  - Verificação e hash PBKDF2 executados em segundo plano (sem travar a interface) com indicador animado instantâneo (**“Verificando…”**) e transição suave de carregamento e confirmação ao acertar.
  - **Biometria sob demanda**: nunca dispara o prompt automaticamente ao abrir o app; exibe o botão **“Entrar com biometria”** para o usuário iniciar quando quiser.
  - **Múltiplas biometrias e atalho de cadastro no Android**: permite vincular e nomear múltiplos perfis biométricos no app (ex.: *Indicador direito*, *Polegar esquerdo*, *Rosto*) e abre diretamente a tela nativa de cadastro do Android (`ACTION_BIOMETRIC_ENROLL` / *Configurações de segurança*) para registrar digitais ou rostos ainda não cadastrados no aparelho. Por proteção do próprio Android, dados biométricos brutos nunca são lidos ou salvos dentro do app.
  - Em caso de 5 tentativas incorretas consecutivas, exibe um **cadeado animado com cronômetro e anel ao vivo** (de 30s até 5 min, bloqueando troca de método durante a pausa) e, ao zerar, executa uma **animação de 3 segundos com cadeado aberto** antes de liberar nova tentativa.
  - Bloqueio exclusivo na abertura fria do app: não bloqueia novamente ao girar a tela, alternar de aplicativo ou voltar de seletores/Chrome/Configurações.
  - Credenciais salvas apenas localmente como hash PBKDF2 com salt aleatório de 16 bytes (nunca em texto puro), comparação em tempo constante, exclusão automática do backup em nuvem/transferência (`mediadoc_security_prefs.xml`) e proteção contra captura de tela (`FLAG_SECURE`) durante desbloqueio/cadastro.
  - Bloqueia bypass pelo botão Voltar e retém intents externas, restauração de fila e pedidos de sobreposição até o desbloqueio completo.

---

## Compilação, testes e instalação

Pré-requisitos: JDK 11+ e Android SDK compatível (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`).

```bash
# Compilar APK de debug
./gradlew assembleDebug

# Executar testes unitários locais (Robolectric)
./gradlew :app:testDebugUnitTest

# Instalar APK de debug via adb (quando houver dispositivo conectado)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Build de Release e assinatura

O `app/build.gradle.kts` já lê as credenciais de assinatura de release exclusivamente por **variáveis de ambiente** (nenhuma chave ou senha fica versionada no repositório):

```bash
export KEYSTORE_PATH=/caminho/para/my-upload-key.jks
export STORE_PASSWORD=...
export KEY_PASSWORD=...
./gradlew assembleRelease
```

---

## Permissões necessárias

| Permissão | Finalidade | Alternativa sem permissão ampla |
| :--- | :--- | :--- |
| `INTERNET` | Servidor HTTP local (*localhost* / *Range 206*) para fallback no Chrome Custom Tabs. | — |
| `SYSTEM_ALERT_WINDOW` | Manter múltiplas janelas **Multi-PiP** flutuantes sobre outros apps. | PiP interno dentro do próprio app. |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Manter controles de mídia e Multi-PiP em segundo plano. | — |
| `POST_NOTIFICATIONS` (Android 13+) | Exibir notificações de controle do player principal e do Multi-PiP. | — |
| `MANAGE_EXTERNAL_STORAGE` (Android 11+) | Permitir que o gerenciador de arquivos embutido navegue em todas as pastas (incluindo `Android/media`) e identifique vídeos por *magic bytes* mesmo sem extensão `.mp4`. | **Seletor nativo (SAF / Photo Picker)** já disponível via *Abrir arquivo* / *Galeria*, sem exigir acesso amplo. |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion="29"`) | Leitura de mídia no Android 7–10. | Photo Picker / `ACTION_OPEN_DOCUMENT`. |
| `USE_BIOMETRIC` / `USE_FINGERPRINT` (`maxSdkVersion="28"`) | Autenticação biométrica opcional na abertura do app quando ativada na **Segurança dobrada**. | Senha alfanumérica ou padrão 3×3. |

> **Observação para publicação**: o uso de `MANAGE_EXTERNAL_STORAGE` requer justificativa e aprovação na Google Play caso o app seja distribuído pela loja; para usuários que não concederem a permissão, o fluxo via SAF/Photo Picker permanece totalmente funcional.

---

## Limitações conhecidas

- **Ação "Abrir no Chrome"**: por ser abertura externa, pode não oferecer os mesmos recursos de fila, legendas externas nem controles via `MediaSession` (notificação/tela bloqueada). O app avisa claramente antes de abrir e mantém o player atual se falhar.
- **Descoberta de vídeos renomeados/sem extensão**: com acesso total aos arquivos, a varredura recursiva BFS percorre todas as pastas acessíveis (ignorando `Android/data`, `Android/obb`, `.thumbnails`, `.trash`, `.cache` e `LOST.DIR`) com limite seguro por passagem (`6.000` arquivos, profundidade `6`, tempo `10s`). Sem acesso total, o app usa sondagem em `MediaStore.Files` e mantém o seletor nativo (SAF / Photo Picker), sem adicionar novas permissões amplas.
- **Legendas `.ass` / `.ssa`**: têm suporte parcial no renderizador padrão do Media3; estilos avançados podem ser simplificados.
- **Descoberta automática de legendas**: funciona apenas para vídeos abertos via URI `file://` na mesma pasta; para vídeos `content://`, use a seleção manual pelo seletor de documentos.
- **Assinatura de release**: requer as variáveis `KEYSTORE_PATH`, `STORE_PASSWORD` e `KEY_PASSWORD` e um arquivo keystore válido fora do controle de versão.
- **Compatibilidade de arquivos no `MultiPipOverlayService`**: a abertura de múltiplos vídeos simultâneos em 2K depende dos limites de decodificadores de hardware do aparelho (o fallback automático para software mitiga o problema quando suportado).
