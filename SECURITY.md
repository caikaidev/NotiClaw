# Security Policy

## Reporting a vulnerability

Do not open a public issue for vulnerabilities that could expose notification
content, credentials, local models, or Android component access.

Contact the maintainer privately through the security reporting channel listed
on the repository hosting page. Include affected versions, reproduction steps,
impact, and a minimal proof of concept. Do not include real user notification
content.

## Security boundaries

- `android.permission.INTERNET` is used solely for user-enabled conditional
  forwarding (Bark / Webhook / Telegram) and the optional user-configured remote
  AI model.
- Notification content is processed locally unless the user explicitly enables
  forwarding or a remote AI endpoint.
- Missing or low-quality notification observations fail open.
- Local model errors never authorize notification dismissal.
- Data egress through the network is allowed only through `DataEgressPolicy`
  after the user enables forwarding (and acknowledges the risk disclosure) or
  configures a remote AI endpoint; forwarding egress is re-checked when each
  queued forward runs. Browser, share-intent, and exported-service egress remain
  prohibited.
- Credentials (Bark key, webhook URL, Telegram token, remote AI API key) are
  encrypted with a non-exportable Android Keystore key, excluded from backups,
  and never logged. Forwarding endpoints must use HTTPS and redirects are not
  followed.
- Forwarded text is held in WorkManager input data until the work is pruned.
- `RECEIVE_SMS` and `READ_PHONE_STATE` are optional runtime permissions used
  only when granted from Settings; `SmsReceiver` requires `BROADCAST_SMS` and
  does nothing while forwarding is disabled.
- No analytics, advertising, or crash-upload SDK is configured.
