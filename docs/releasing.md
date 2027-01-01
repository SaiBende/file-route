# Releasing

This guide is for maintainers preparing a release of `io.github.saibende:file-route-spring-boot-starter` through the Sonatype Central Portal.

The `release` profile signs the published artifacts with GPG and uploads a validated bundle for manual approval. The `sample-app` module and the repository-only `frontend` helper are not published.

## Published artifacts

A release bundle contains:

- `io.github.saibende:file-route-parent:<version>` — the parent POM, included because the starter POM inherits from it.
- `io.github.saibende:file-route-spring-boot-starter:<version>` — the starter jar, POM, sources jar, and Javadoc jar.
- GPG signatures and checksums for each artifact.

`sample-app` sets `central.skipPublishing=true` and `maven.deploy.skip=true`. The `frontend` directory is not a Maven module or an npm package.

## One-time setup

1. Create or verify the `io.github.saibende` namespace in the [Sonatype Central Portal](https://central.sonatype.com/) using the `SaiBende` GitHub account.
2. Add a Central Portal user token to `~/.m2/settings.xml` under the server id `central`:

   ```xml
   <settings>
     <servers>
       <server>
         <id>central</id>
         <username>YOUR_PORTAL_TOKEN_USERNAME</username>
         <password>YOUR_PORTAL_TOKEN_PASSWORD</password>
       </server>
     </servers>
   </settings>
   ```

   Keep this file local. Never copy it into the repository or commit it.

3. Create or choose a GPG key for release signing and publish its public key to a keyserver the Central Portal can reach. The private key stays in your local keyring.
4. Make the signing key passphrase available through the `MAVEN_GPG_PASSPHRASE` environment variable, or unlock the key in `gpg-agent`.

The release profile uses `central-publishing-maven-plugin` with `autoPublish=false`, so a validated deployment waits for manual approval in the Central Portal.

## Versioning

The POMs currently contain the prepared release version, `0.2.0`; the latest published release is `0.1.1`. Before publishing a new release:

1. Confirm the version in the root `pom.xml` and the `<parent>` version in `file-route-spring-boot-starter/pom.xml` and `sample-app/pom.xml` is the intended non-SNAPSHOT version (currently `0.2.0`).
2. Confirm the dependency snippets in `README.md` and `docs/quickstart.md` match the version being released.
3. After the Central deployment is approved, replace `Unreleased` at the top of `CHANGELOG.md` with the release version and date and update the README/quickstart published-release notes.
4. Commit the release preparation and, after the deployment is approved, tag the release.

For the next development cycle, move the POM versions to the next SNAPSHOT version and add a new `Unreleased` section to `CHANGELOG.md`.

The `release` profile includes a Maven Enforcer `requireReleaseVersion` rule. Running `-P release` with a SNAPSHOT version fails at `validate` with a clear message instead of attempting a snapshot upload.

## Verify before publishing

Run the full build and formatting checks from the repository root.

Windows PowerShell:

```powershell
.\mvnw.cmd -B clean install
```

macOS or Linux:

```bash
./mvnw -B clean install
```

This runs the starter and sample tests, checks formatting with Spotless, and attaches the sources and Javadoc jars. If Docker is unavailable, the 4 MinIO Testcontainers tests are skipped; run the suite on a machine with Docker before a release when possible.

Optionally check the repository-only frontend helper:

```bash
cd frontend
npm install
npm run typecheck
```

Confirm the release version is accepted by the release profile:

```bash
./mvnw -B validate -P release
```

This should pass `enforce-release-version` for the current release version (for example, `0.2.0`) and make no upload request. The rule fails at `validate` if a future version accidentally ends in `SNAPSHOT`.

## Publish

With the release version set and the prerequisites configured outside the repository, run:

```bash
./mvnw -B clean deploy -P release
```

On Windows, use `.\mvnw.cmd -B clean deploy -P release`.

The build:

1. Runs the full Maven lifecycle, tests, and Spotless checks.
2. Signs the parent POM and the starter jar, POM, sources jar, and Javadoc jar with GPG during `verify`.
3. Stages the parent and starter artifacts and creates `target/central-publishing/central-bundle.zip`.
4. Uploads the bundle to the Central Portal with the deployment name `file-route-<version>` and publishing type `USER_MANAGED`.
5. Waits for the deployment to reach `VALIDATED` (or reports validation errors from the portal).

The plugin logs the deployment ID and URL. Check that the deployment contains only the parent POM and starter artifacts, with no `sample-app` files.

## Approve and finish

1. Review the validated deployment in the Central Portal and approve it for publishing.
2. Wait for the Central Portal to report the release as published.
3. Create and push the release tag `v<version>` (for `0.2.0`, `v0.2.0`):

   ```bash
   git tag v0.2.0
   git push origin v0.2.0
   ```

4. Update `CHANGELOG.md` to replace `Unreleased` with the release version and date, then create a GitHub release using that section.
5. Confirm the README and quickstart dependency snippets point to the published version.
6. For the next development cycle, move the POM versions to the next SNAPSHOT version and add a new `Unreleased` section to `CHANGELOG.md`.

## Dry runs and secrets

A release-profile dry run is useful before the first real publication. Use a temporary copy of the repository with a non-SNAPSHOT version, a throwaway GPG key, a fake token in a temporary Maven settings file, and a local stub endpoint for `centralBaseUrl`. Do not use real GPG keys, real portal tokens, or real signing passphrases for a dry run.

Never commit or push:

- `~/.m2/settings.xml` or any portal token
- GPG private keys or passphrases
- AWS, Cloudflare R2, or MinIO credentials
- generated `*.asc` files or anything under `target/`
- logs, local upload directories, `.env` files, or log output containing tokens or presigned URLs

If a real credential is ever committed, rotate it immediately and rewrite the repository history; removing it in a later commit is not sufficient.

## Troubleshooting

| Problem | Likely cause | Fix |
|---|---|---|
| Build fails at `enforce-release-version` | Project version still ends in `SNAPSHOT` | Set a non-SNAPSHOT version in the root and module POMs. |
| `Using credentials from server id central in settings.xml` is missing or authentication fails | No server entry with id `central` in the active Maven settings | Add the portal token entry to `~/.m2/settings.xml` and verify you are using the intended settings file. |
| GPG signing fails | No usable signing key, passphrase unavailable, or `gpg` not on `PATH` | Unlock the key or set `MAVEN_GPG_PASSPHRASE`; check `gpg --list-secret-keys`. |
| Deployment validation fails | Missing metadata, invalid POM, checksum, or signature problem | Read the validation errors reported by the Central Portal and fix the source before uploading a new deployment. |
| `sample-app` appears in the bundle | Its publishing skip properties were removed or overridden | Keep `central.skipPublishing=true`, `maven.deploy.skip=true`, and `gpg.skip=true` in `sample-app/pom.xml`. |

For the local development workflow and contribution guidelines, see [CONTRIBUTING.md](../CONTRIBUTING.md). For private vulnerability reporting, see [SECURITY.md](../SECURITY.md).
