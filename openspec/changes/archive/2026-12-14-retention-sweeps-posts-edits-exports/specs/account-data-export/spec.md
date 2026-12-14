## MODIFIED Requirements

### Requirement: The download link is time-limited and the request expires

The signed download URL SHALL be valid for 24 hours; `download_expires_at` records the deadline. Once `download_expires_at` has passed, the export's effective status SHALL be reported as `expired` and the status read MUST NOT hand out a fresh URL for that request — the user must request a new export. While the request is still `ready`, the status read SHALL presign its fresh URL for `min(24 hours, download_expires_at − now)`, so no URL it hands out outlives the download window. With less than one second left, it SHALL return no URL. The export object SHALL be removed after the download window by the `scheduled-retention-cleanup` worker ("Scheduled expired export-archive removal"): the worker deletes the object, then persists `status = 'expired'` and clears `r2_object_key`. An expired or leaked URL therefore resolves to nothing, and no object-storage lifecycle rule is required. A `failed` row never reaches that sweep, so when the export worker has attempted to store an archive for a request it then marks `failed` (the upload, the presign or the `ready` update fails), it SHALL delete that key at once, best effort: an upload that errors may still have stored the object, and deleting a key that was never stored is harmless.

#### Scenario: Ready export carries a 24h deadline
- **WHEN** an export transitions to `ready`
- **THEN** `download_expires_at ≈ NOW() + 24 hours`

#### Scenario: Past-deadline export reads as expired
- **WHEN** a user reads the status of a `ready` request whose `download_expires_at` is in the past
- **THEN** the response reports `expired` and does not return a fresh durable download URL

#### Scenario: The status read's URL never outlives the window
- **GIVEN** a `ready` request whose `download_expires_at` is two hours ahead
- **WHEN** the user reads its status
- **THEN** the URL is presigned with a TTL of at most two hours

#### Scenario: A removed archive reads as expired with no URL
- **GIVEN** a request the retention worker already marked `expired` with `r2_object_key IS NULL`
- **WHEN** the user reads its status
- **THEN** the response reports `expired` with no download URL AND no presign is attempted

#### Scenario: An archive stored for a request that then fails is deleted
- **GIVEN** a `pending` export request
- **WHEN** the worker stores its archive but presigning the URL fails
- **THEN** the request is `failed` AND the stored archive has been deleted

#### Scenario: An upload that errors still has its key deleted
- **GIVEN** a `pending` export request
- **WHEN** the worker's upload of the archive errors
- **THEN** the request is `failed` AND a delete was issued for the archive's key
