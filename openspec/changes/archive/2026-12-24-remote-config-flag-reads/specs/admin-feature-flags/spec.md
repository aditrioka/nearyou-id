## MODIFIED Requirements

### Requirement: The panel renders the canonical flag catalog with typed controls and the active environment

The page SHALL render exactly the canonical flag catalog: `image_upload_enabled`, `search_enabled`, `perspective_api_enabled`, `premium_username_customization_enabled` as boolean toggles (a flag that is not set shows neither ON nor OFF, and its control offers both values); `attestation_mode` as a three-valued enum control (`enforce` / `warn` / `off`); `moderation_match_threshold` as an editable integer; `premium_like_cap_override` as an editable integer (the Free daily like cap that `post-likes` reads, default 10 when unset); and `premium_image_upload_cap_override` as an editable integer (the Premium daily image-upload cap override consumed by `premium-image-upload`, default 50 when unset). It SHALL render `moderation_profanity_list` and `moderation_uu_ite_list` as read-only summaries (entry count + template version) with no content-editing control. It SHALL surface the active environment (e.g., `STAGING` / `PRODUCTION`) of the Remote Config project the running service is bound to. All rendered Remote Config values SHALL be HTML-escaped. The page SHALL say how soon a change takes effect: within 30 seconds, and up to 5 minutes for `perspective_api_enabled`, `moderation_match_threshold` and the word lists.

#### Scenario: Catalog renders with the correct control type per parameter
- **WHEN** the page renders
- **THEN** `attestation_mode` shows a three-valued enum control (not a boolean toggle) AND `moderation_match_threshold`, `premium_like_cap_override` and `premium_image_upload_cap_override` each show an integer input AND the boolean flags that are set show on/off toggles

#### Scenario: A flag that is not set shows neither ON nor OFF
- **WHEN** `search_enabled` is not set in the Server template AND an admin who can publish loads the page
- **THEN** its row shows neither ON nor OFF AND its control offers `true` and `false`

#### Scenario: The page says when a change takes effect
- **WHEN** the page renders
- **THEN** it states 30 seconds for a flag change AND 5 minutes for `perspective_api_enabled`, `moderation_match_threshold` and the word lists

#### Scenario: Active environment is shown
- **WHEN** the running admin service is bound to the staging Firebase project
- **THEN** the page surfaces `STAGING` as the active environment

#### Scenario: A Remote Config value containing markup is HTML-escaped
- **WHEN** a rendered parameter value contains HTML metacharacters
- **THEN** the rendered output is HTML-escaped and not interpreted as markup

### Requirement: A flag write validates the submitted value against the parameter type

A write SHALL validate the submitted value against the target parameter's type before any publish: `attestation_mode` accepts only `enforce` / `warn` / `off`; a boolean flag accepts only a boolean value; `premium_like_cap_override` and `premium_image_upload_cap_override` each accept only an integer within `[1, 10000]` (integer parameters, not booleans). An invalid value SHALL be rejected inline with no publish and no `feature_flag_toggled` audit row.

#### Scenario: Each attestation_mode value is accepted
- **WHEN** an authorized admin submits `attestation_mode` = `enforce`, `warn`, or `off` (each in turn) with a reason and the gates pass
- **THEN** the submitted value is published to the Server template AND audited once

#### Scenario: An unknown attestation_mode value is rejected
- **WHEN** an admin submits `attestation_mode` = a value outside {`enforce`, `warn`, `off`}
- **THEN** the write is rejected inline with no publish AND no `feature_flag_toggled` audit row

#### Scenario: A non-boolean value for a boolean flag is rejected
- **WHEN** an admin submits a non-boolean value for a boolean flag (e.g. `search_enabled = maybe`)
- **THEN** the write is rejected inline with no publish AND no `feature_flag_toggled` audit row

#### Scenario: The cap overrides validate as in-range integers

- **WHEN** the catalog validates `premium_like_cap_override` or `premium_image_upload_cap_override` = `100`, `50`, `true`, and `0`
- **THEN** `100` and `50` are valid (normalized to `100` / `50`) while `true` (a boolean for an integer parameter) and `0` (below the minimum of 1) are invalid — an invalid value is rejected inline with no publish and no `feature_flag_toggled` audit row

### Requirement: The panel degrades to read-only when Remote Config write credentials are absent

When the service is not configured with Remote Config write credentials, the publish seam SHALL report write-unavailable (typed failure, never a thrown crash). In that state `GET /admin/feature-flags` SHALL render the catalog read-only, with no write controls, each value as unknown (`—`, never OFF: the same credentials read the values) and an inline notice, and any attempted write SHALL fail safely with no publish, no audit row, and no `500`.

#### Scenario: Write-unconfigured renders read-only
- **WHEN** Remote Config write credentials are not configured and an admin loads the page
- **THEN** the page renders the catalog read-only with no write controls, every value shown as unknown, and a notice that writes are unavailable

#### Scenario: A failed template read is not shown as missing credentials
- **WHEN** Remote Config write credentials are configured but the Server template cannot be read
- **THEN** the page says that Remote Config could not be read AND shows every value as unknown, never as OFF AND offers no write controls AND a submitted write fails safely with no publish, no audit row, and no `500`

#### Scenario: A write attempted while write-unconfigured fails safely
- **WHEN** a write is submitted while Remote Config write credentials are absent
- **THEN** the request fails safely with no publish AND no `admin_actions_log` row AND no `500` response
