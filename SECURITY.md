# Security Policy

## Supported versions

The project has not yet made its first public release. Security fixes are applied to the `main` branch and will be included in the first release and the latest supported v0.1.x release. Older snapshots, local builds, and unmaintained forks are not supported.

| Version | Supported |
|---|---|
| `main` (pre-release) | Yes |
| Latest v0.1.x release, once published | Yes |
| Older snapshots or forks | No |

## Reporting a vulnerability

Do not open a public GitHub issue, discussion, or pull request for a suspected security vulnerability.

Use GitHub's private vulnerability reporting for this repository:

1. Open the repository's **Security** tab.
2. Select **Report a vulnerability** (GitHub Security Advisories).
3. Provide a private report with the details listed below.

If private reporting is not available to you, contact the maintainer through GitHub ([@saibende](https://github.com/saibende)) to arrange a private channel. Do not include exploit details or sensitive data in a public issue.

Please include, when possible:

- A clear description of the issue and its security impact.
- The affected version, commit, or branch, and whether the issue occurs with the local provider, S3-compatible provider, web layer, token service, sample app, or helper.
- A minimal reproduction or proof of concept with sensitive values removed.
- Relevant configuration, sanitized logs, or request/response details.
- Any suggested fix or mitigation you are comfortable sharing.

Never include real AWS/R2/MinIO credentials, completion signing secrets, completion tokens, presigned URLs, private keys, or personal data in a report.

## What to expect

The maintainer will review reports as time permits, typically acknowledging a report within a few business days. You will be asked to keep the report private while the issue is investigated and fixed. Once a fix is ready, the maintainer will coordinate disclosure and credit with the reporter unless the reporter prefers to remain anonymous.

## Scope

In scope:

- The `file-route-spring-boot-starter` code, including route validation, completion-token handling, local and S3 storage providers, web endpoints, CORS behavior, and auto-configuration.
- The `sample-app`, the repository-only frontend helper in `frontend/`, the Maven build, and release configuration in this repository.

Out of scope:

- Vulnerabilities in Spring Boot, the AWS SDK, Nimbus JOSE+JWT, MinIO, or other third-party dependencies. Report those to the upstream project, though a short note is welcome if the issue affects how this project uses them.
- Problems caused solely by a user's own infrastructure, such as an intentionally public S3 bucket, overly broad IAM policy, missing bucket CORS, or leaked application credentials.
- Documented v0.1 design limitations unless actual behavior differs from what is documented.

## Known v0.1 limitations

The v0.1 security model and its deliberate limitations are documented in [docs/security.md](docs/security.md). These include:

- Presigned S3 uploads verify size and content type after upload at completion rather than preventing oversized uploads before bandwidth and temporary storage are consumed.
- Completion metadata is signed into a JWT, not encrypted; the browser can read its claims.
- Completion callbacks have at-least-once semantics; use `uploadId` as the idempotency key.
- Starter CORS and bucket CORS are separate controls.
- v0.1 does not provide malware scanning, image processing, quotas, download-URL signing, or rate limiting.
- Local storage is for development only and is not a production file service.

If you find behavior that bypasses a guarantee described in the documentation, or you believe a documented limitation has a more serious impact than described, report it privately so it can be assessed.

## Release and CI security

Release credentials, Central portal tokens, GPG private keys, signing passphrases, and storage credentials must stay outside the repository. The release profile refuses SNAPSHOT versions and uses manual publishing approval. Do not include secrets in logs, documentation, examples, issue reports, or pull requests.
