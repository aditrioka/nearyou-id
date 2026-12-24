## MODIFIED Requirements

### Requirement: Ad serving is OFF by default via the `ads_enabled` kill-switch

`ads_enabled` SHALL be sourced from the Remote-Config→Redis flag seam at `{scope:remote_config}:{flag:ads_enabled}` (docs/11 §3.3) and SHALL default to `false` when the flag is absent or `false`. The endpoint SHALL NOT serve `ads_enabled = true` to any viewer unless the flag is explicitly `true`. This is the launch kill-switch (BUILT-but-OFF, the `image_upload_enabled` precedent).

#### Scenario: Flag absent or false yields ads OFF

- **WHEN** the `ads_enabled` flag is unset or `false` and any authenticated user reads the config
- **THEN** `ads_enabled` is `false`

#### Scenario: Operator flip to ON propagates within the staleness budget

- **WHEN** the operator sets the `ads_enabled` flag to `true`
- **THEN** subsequent config reads return `ads_enabled = true` once the cached flag's short TTL elapses
