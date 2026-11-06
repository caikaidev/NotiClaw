# NotiClaw

> An open-source, local AI notification firewall for Android.

![Platform](https://img.shields.io/badge/platform-Android-green)
![License](https://img.shields.io/badge/license-GPLv3-blue)
![Status](https://img.shields.io/badge/status-active%20prototype-orange)

NotiClaw reads the notification information exposed by Android, applies user
rules first, and uses an imported on-device model for ambiguous cases. It keeps
the original notification whenever content or model output is not reliable.

All variants declare `android.permission.INTERNET`, used only by the optional,
off-by-default conditional forwarding feature (see below). The OSS and Play
variants do not use remote AI and no variant includes telemetry.

## Current status

| Area | Status | What is implemented |
|---|---|---|
| Notification capture | Implemented | `NotificationListenerService`, standard fields, MessagingStyle, media metadata, redaction and truncation signals |
| Local persistence | Implemented | Raw notification records and decision audit logs in Room |
| Rule configuration | Implemented | Select up to three monitored apps and save one semantic rule per app |
| Local AI pipeline | Prototype implemented | LiteRT-LM model import, prompt generation, serialized inference, structured response parsing and timeout fallback |
| Safety controls | Implemented | Rules run before AI, low-quality observations fail open, model failures keep the source notification, model auto-dismiss is disabled |
| Notification actions | Partial | Keep and high-priority re-notify are wired; automatic model-driven dismissal is intentionally disabled |
| Conditional forwarding | Implemented | Rule-based forwarding of SMS/notifications to Bark, Webhook or Telegram; off by default, WorkManager retries, per-target audit status |
| Privacy variants | Implemented | `oss` and `play` have no remote AI; the `dev` variant adds the cloud model and SMS broadcast capture |
| Distribution | Partial | Build variants and entitlement abstraction exist; Play Billing and release packaging are not implemented |
| Validation | Partial | OSS unit tests pass; device compatibility, benchmark coverage and end-to-end instrumentation still need work |

NotiClaw does not currently bundle a model. A compatible `.litertlm` model must
be imported by the user. No model should be redistributed until its license is
recorded in [MODEL_LICENSES.md](MODEL_LICENSES.md).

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
        +---- ambiguous -> local model -+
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
- Android device or emulator running API 24 or later

Build the privacy-hardened OSS variant:

```shell
./gradlew assembleOssDebug
```

Install it on a connected device:

```shell
./gradlew installOssDebug
```

Run the public validation checks:

```shell
./gradlew testOssDebugUnitTest
./gradlew lintOssDebug
./gradlew assembleOssDebug
```

## Device setup

1. Install and open NotiClaw.
2. Grant notification access when prompted.
3. On Android 13 or later, allow notifications so HIGH decisions can be
   surfaced by NotiClaw.
4. Open **Settings**, import a compatible `.litertlm` model, and select the apps
   to monitor.
5. Describe what deserves attention for each selected app.
6. Review decisions and fallback reasons in **Audit Log**.

Only notification content exposed by Android can be analyzed. Hidden, empty,
media-only, or possibly truncated content is handled conservatively.

## Conditional forwarding

Open **Settings > Conditional forwarding** to forward matching messages to Bark,
a generic Webhook (JSON `POST`) or a Telegram bot. It is off by default and the
first activation shows a risk disclosure.

- Rule conditions (all optional, ANDed): source app package names, sender regex,
  keyword regex, built-in categories (verification codes; urgent notices such as
  expiry, overdue, suspension and security alerts; any category or the keyword
  regex may match), only while locked / screen off, and a minimum AI priority.
  Rules apply without a model, so forwarding works even when AI is unavailable.
- Matching messages keep their original notification; they are never dismissed.
- Capture comes from the notification list, so the messaging app must be one of
  the monitored apps. Notifications do not expose the SIM slot, and some systems
  hide verification-code SMS from notifications. The `dev` variant therefore also
  listens to the `SMS_RECEIVED` broadcast (`RECEIVE_SMS`, `READ_PHONE_STATE`,
  granted from Settings) to cover both gaps. A message seen on both paths is
  forwarded once.
- Bark keys, webhook URLs and Telegram tokens are stored encrypted with an
  Android Keystore key and excluded from backups. Server and webhook URLs must
  use HTTPS.
- Delivery uses WorkManager with a network constraint and exponential backoff
  (up to 5 attempts). Results are recorded per target in the audit log.

**Chinese Android ROMs:** turn off the system's "verification code security
protection" (验证码安全保护) for messages, and set NotiClaw's battery usage to
"unrestricted" so forwarding keeps running in the background.

## Privacy and security

- Forwarding is the only feature that sends content off the device (plus the
  `dev` cloud model). Nothing is sent until you enable forwarding and accept the
  disclosure; forwarded text is readable by the services you choose.
- Notification content, rules, models, and audit records stay in app-local
  storage unless forwarding is enabled.
- NotiClaw does not pass notification content to browsers, share intents, or
  exported services.
- No analytics or crash-upload SDK is configured.
- While a forward is pending, WorkManager keeps the message text in its local
  database until the work is pruned.
- Development builds must not be represented as privacy-hardened releases.

See [SECURITY.md](SECURITY.md) for reporting and security boundaries.

## Known limitations

- No model is bundled or downloaded by the app.
- Local model compatibility and performance depend on the device and model.
- Automatic model-driven notification dismissal is disabled.
- Custom `RemoteViews` extraction is best effort.
- Play purchase and restore flows are not implemented.
- Instrumentation and broad real-device compatibility testing are incomplete.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting a change. Keep real
notification content, credentials, private product plans, pricing material, and
non-anonymized benchmark data out of commits.

Dependency notices are tracked in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## License

NotiClaw is licensed under GNU GPLv3. See [LICENSE](LICENSE).
