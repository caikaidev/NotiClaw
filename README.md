# NotiClaw

> An open-source, local-first AI notification firewall for Android.

![Platform](https://img.shields.io/badge/platform-Android-green)
![License](https://img.shields.io/badge/license-GPLv3-blue)
![Status](https://img.shields.io/badge/status-active%20open%20source-teal)

NotiClaw reads the notification information exposed by Android, applies your
rules first, and uses an imported on-device model (or an optional user-configured
OpenAI-compatible endpoint) for ambiguous cases. It keeps the original
notification whenever content or model output is not reliable.

NotiClaw is completely free and open-source with a single unified build — no
feature tiers, no app limits, and no telemetry or analytics.

## Features & Status

| Area | Status | What is implemented |
|---|---|---|
| Notification capture | Implemented | `NotificationListenerService`, standard fields, `MessagingStyle`, media metadata, redaction and truncation signals |
| Local persistence | Implemented | Raw notification records and decision audit logs stored locally in Room |
| Rule configuration | Implemented | Monitor unlimited apps and save per-app semantic rules — completely free with no tier limits |
| AI pipeline | Implemented | On-device LiteRT-LM model import, serialized inference, structured response parsing, timeout fallback, plus optional OpenAI-compatible remote model |
| Safety controls | Implemented | Rules run before AI, low-quality observations fail open, model failures keep the source notification, automatic model-driven dismissal is disabled |
| Conditional forwarding | Implemented | Off-by-default forwarding of matching notifications/SMS to Bark, Webhook or Telegram with WorkManager retries, a persistent retry queue, dedup, high-priority charge alerts, per-target audit status, and optional `SMS_RECEIVED` capture |
| Diagnostics & corpus | Implemented | Tap-to-expand audit log, filter chips, local support bundle export, and VocalLab corpus tools |
| UI & design | Implemented | Material Design 3 with dynamic color, spring-based motion, collapsible top bars, and adaptive layouts |

NotiClaw does not bundle a model. Import a compatible `.litertlm` model on-device
or configure an optional remote OpenAI-compatible endpoint in **Settings**. No
model should be redistributed until its license is recorded in
[MODEL_LICENSES.md](MODEL_LICENSES.md).

## How it works

```text
Android notification
        |
        v
NotificationExtractor
        |
        v
FastRuleEngine
        |
        +---- definitive rule ----------+
        |                               |
        +---- ambiguous -> AI model ----+
                                        |
                                        v
                                DecisionMerger
                                        |
                                        v
                              Action + local audit
```

## Build

### Requirements

- JDK 17
- Android SDK 36
- Android device or emulator running API 24 or later (64-bit `arm64-v8a` / `x86_64` for LiteRT-LM on-device inference)

Build the debug APK:

```shell
./gradlew assembleDebug
```

Install on a connected device:

```shell
./gradlew installDebug
```

Build ABI-split release APKs (`arm64-v8a` and `x86_64`, cutting phone APK size nearly in half):

```shell
./gradlew assembleRelease -Pnoticlaw.abiSplits=true
```

Run validation checks:

```shell
./gradlew testDebugUnitTest lintDebug
```

## CI & Cloud APK Packaging

GitHub Actions workflows are included under `.github/workflows/`:

- **`ci.yml`**: Runs `./gradlew testDebugUnitTest lintDebug` on pushes and pull requests to `main`.
- **`build-apk.yml`**: Triggered on `v*` tag pushes or manually via **Actions → Build & Sign APK → Run workflow**.
  - Pulls release signing credentials (`keystore_base64`, `key_alias`, `store_password`, `key_password`) from 1Password via `1password/load-secrets-action@v5`.
  - Builds 64-bit ABI-split signed APKs (`arm64-v8a` for phones, `x86_64` for emulators/x86 devices).
  - Uploads direct `.apk` downloads (no `.zip` wrapper) as workflow artifacts and attaches raw `.apk` files to GitHub Releases on `v*` tags.

Required GitHub repository configuration (**Settings → Secrets and variables → Actions**):

1. Secret `OP_SERVICE_ACCOUNT_TOKEN`: 1Password Service Account token.
2. Secret or Variable `OP_SIGNING_ITEM_REF`: 1Password item reference prefix in the form `op://<Vault>/<Item>` containing `keystore_base64`, `key_alias`, `store_password`, and `key_password`.

## Device setup

1. Install and open NotiClaw.
2. Grant notification access when prompted.
3. On Android 13 or later, allow notifications so `HIGH` decisions can be surfaced by NotiClaw.
4. Open **Settings**, import a compatible `.litertlm` model (or optionally configure a remote model), and select the apps to monitor.
5. Describe what deserves attention for each selected app.
6. Review decisions, filters, and fallback reasons in **Audit Log**.

Only notification content exposed by Android can be analyzed. Hidden, empty,
media-only, or possibly truncated content is handled conservatively.

## Conditional forwarding

Open **Settings > Conditional forwarding** to forward matching messages to Bark,
a generic Webhook (JSON `POST`), or a Telegram bot. It is off by default and the
first activation shows a risk disclosure.

- Rule conditions (all optional, ANDed): source app package names, sender regex,
  keyword regex, built-in categories (verification codes; urgent notices such as
  expiry, overdue, suspension and security alerts; any category or the keyword
  regex may match), only while locked / screen off, and a minimum AI priority.
  Rules apply without a model, so forwarding works even when AI is unavailable.
- Matching messages keep their original notification; they are never dismissed.
- Capture comes from the notification list, so the messaging app must be one of
  the monitored apps. Because notifications do not expose the SIM slot and some
  systems hide verification-code SMS from notifications, you can optionally
  grant `RECEIVE_SMS` and `READ_PHONE_STATE` from Settings to supplement capture
  via the `SMS_RECEIVED` broadcast. A message seen on both paths is forwarded
  once.
- Bark keys, webhook URLs, and Telegram tokens are stored encrypted with an
  Android Keystore key and excluded from backups. Server and webhook URLs must
  use HTTPS.
- Delivery uses WorkManager with a network constraint and exponential backoff
  (up to 5 attempts per round). Each forward is also written to a local retry
  queue: when a round fails, the item is parked and retried later (15 minutes,
  doubling up to 2 hours, for up to 4 rounds within 24 hours). A periodic recovery job and the
  boot receiver reschedule anything still pending after the process is killed
  or the phone restarts. **Status > Retry now** sends everything pending at
  once. Results are recorded per target in the audit log.
- Duplicates are suppressed per target, including the same SMS seen through
  both the notification and the `SMS_RECEIVED` paths and truncated copies of it.
- Bark and Telegram use the same layout: a title line `[source] original title`
  and the original text unchanged below it. The source is the app name (package
  name when missing), or `短信 SIM n` for SMS. When the sender differs from the
  title, as in group chats, it follows the title: `[微信] 家人群 · 张三`.
  Webhook payloads keep the raw `title`, `sender`, `app`, and `body` fields.
- **Charge alerts:** SMS and notifications that look like debits, auto-renewals,
  auto-payments, upcoming charges, or failed charges (for example bike-share
  passes, bank debits, and subscription renewals) are forwarded at high priority
  with the amount and merchant in the title. Bark uses the time-sensitive level
  and Webhook payloads include a `charge` object. The keywords, exclusions, and
  merchant list are editable under **Settings > Conditional forwarding > Charge
  alerts**, and an optional local heads-up notification works without any target.
- Forwarding verification codes adds a safety notice to the forwarded text.

**Status page:** **Home > Status** lists every permission and system setting
forwarding depends on (notification access, notification permission, battery
optimization, SMS permission, forwarding targets, queue health) and opens the
matching system screen. On vivo / iQOO (OriginOS) it also links to autostart
and high background power use. These OEM screens cannot be detected, so you
mark them done yourself. An optional keep-alive foreground notification shows
the forwarding state and pending queue size.

**Chinese Android ROMs (OriginOS checklist):** allow autostart (自启动), allow
high background power use (后台高耗电), set battery usage to unrestricted, keep
notification access on, lock NotiClaw in recent tasks, and turn off the
system's "verification code security protection" (验证码安全保护) for messages.

## Privacy and security

- Network access (`INTERNET`) is used only when you explicitly enable
  conditional forwarding or configure a remote AI model. Nothing is sent off the
  device while those features remain off.
- Notification content, rules, models, and audit records stay in app-local
  storage unless forwarding or remote AI is enabled.
- NotiClaw does not pass notification content to browsers, share intents, or
  exported services.
- No analytics, advertising, or crash-upload SDK is included.
- While a forward is pending, WorkManager and the local retry queue keep the
  message text in the app database. The queue clears the text once the message
  is sent and prunes entries after 24 hours.
- **Message samples** (Home > Message samples) store labeled notification and
  SMS samples locally for building test corpora. Nothing is uploaded. JSON or
  CSV export goes through the system file picker, and phone numbers,
  verification codes, and amounts are masked by default before export.

See [SECURITY.md](SECURITY.md) for reporting and security boundaries.

## Known limitations

- No model is bundled or downloaded by the app.
- On-device LiteRT-LM inference requires a 64-bit device (`arm64-v8a` or `x86_64`); performance depends on device hardware and model size.
- Automatic model-driven notification dismissal is disabled.
- Custom `RemoteViews` extraction is best effort.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting a change. Keep real
notification content, credentials, and non-anonymized benchmark data out of
commits.

Dependency notices are tracked in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

NotiClaw is licensed under GNU GPLv3. See [LICENSE](LICENSE).
