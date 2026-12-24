## 1. Publisher (defect: no ETag)

- [x] 1.1 Test with a local HTTP server that sends the `ETag` only on a gzip response; seen failing before the fix. The PUT answer is labelled gzip and is not, and still counts as published.
- [x] 1.2 `HttpServerTemplateTransport` asks for gzip and unpacks the answer; a missing `ETag` and a failed publish are logged.

## 2. Panel

- [x] 2.1 A read failure has its own state and message in the flag and word-list services, routes and templates; an unknown value is never OFF or 0.
- [x] 2.2 Write controls only for roles that can publish; an unset flag offers both values.
- [x] 2.3 `premium_like_cap_override` is an integer from 1 to 10,000.

## 3. Flag reads

- [x] 3.1 `RemoteConfigClientAdapter` reads through Redis for 30 seconds, unset and failed reads included (design D1).
- [x] 3.2 A gate and the adapter read each other's cached value correctly, in both orders, for not set, no answer, `true` and `false`.
- [x] 3.3 `OffSwitchMemory` below `RemoteConfigClient`, with tests for the adapter, Layer 3 and a flag that fails closed (design D2).
- [x] 3.4 `ModerationListLoader.loadThreshold()` caches the default when the parameter is not set, invalid or unreadable.

## 4. Docs and verification

- [x] 4.1 `docs/05`, `docs/07`, `docs/08`, `docs/10`, `docs/11`.
- [x] 4.2 Local gate per `docs/13` § 5 on fresh containers.
- [x] 4.3 Local check on a running server; before and after pictures of the flag page, the audit log and the hard-delete page. Evidence stays outside the repository.
- [x] 4.4 `openspec validate remote-config-flag-reads --strict`.
- [ ] 4.5 At archive: write the Purpose of `remote-config-flag-reads` and refresh the Purpose of `admin-feature-flags`.

## 5. Human-required (after the release; none blocks the merge)

- [ ] 5.1 Operator: replace the staging RevenueCat key with one created for API V1 (`docs/10`).
- [ ] 5.2 First publish from the staging panel, which shows whether the service account may write (`design.md` § Risks).
