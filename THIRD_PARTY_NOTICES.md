# Third-Party Notices

NotiClaw uses third-party Android and Kotlin libraries. Their licenses remain
independent from NotiClaw's GPLv3 license.

| Component | Purpose | License |
|---|---|---|
| AndroidX | Android UI, lifecycle, Room, navigation | Apache-2.0 |
| Kotlin and kotlinx.coroutines | Language runtime and concurrency | Apache-2.0 |
| LiteRT-LM | On-device language model inference | Apache-2.0 |
| sherpa-onnx (v2.0.4, static ONNX Runtime) | On-device neural text-to-speech runtime | Apache-2.0 (ONNX Runtime: MIT) |
| Apache Commons Compress | Offline `.tar.bz2` voice pack extraction | Apache-2.0 |
| Timber | Local structured logging | Apache-2.0 |

Gradle dependency metadata is the source of truth for exact versions. Release
engineering should regenerate and review a complete dependency license report
before distribution.

Models are not covered by this file. See [MODEL_LICENSES.md](MODEL_LICENSES.md).
