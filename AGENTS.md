# Agent Instructions

Run before finishing changes (enforces style, layer boundaries, localization, and security invariants):

```shell
./gradlew testDebugUnitTest lintDebug
```

Before merging or shipping an APK, run [verify](.claude/skills/verify/SKILL.md)
on the candidate and post the redacted results for every step. Keep acceptance
open until all required checks pass, including user confirmation on physical hardware.

Non-automated rules:
- Use conventional commit subjects with DCO sign-off (`git commit -s`, GPLv3; see `CONTRIBUTING.md`).
- Design all notification extraction, classification, and dismissal paths to fail open on missing, redacted, media-only, or truncated content.
- Keep real user notification content, credentials, and non-anonymized benchmark data out of commits, fixtures, and PRs.
- Do not bundle or mark a model official without completing `MODEL_LICENSES.md`.
