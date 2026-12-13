## MODIFIED Requirements

### Requirement: This change delivers no mobile or admin client surface

The backend edit + history endpoints SHALL be the entire scope of this change; the mobile edit/history UI ("Riwayat edit" modal + "Diedit" label) and the admin report-queue "post has edit history" filter SHALL be delivered by separate follow-up changes built against these endpoints. This change SHALL add no `:mobile:app` and no admin-panel code.

#### Scenario: No client UI ships in this change

- **WHEN** this change is implemented
- **THEN** the implementation adds backend routes/service/migration/tests only
- **AND** no `:mobile:app` or admin-panel files are modified

#### Scenario: Follow-up surfaces are delivered by their own changes

- **WHEN** the backend capability lands
- **THEN** the deferred surfaces SHALL be delivered by later changes that MODIFY their own capabilities, never folded into this one
- **AND** both are now delivered: the mobile edit/history UI by `mobile-post-editing`, and the admin edit-history filter by `admin-report-queue-has-edit-history-filter` (requirement "Reports can be filtered to posts with edit history" in `admin-report-queue`, issue #191)
