# Security Policy

## Supported versions

Security fixes are applied to the current default branch. Older snapshots and unmaintained branches are not guaranteed to receive security updates.

## Reporting a vulnerability

Do not publish credentials, personal data, exploit details, or an unpatched vulnerability in a public issue.

Use GitHub's private vulnerability reporting feature for this repository. Include the affected component, reproducible steps, impact, and any safe proof of concept. Do not include real user data or production secrets.

## Operational safeguards

- Never commit `.env`, Firebase service-account JSON, OAuth client secrets, JWT signing keys, or registry tokens.
- Production database and RAG service ports must not be published to the host.
- Production schema changes must use reviewed Flyway migrations.
- Reported vulnerabilities must be reproduced in an isolated test environment before a production change is approved.
