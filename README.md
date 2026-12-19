# Lumen

Assistant Android minimaliste (Claude + Perplexity) invocable par appui long sur la touche latérale, **même verrouillé**. Répond en texte et en voix, et agit : Home Assistant, GitHub / Claude Code, apps & GPS, messages.

## Ce qu'il sait faire

| Demande | Outil | Mécanisme |
|---|---|---|
| « Éteins la lumière du salon » | `home_assist` → fallback `home_list_entities` + `home_call_service` | API Conversation de Home Assistant (NLU native HA, alias, pièces), puis REST |
| « Crée un repo lumen-web » / branche / PR | `github_create_repo`, `github_create_branch`, `github_create_pull_request` | GitHub REST |
| « Ajoute un dark mode dans lumen » | `claude_code_task` | Avec Jeeves : Claude Code y travaille dans un checkout du repo et ouvre la PR. Sinon : issue/commentaire `@claude …` → Claude Code GitHub Action |
| « Où en est la tâche de code ? » | `claude_code_task_status` | Jeeves : en attente, en cours, ou terminée avec sa PR (ou la raison de son absence) |
| Toute autre action GitHub | `github_api` | Appel REST brut (GET libre, écritures confirmées) |
| « Mets le GPS pour Grenoble » | `navigate_to` | `google.navigation:` (ou Waze, ou URL Maps en fallback ; transports en commun via URL dir) |
| « Ouvre Spotify » | `open_app`, `open_url` | Recherche floue sur les apps du launcher |
| « Dis à Marie que j'arrive sur WhatsApp » | `send_message` | SMS silencieux via `SmsManager` ; WhatsApp/Signal pré-remplis + clic « Envoyer » par service d'accessibilité ; Telegram/Messenger via partage |
| « Il fait quel temps demain ? » | `web_search` | Perplexity `sonar` en outil de Claude |

Les actions sortantes ou difficiles à annuler (messages, écritures GitHub, services Home Assistant hors appareils du quotidien : serrure, alarme, script…) demandent une confirmation **vocale (« oui » / « non ») ou par bouton**. Désactivable.

## Architecture

```
core/  (Kotlin JVM pur, testé sans téléphone, zéro Android)
  llm/        LlmClient (port) · AnthropicClient (SSE streaming, tool use ; via Jeeves ou l'API Anthropic)
  agent/      AssistantAgent (boucle tool-use) · ConfirmationGate · ConversationMemory · SystemPrompt
  tools/      home/ github/ code/ device/ web/  — un AssistantTool par capacité (OCP)
  http/       HttpTransport (port)
  speech/     SentenceChunker (TTS phrase par phrase) · SpeechText (markdown → oral)
app/   (adaptateurs Android)
  system/     VoiceInteractionService + Session (fenêtre assistant, au-dessus du keyguard)
              RecognitionService proxy · UnlockTrampolineActivity
  speech/     SpeechInput (STT on-device) · SpeechOutput (TTS + focus audio)
  device/     DeviceLauncher · ContactDirectory · MessageSender · AutoSendAccessibilityService
  data/       SettingsStore (secrets chiffrés Keystore AES-GCM) · OkHttpTransport
  ui/         AssistantController (machine d'états) · Compose (orbe, carte, chips, confirmation)
```

```mermaid
flowchart LR
  K[Touche latérale] --> S[AssistantSession]
  S --> C[AssistantController]
  C -- voix --> STT[SpeechInput]
  C --> A[AssistantAgent]
  A <--> L[Claude · SSE]
  A --> T{Tools}
  T --> HA[Home Assistant]
  T --> GH[GitHub / @claude]
  T --> D[Intents · SMS · Accessibilité]
  T --> P[Perplexity]
  A -- deltas --> C
  C -- phrases --> TTS[SpeechOutput]
```

Choix notables :
- **Fenêtre de session Compose** (pas d'activité lancée) : apparition instantanée et native sur l'écran verrouillé. Un `LifecycleOwner` maison fait tourner Compose dans la fenêtre `VoiceInteractionSession`.
- **TTS en streaming** : chaque phrase est lue dès qu'elle est complète (`SentenceChunker`) → la voix démarre ~1 s après le début de la réponse.
- **Proxy `RecognitionService`** : devenir assistant par défaut fait aussi de Lumen le reconnaisseur vocal système ; le proxy délègue au moteur on-device pour ne pas casser la dictée des autres apps. Lumen lui-même n'utilise jamais son propre proxy.
- **Déverrouillage à la demande** : ouvrir Maps depuis l'écran verrouillé passe par `requestDismissKeyguard` (empreinte/visage) puis lance l'app.
- **DI manuelle** (`AppContainer`) : graphe minuscule, pas de codegen.
- **Outils dynamiques** : une intégration n'est exposée au modèle que si ses identifiants sont configurés.

## Build, tests, releases

```bash
./gradlew :core:test :app:testDebugUnitTest   # tests unitaires (core : JUnit 5 ; app : JUnit 4)
./gradlew :app:lintDebug                      # lint Android
./gradlew :app:assembleDebug                  # APK « Lumen debug », s'installe à côté de la version publiée
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- **CI** (`.github/workflows/ci.yml`) : tests + couverture, lint, APK debug et release à chaque pull request ; l'APK debug est publié en artefact.
- **Release** (`.github/workflows/release.yml`) : chaque merge `feat`/`fix`/`perf` sur `main` publie une [release GitHub](https://github.com/XavierChevalier/lumen/releases/latest) `vX.Y.Z` avec son changelog et l'APK signé `lumen-X.Y.Z.apk`, sans rien faire à la main.
- **Mise à jour sur le téléphone** : Réglages › Mise à jour affiche la version installée, propose la dernière release avec son changelog, télécharge l'APK, vérifie son SHA-256 et le passe à l'installateur Android. Rien ne tourne en arrière-plan.

Détails (types de commit, clé de signature, réglages du repo) : [CONTRIBUTING.md](CONTRIBUTING.md).

## Mise en route (S25 Ultra)

1. Ouvrir Lumen → **Autoriser** (micro, contacts, SMS).
2. **Choisir** → Applications par défaut › Assistant numérique › **Lumen**.
3. Réglages › Fonctions avancées › **Touche latérale** › Appui prolongé › **Assistant numérique**. (En navigation par boutons, l'appui long sur Accueil appelle aussi l'assistant numérique.)
4. Renseigner l'URL et le jeton Jeeves, ou une clé API Anthropic (+ Perplexity, Home Assistant, GitHub selon besoin).
5. Optionnel : activer le service d'accessibilité « Lumen · envoi automatique » pour WhatsApp/Signal.
6. Pour `claude_code_task` sans Jeeves : dans chaque repo cible, `/install-github-app` depuis Claude Code, ou copier `docs/claude-code-workflow.yml`.

Token GitHub fine-grained : Administration (création de repos), Contents, Issues, Pull requests en lecture/écriture.

### Claude par Jeeves plutôt que par une clé API

Avec une **URL Jeeves** et un **jeton Jeeves** (Réglages › Intelligence), Lumen ne parle plus à `api.anthropic.com` : ses questions vont à la passerelle `lumen-gateway` du serveur Jeeves, où Claude Code répond avec l'abonnement Claude du serveur. Le protocole est le même (API Messages en streaming), les outils restent exécutés sur le téléphone.

- La passerelle n'est joignable que par Tailscale : il doit être actif sur le téléphone.
- Si une clé API Anthropic est aussi renseignée, elle ne sert que de secours, quand Jeeves est injoignable ou en panne (pas quand il refuse la demande : jeton faux, limite d'utilisation de l'abonnement atteinte).
- `claude_code_task` confie alors le travail à Claude Code sur Jeeves, sans GitHub Action ni secret `ANTHROPIC_API_KEY` dans les repos. Jeeves doit avoir accès au repo (clone existant ou droits de son token GitHub).

## Limites connues

- WhatsApp/Signal/Messenger n'ont pas d'API d'envoi : l'envoi auto repose sur l'accessibilité (ids de boutons susceptibles de changer ; fallback sur le libellé « Envoyer/Send »). Messenger/Telegram : sélection du destinataire manuelle.
- Le modèle par défaut est `claude-sonnet-5-5` (modifiable dans Réglages).
- Samsung peut réassigner la touche latérale à Bixby après une mise à jour One UI.
