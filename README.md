# 🔔 NotiClaw — Notification-driven Mobile AI Agent

> Your personal AI agent that lives inside your notification bar. Filter noise. Surface signals. Act on what matters. 🦀

![Platform](https://img.shields.io/badge/platform-Android-green)
![License](https://img.shields.io/badge/license-GPLv3-blue)
![Status](https://img.shields.io/badge/status-MVP-orange)

NotiClaw is an Android-first, notification-driven AI Agent. It intercepts every push notification, routes them through LLMs for semantic analysis, and executes follow-up actions via a plugin system. Run it locally with your own API key — your data never leaves your device.

📘 Full business plan & roadmap → [PLAN.md](PLAN.md)

---

## Highlights

- **Notification Gateway** — capture all Android notifications via `NotificationListenerService`, extract package name, title, text, and `EXTRA_BIG_TEXT`.
- **LLM Router** — match notifications to JSON-defined plugin prompts, call any OpenAI-compatible endpoint (BYOK), consume structured JSON outputs.
- **Action Engine** — execute `cancelNotification`, re-publish high-priority alerts, log to local audit ledger.
- **Plugin Ecosystem** — build JSON/JS plugins that stay independent; community plugins welcome.
- **Privacy-first (BYOK)** — all processing happens on-device; no remote gateway, no data collection, bring your own API key.
- **Transparent Audit Log** — inspect every notification processed, every LLM prompt/response, zero bytes sent to developer servers.

---

## How it works

```
              Android Notification Bar
                       │
                       ▼
         ┌──────────────────────────┐
         │    Notification Gateway  │
         │  (NotificationListener)  │
         └────────────┬─────────────┘
                      │
         ┌────────────▼─────────────┐
         │       LLM Router         │
         │  (Plugin rule matching   │
         │   + Model invocation)    │
         └────────────┬─────────────┘
                      │
         ┌────────────▼─────────────┐
         │     Action Engine        │
         │  cancel · re-notify ·    │
         │  log · deep-link · ...   │
         └──────────────────────────┘
```

---

## Everything we built so far

### Core platform
- Android notification listener service with real-time interception.
- LLM routing engine with per-plugin system prompts and JSON schema output.
- Action execution pipeline: cancel, re-notify (bypass DND), audit log.
- BYOK model configuration (any OpenAI-compatible endpoint).

### Plugins
- **X (Twitter) · "Alpha 干货猎手"** — promote high-signal tweets from curated power users, auto-dismiss meme/noise posts.
- **Reddit · "兴趣话题哨兵"** — highlight deep-technical posts around AI / indie hacking, mute generic memes.

### Privacy & audit
- On-device-only processing, zero telemetry.
- Full audit log UI: prompts, responses, actions taken per notification.
- Configurable LLM provider + base URL + model alias.

---

## Quick start

### Requirements
- Android Studio Hedgehog+
- Android 10+ device/emulator with notification listener permission
- Your own LLM API key (OpenAI-compatible or self-hosted)

### Clone & Build

```bash
git clone https://github.com/<your-handle>/NotiClaw.git
cd NotiClaw
./gradlew assembleDebug
```

Install to device:

```bash
./gradlew :app:installDebug
# or: adb install app/build/outputs/apk/debug/app-debug.apk
```

### Permissions

1. Enable NotiClaw notification listener service in **Settings → Notifications → Notification access**.
2. (Optional) Grant "Draw over other apps" for rich re-notify flows.
3. Disable battery optimization for persistent background operation.

### BYOK setup

1. Launch NotiClaw → **Settings → LLM Provider**.
2. Paste your API key + Base URL.
3. Choose a default model (e.g. `gpt-4o-mini`).
4. Run the built-in self-test to verify your key.

### Try the sample plugins

```
Plugin Gallery → enable "X Filter" + "Reddit Interest Guard" → watch the audit log
```

---

## Plugin system

Plugins are independent JSON/JS modules that interact with NotiClaw via a documented API. They are treated as **independent works** — you can keep them closed-source or commercial.

### Plugin anatomy

| Field       | Description                                         |
|-------------|-----------------------------------------------------|
| `trigger`   | Android package name to match (e.g. `com.twitter.android`) |
| `prompt`    | System prompt template injected with notification text |
| `schema`    | Expected JSON output structure from LLM                |
| `actions`   | Map of LLM verdicts → action sequences                 |

### Example: X (Twitter) plugin

```json
{
  "name": "x-alpha-hunter",
  "trigger": "com.twitter.android",
  "prompt": "Classify this tweet notification as Signal or Noise...",
  "actions": {
    "Noise": ["cancelNotification"],
    "Signal": ["cancelNotification", "reNotify:high:🌟"]
  }
}
```

> Want to build your own plugin? Follow `plugins/README` (coming soon), fork this repo, and open a PR.

---

## Roadmap

- ✅ **MVP** — Android notification gateway + LLM router + sample plugins (X, Reddit)
- 🔜 **Shizuku integration** — system-level keep-alive for aggressive OEM killers (MIUI, ColorOS, etc.)
- 🔜 **Deep-link content fetcher** — extract full article/tweet text beyond `EXTRA_BIG_TEXT` truncation
- 🔜 **On-device LLM** — MLC-LLM / llama.cpp with 1.5B–3B models, full offline mode (no INTERNET permission needed)
- 🔜 **Plugin marketplace** — community plugins for auto-accounting, OTP extraction, smart notification grouping
- 🔜 **Voice assistant integration** — iFlytek SDK for wake word + speech-to-text command pipeline

---

## Open source & privacy

### License
NotiClaw core is licensed under **GNU GPLv3**. Full text → [`LICENSE`](LICENSE).

### Plugin exemption
JSON/JS plugins that interact via the documented API are treated as **independent works** — they may be closed-source or commercial. Plugin repos should declare their own license.

### BYOK commitment
- API keys live on-device only. The team does **not** proxy or log your traffic.
- Default build contains zero remote endpoints to developer servers.
- Audit log confirms all data flow at a glance.

### Dual licensing
Commercial / enterprise licensing is planned for the future. Contact maintainers via Issues or email if you have enterprise requirements.

> 若与英文原文冲突，以 [`LICENSE`](LICENSE) 为准。详细中文说明请参阅 [PLAN.md](PLAN.md)。

---

## Contributing

1. **Star / Fork** the repository.
2. Review [PLAN.md](PLAN.md) for strategy context and [open issues](../../issues) for what's next.
3. File Issues / PRs with environment info + reproduction steps.
4. Run lint + tests before submission:
   ```bash
   ./gradlew lintDebug
   ./gradlew testDebugUnitTest
   ```
5. By submitting a PR, you confirm you have read the [open source & privacy](#open-source--privacy) section and agree to comply.

---

## Community

- 💬 GitHub Issues / Discussions (coming soon)
- 🐦 Follow `#NotiClaw` on X (Twitter) for demos and updates
- 📦 Share plugin ideas under `plugins-community/`

---

## License

GPLv3. See [`LICENSE`](LICENSE) for the official text.  
Commercial / dual-licensing options are planned — reach out via Issues for enterprise needs.
