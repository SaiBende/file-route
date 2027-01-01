---
name: Bug report
about: Report a problem with the starter, sample app, TypeScript helper, or documentation
title: ""
labels: bug
assignees: ""
---

## Description

A clear and concise description of the bug.

## Steps to reproduce

1.
2.
3.

## Expected behavior

What you expected to happen.

## Actual behavior

What happened instead. Include the safe error detail, HTTP status, and error code if applicable.

## Environment

- Starter version or commit:
- Java version:
- Spring Boot version:
- Storage provider: local / AWS S3 / Cloudflare R2 / MinIO / other
- Operating system:
- Browser and frontend framework, if relevant:

## Configuration

Include only sanitized, minimal configuration. Remove real credentials, completion signing secrets, completion tokens, presigned URLs, and bucket or account identifiers you do not want to share publicly.

```yaml
# sanitized configuration
```

## Logs or screenshots

Paste only sanitized output. Do not include `Authorization` headers, completion tokens, presigned URLs, signing secrets, or storage credentials.

## Checklist

- [ ] I searched existing issues and documentation before opening this report.
- [ ] I read the documented limitations in `docs/security.md`.
- [ ] I removed secrets, tokens, presigned URLs, and credentials from this report.
- [ ] This is not a security vulnerability report (see `SECURITY.md` for private reporting).
