# Contributing to NotiClaw

NotiClaw is licensed under GPLv3. By contributing, you agree that your
contribution is distributed under the repository's GPLv3 license.

## Developer Certificate of Origin

All commits must include a `Signed-off-by` line. Add it with:

```shell
git commit -s
```

The sign-off certifies the Developer Certificate of Origin 1.1:
<https://developercertificate.org/>.

Only submit work that you have the right to contribute. Do not copy code,
models, prompts, test data, or assets with unknown or incompatible licensing.
Keep real notification content and credentials out of commits and fixtures.

## Development checks

Run the checks relevant to your change:

```shell
./gradlew testOssDebugUnitTest
./gradlew lintOssDebug
./gradlew assembleOssDebug
```

Notification extraction and decision changes should include tests for missing,
redacted, media-only, or truncated content. Any automatic dismissal path must
prove that it fails open.
