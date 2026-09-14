# Security Policy

## Reporting a vulnerability

Do not open a public issue for vulnerabilities that could expose notification
content, credentials, local models, or Android component access.

Contact the maintainer privately through the security reporting channel listed
on the repository hosting page. Include affected versions, reproduction steps,
impact, and a minimal proof of concept. Do not include real user notification
content.

## Security boundaries

- OSS and Play builds must not request `android.permission.INTERNET`.
- Notification content is processed locally.
- Missing or low-quality notification observations fail open.
- Local model errors never authorize notification dismissal.
- Automatic data egress through network, browser, share intents, or exported
  services is prohibited.

Development builds may declare Internet permission for explicit benchmarks and
must not be represented as privacy-hardened release builds.
