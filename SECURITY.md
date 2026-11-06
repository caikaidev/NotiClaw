# Security Policy

## Reporting a vulnerability

Do not open a public issue for vulnerabilities that could expose notification
content, credentials, local models, or Android component access.

Contact the maintainer privately through the security reporting channel listed
on the repository hosting page. Include affected versions, reproduction steps,
impact, and a minimal proof of concept. Do not include real user notification
content.

## Security boundaries

- All builds declare `android.permission.INTERNET` solely for user-enabled
  conditional forwarding (Bark / Webhook / Telegram); `dev` builds also use it
  for the optional cloud model.
- Notification content is processed locally unless the user turns on forwarding.
- Missing or low-quality notification observations fail open.
- Local model errors never authorize notification dismissal.
- Data egress through the network is allowed only through `DataEgressPolicy`
  after the user enables forwarding and acknowledges the risk disclosure; it is
  re-checked when each queued forward runs. Browser, share-intent and
  exported-service egress remain prohibited.
- Forwarding credentials (Bark key, webhook URL, Telegram token) are encrypted
  with a non-exportable Keystore key, excluded from backups, and never logged.
  Endpoints must use HTTPS and redirects are not followed.
- Forwarded text is held in WorkManager input data until the work is pruned.
- `RECEIVE_SMS` and `READ_PHONE_STATE` are declared only in the `dev` flavor and
  the SMS receiver does nothing while forwarding is disabled.

Development builds additionally support a cloud model and SMS broadcast capture
and must not be represented as privacy-hardened release builds.
