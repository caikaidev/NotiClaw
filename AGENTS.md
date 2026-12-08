# Agent Instructions

Run before finishing changes (enforces style, layer boundaries, localization, and security invariants):

```shell
./gradlew testOssDebugUnitTest testDevDebugUnitTest testPlayDebugUnitTest lintOssDebug
```

Non-automated rules:
- Use conventional commit subjects with DCO sign-off (`git commit -s`, GPLv3; see `CONTRIBUTING.md`).
- Design all notification extraction, classification, and dismissal paths to fail open on missing, redacted, media-only, or truncated content.
- Keep real user notification content, credentials, and non-anonymized benchmark data out of commits, fixtures, and PRs.
- Do not bundle or mark a model official without completing `MODEL_LICENSES.md`.
