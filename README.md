# MediaDoc Player

Reprodutor de vídeo Android (Kotlin + Views/XML, compatível com **Android 7.0 / API 24+**) com estética inspirada no **Samsung One UI 6/7**, suporte a múltiplos motores de reprodução, **Multi-PiP** em segundo plano, detecção binária de vídeos por *magic bytes*, fila persistente, legendas externas e controles de mídia na notificação e na tela bloqueada.

Versão atual: **`1.0.alpha.9`** (`versionCode = 9`).

---

## Principais recursos

- **Interface One UI 6/7**: navegação inferior fixa (*Vídeos*, *Pastas*, *Favoritos*), temas claro/escuro, busca, ordenação, alternância grade/lista, seleção múltipla e *bottom sheets* arredondados.
- **Biblioteca e Pastas**:
  - Gerenciador de arquivos embutido com atalhos para `Downloads`, `DCIM`, `Movies` e `Android/media`.
  - Detecção de vídeos por assinatura binária (*magic bytes*), mesmo sem extensão `.mp4`.
  - Extração de metadados e miniaturas em segundo plano sem travar a interface.
  - Alternativa sem permissão ampla via seletor nativo do Android (SAF / Photo Picker).
- **Favoritos, Histórico e Continuar Assistindo**:
  - Progresso visual nos cartões, retomada do ponto salvo e botão para reiniciar do início.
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
- **Motores e resiliência**:
  - **Motor automático** (padrão), **Hardware nativo**, **FFmpeg (Software)**, **Compatibilidade (Software)** e **Chrome** (*IntentDispatcher* / *Content* com servidor HTTP local *Range 206*).
  - Fallback automático para software em erros recuperáveis de decoder (ex.: vídeos 2K).
  - Painel de informações e diagnóstico compartilhável com nomes sanitizados (sem caminhos privados, e-mails ou conteúdo).
- **Multi-PiP**:
  - Múltiplas janelas flutuantes redimensionáveis sobre outros apps em segundo plano.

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

> **Observação para publicação**: o uso de `MANAGE_EXTERNAL_STORAGE` requer justificativa e aprovação na Google Play caso o app seja distribuído pela loja; para usuários que não concederem a permissão, o fluxo via SAF/Photo Picker permanece totalmente funcional.

---

## Limitações conhecidas

- **Motor Chrome**: não suporta fila automática, legendas externas nem controles via `MediaSession` (notificação/tela bloqueada). O app exibe um aviso claro quando esse motor está ativo.
- **Legendas `.ass` / `.ssa`**: têm suporte parcial no renderizador padrão do Media3; estilos avançados podem ser simplificados.
- **Descoberta automática de legendas**: funciona apenas para vídeos abertos via URI `file://` na mesma pasta; para vídeos `content://`, use a seleção manual pelo seletor de documentos.
- **Assinatura de release**: requer as variáveis `KEYSTORE_PATH`, `STORE_PASSWORD` e `KEY_PASSWORD` e um arquivo keystore válido fora do controle de versão.
- **Compatibilidade de arquivos no `MultiPipOverlayService`**: a abertura de múltiplos vídeos simultâneos em 2K depende dos limites de decodificadores de hardware do aparelho (o fallback automático para software mitiga o problema quando suportado).
