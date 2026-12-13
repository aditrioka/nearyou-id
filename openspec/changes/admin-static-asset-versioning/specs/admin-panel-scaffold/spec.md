## ADDED Requirements

### Requirement: Admin static asset URLs carry a content version

The system SHALL link every vendored asset that an admin template loads (`admin.css`, `htmx.min.js` and `admin.js`) by a URL of the form `/admin/static/<file>?v=<version>`.

`<version>` SHALL be the first 12 lowercase hex digits of the SHA-256 of the asset's bytes, as the static route serves them. It SHALL be computed from the classpath resource when the admin module starts, so equal bytes give an equal version and a change to the bytes changes it. A template asset missing from the classpath SHALL fail startup.

The versioned URLs SHALL reach the templates only through the `adminAssets` Pebble global. No admin template SHALL contain a literal `/admin/static/` URL. Wherever another requirement of this capability or of `admin-login` names an asset `src` or `href` as `/admin/static/<file>`, the rendered attribute carries this `?v=<version>` query on the same path.

The served bytes SHALL NOT change, so the `htmx.min.js.SHA256SUMS` pin of every file in `admin/static/` still holds. The font that `admin.css` loads is not a template asset and stays unversioned.

A request for an asset SHALL be answered with the asset's current bytes whatever its `v` value: the current version, an older version, or none. The app SHALL NOT add a `Cache-Control` header to any of them; the session gate remains the only `Cache-Control` setter in the admin module.

#### Scenario: Every rendered admin page links its assets by the current versioned URL

- **GIVEN** an authenticated session
- **WHEN** the client requests every GET route inside the `authenticate(ADMIN_AUTH_NAME)` block, as a full page and as an HTMX fragment, and `GET /admin/login` without a session
- **THEN** every `/admin/static/` reference in each response body SHALL be one of `/admin/static/admin.css?v=<v1>`, `/admin/static/htmx.min.js?v=<v2>` or `/admin/static/admin.js?v=<v3>`, where each version is computed from that asset's served bytes
- **AND** the login page SHALL reference all three

#### Scenario: The version follows the asset bytes

- **WHEN** the version of a byte sequence is computed twice, and again after one byte is changed
- **THEN** the first two versions SHALL be equal 12-hex-digit strings
- **AND** the version of the changed bytes SHALL differ

#### Scenario: No template hard-codes a static asset URL

- **WHEN** every template under `templates/admin/` is scanned
- **THEN** none SHALL contain the substring `/admin/static/`
- **AND** the set of asset names the templates look up in `adminAssets` SHALL equal `admin.css`, `htmx.min.js` and `admin.js`

#### Scenario: A missing template asset fails startup

- **WHEN** the versioned URLs are computed against a classpath without the admin assets
- **THEN** the computation SHALL fail, naming the missing file

#### Scenario: Asset requests get the current bytes and no app Cache-Control

- **WHEN** a client requests each template asset with its current `v`, with an outdated `v`, and with no `v`
- **THEN** each response SHALL be `200` with the same bytes
- **AND** none SHALL carry a `Cache-Control` header
