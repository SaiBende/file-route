## Summary

Describe the change and why it is needed.

## Related issue

Link the issue if one exists: `Closes #` or `Relates to #`

## Type of change

- [ ] Bug fix
- [ ] Documentation update
- [ ] Test improvement
- [ ] Feature or enhancement
- [ ] Build, CI, or release configuration
- [ ] Refactor with no intended behavior change

## Contract and security considerations

- Does this change endpoints, payloads, error codes, token claims, completion metadata, or `fileroute.*` properties? If yes, describe the impact and link the discussion or documentation update.
- Does this change secret handling, authentication, CORS, storage access, or token verification?
- Does this preserve the frozen v0.1 HTTP contract and document current limitations honestly?

## Verification

- [ ] I ran `.\mvnw.cmd -B clean install` on Windows or `./mvnw -B clean install` on macOS/Linux, and the full build and Spotless checks pass.
- [ ] I ran `npm run typecheck` in `frontend/` if I changed the helper.
- [ ] I ran the sample application or added/updated tests for the changed behavior.
- [ ] I confirmed no secrets, tokens, presigned URLs, credentials, generated build outputs, or local-only files are included.

## Documentation and changelog

- [ ] I updated the relevant documentation under `docs/` or `README.md` if behavior changed.
- [ ] I added an entry under `[Unreleased]` in `CHANGELOG.md` for user-visible changes.

## Additional notes

Add any migration notes, screenshots (without secrets), or follow-up items here.
