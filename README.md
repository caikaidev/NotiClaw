# NotiClaw

> An open-source, local AI notification firewall for Android.

![Platform](https://img.shields.io/badge/platform-Android-green)
![License](https://img.shields.io/badge/license-GPLv3-blue)
![Status](https://img.shields.io/badge/status-active%20prototype-orange)

NotiClaw reads the notification information exposed by Android, applies user
rules first, and uses an imported on-device model for ambiguous cases. It keeps
the original notification whenever content or model output is not reliable.

The OSS and Play variants do not request `android.permission.INTERNET`, do not
use remote AI, and do not include telemetry.

## Current status

| Area | Status | What is implemented |
|---|---|---|
| Notification capture | Implemented | `NotificationListenerService`, standard fields, MessagingStyle, media metadata, redaction and truncation signals |
| Local persistence | Implemented | Raw notification records and decision audit logs in Room |
| Rule configuration | Implemented | Select up to three monitored apps and save one semantic rule per app |
| Local AI pipeline | Prototype implemented | LiteRT-LM model import, prompt generation, serialized inference, structured response parsing and timeout fallback |
| Safety controls | Implemented | Rules run before AI, low-quality observations fail open, model failures keep the source notification, model auto-dismiss is disabled |
| Notification actions | Partial | Keep and high-priority re-notify are wired; automatic model-driven dismissal is intentionally disabled |
| Privacy variants | Implemented | `oss` and `play` omit Internet permission; `dev` reserves Internet permission for explicit development benchmarks |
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

## Privacy and security

- OSS and Play builds have no direct Internet permission.
- Notification content, rules, models, and audit records stay in app-local
  storage.
- NotiClaw does not automatically pass notification content to browsers, share
  intents, networks, or exported services.
- No analytics or crash-upload SDK is configured.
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
