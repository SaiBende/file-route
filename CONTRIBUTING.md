# Contributing

Thanks for your interest in improving File Route! Contributions of all sizes are welcome: bug reports, documentation fixes, tests, S3-compatible provider improvements, and focused feature pull requests.

By participating in this project, you agree to follow the [Code of Conduct](CODE_OF_CONDUCT.md). For security vulnerabilities, follow [SECURITY.md](SECURITY.md) instead of opening a public issue.

## Ways to contribute

- **Report a bug:** use the bug report issue template and include a minimal reproduction, versions, and sanitized configuration.
- **Request a feature:** use the feature request template. Describe the problem first, then the proposed behavior and any impact on the frozen HTTP contract.
- **Improve documentation:** fix unclear steps, add examples, or report commands that do not work as written.
- **Submit code:** fork the repository, create a focused branch, add tests, and open a pull request using the PR template.

For larger changes or anything that affects `docs/HTTP_CONTRACT.md`, `fileroute.*` configuration keys, error codes, or the completion-token/metadata model, open an issue to discuss the design before writing a large pull request. The v0.1 contract is intentionally frozen; new behavior should be additive and backward compatible.

## Development setup

### Requirements

- Java 17 or newer.
- The included Maven wrapper (`mvnw` on macOS/Linux, `mvnw.cmd` on Windows). A separate Maven installation is not required.
- Optional: Docker for the MinIO Testcontainers integration tests. Those tests are skipped automatically when Docker is unavailable.
- Optional: Node.js 20+ and npm for type-checking the repository-only TypeScript helper in `frontend/`.

### Build and test

From the repository root:

Windows PowerShell:

```powershell
.\mvnw.cmd -B clean install
```

macOS or Linux:

```bash
./mvnw -B clean install
```

The build runs the starter and sample tests, checks formatting with Spotless, and attaches the sources and Javadoc jars. The MinIO integration test uses Testcontainers and needs a usable Docker environment; when Docker is unavailable it is skipped rather than failed.

Spotless runs during `verify`. To format Java, POM, and Markdown files automatically before committing:

```powershell
.\mvnw.cmd -B spotless:apply
```

On macOS or Linux:

```bash
./mvnw -B spotless:apply
```

### TypeScript helper

The helper in `frontend/` is repository/sample code and is not a published npm package. To type-check it:

```bash
cd frontend
npm install
npm run typecheck
```

### Run the sample application

```powershell
.\mvnw.cmd -pl sample-app spring-boot:run
```

Then open [http://localhost:8080](http://localhost:8080). The default `local` profile requires no AWS credentials and stores demo files under `.fileroute/uploads`. See [docs/quickstart.md](docs/quickstart.md) for the browser walkthrough and S3 profile setup.

## Project layout

| Path | Purpose |
|---|---|
| `file-route-spring-boot-starter/` | The published starter: public route API, token service, storage SPI, local and S3 providers, web endpoints, auto-configuration, and tests |
| `sample-app/` | Runnable example application and browser demo; not published |
| `frontend/` | Repository-only framework-agnostic TypeScript helper |
| `docs/` | User, security, contract, release, and architecture documentation |
| `pom.xml` | Parent/aggregator POM and release configuration |

Within the starter:

- Keep public route, callback, upload, and exception APIs in `io.github.saibende.fileroute`.
- Keep configuration properties and auto-configuration in `io.github.saibende.fileroute.config`.
- Keep extension points such as storage and token services in `io.github.saibende.fileroute.spi`.
- Keep controllers, DTOs, registry, token, and provider implementations in `io.github.saibende.fileroute.internal`. Do not expose internal DTOs as public API.

## Coding guidelines

### Java

- Target Java 17 and Spring Boot 4.2.
- Follow the existing Google Java Format style enforced by Spotless.
- Add or update Javadoc on public API types and methods.
- Keep route definitions declarative and validated at startup; do not move validation into request-time-only paths where misconfiguration becomes a runtime surprise.
- Prefer constructor injection and immutable types; keep internal implementation details out of public signatures.

### Tests

- Add tests for new behavior, bug fixes, and startup validation failures.
- Use unit tests, MockMvc tests, and Testcontainers integration tests where they fit the existing suite.
- Do not require real cloud credentials in tests. Use temporary local directories, fakes, and Testcontainers MinIO.
- Clean up temporary files, directories, and resources.
- Keep error responses and ProblemDetail assertions aligned with the frozen contract.

### HTTP contract and compatibility

- Read [docs/HTTP_CONTRACT.md](docs/HTTP_CONTRACT.md) and [ADR-0001](docs/adr/0001-completion-token-and-metadata.md) before changing endpoints, payloads, error codes, token claims, or metadata handling.
- Preserve stable error codes and the `ProblemDetail` response shape.
- Keep `fileroute.*` property names, defaults, and validation behavior documented in [docs/configuration.md](docs/configuration.md) and configuration metadata in sync with any intentional change.
- When changing behavior, update the relevant docs and `CHANGELOG.md`.
- Be explicit about current limitations. Do not describe default presigned PUT post-upload S3 size verification as prevention, describe magic-byte checks as malware scanning, describe completion metadata as confidential, or describe signed download links as authorization.

### Secrets and local files

- Never commit real credentials, completion signing secrets, completion tokens, presigned URLs, private keys, or `~/.m2/settings.xml`.
- Never put real AWS/R2/MinIO credentials in YAML, tests, docs, screenshots, or logs. Use environment variables, the AWS default credential chain, or custom beans.
- The sample app's `application.yml` contains a development-only signing fallback for the local demo. Do not rely on it outside local development, and never replace it with a real secret.
- Never log completion tokens, authorization headers, presigned URLs, or signing secrets.
- Do not force-add ignored files such as `target/`, `.idea/`, `frontend/node_modules/`, `.fileroute/`, `.env`, or local task-tracking files.

### Documentation

- Use relative links for files in this repository.
- Keep commands copy-pasteable on both Windows PowerShell and macOS/Linux when applicable.
- Update `README.md`, the relevant guide in `docs/`, and `CHANGELOG.md` for user-visible changes.
- Report only behavior that is actually implemented and verified.

## Pull request process

1. Fork the repository and create a branch from `main`, for example `fix/local-upload-size-check` or `docs/s3-minio-example`.
2. Make focused changes. Avoid mixing unrelated refactors with bug fixes or documentation updates.
3. Add or update tests and documentation. Add an entry under `[Unreleased]` in `CHANGELOG.md` for user-visible changes.
4. Run the full build and formatting check:

   ```powershell
   .\mvnw.cmd -B clean install
   ```

   On macOS or Linux, run `./mvnw -B clean install`.

5. If you changed `frontend/`, run `npm run typecheck` there.
6. Complete the pull request template with a summary, linked issue, verification commands and results, and any contract or security considerations.
7. Keep the PR green. A maintainer will review it and may request changes before merging.

By contributing, you agree that your contributions are licensed under the Apache License 2.0, the same license as this project.

## Reporting security issues

Do not open a public issue for a suspected vulnerability. Follow the private reporting process in [SECURITY.md](SECURITY.md). Please include enough detail for the maintainer to reproduce and assess the issue, and avoid including real secrets or personal data.
