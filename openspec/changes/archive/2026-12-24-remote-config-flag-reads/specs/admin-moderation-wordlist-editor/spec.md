## MODIFIED Requirements

### Requirement: The editor degrades to read-only when Remote Config write credentials are absent

When the service is not configured with Remote Config write credentials, the publish seam SHALL report write-unavailable (typed failure, never a thrown crash). In that state the editor SHALL render read-only, with no write controls, no entry count (the same credentials read the list) and an inline notice, and any attempted write SHALL fail safely with no publish, no audit row, and no `500`.

#### Scenario: Write-unconfigured renders read-only
- **WHEN** Remote Config write credentials are not configured and an admin loads the editor
- **THEN** the page renders read-only with no write controls, the entry count shown as unknown, and a notice that writes are unavailable

#### Scenario: A failed template read is not shown as missing credentials
- **WHEN** Remote Config write credentials are configured but the Server template cannot be read
- **THEN** the page says that Remote Config could not be read AND shows the entry count as unknown, never as 0 AND offers no write controls AND a submitted publish fails safely with no publish, no audit row, and no `500`

#### Scenario: A write attempted while write-unconfigured fails safely
- **WHEN** a wordlist publish is submitted while Remote Config write credentials are absent
- **THEN** the request fails safely with no publish AND no `admin_actions_log` row AND no `500` response
