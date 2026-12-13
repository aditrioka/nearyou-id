## ADDED Requirements

### Requirement: Global cards show the Diedit label from the decoded editedAt

`GlobalTimelineApiClient`'s `GlobalPostDto` SHALL decode the optional bare camelCase `editedAt` key (`val editedAt: String? = null`; an absent key decodes to `null`, not a failure) of the shipped `GET /api/v1/timeline/global` wire. The display projection `GlobalTimelinePost` SHALL carry it (`editedAt: String?`, the ISO timestamp only: no PII, no coordinate), and the `GlobalTimelineScreen` card mapper (`toCardModel()`) SHALL pass it to `PostCardModel.editedAt`. The shared card then renders or omits the "Diedit {relative time}" label per `mobile-post-card` § "The card shows the \"Diedit\" label for an edited post". No other Global field, state or request changes.

#### Scenario: An edited Global post decodes editedAt and shows the label

- **GIVEN** a Global 200 body whose post object carries `"editedAt": "<ISO timestamp>"` in the shipped mixed-case wire
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` equals the timestamp AND the post's card shows the "Diedit" label

#### Scenario: An unedited Global post shows no label

- **GIVEN** a Global 200 body whose post object has no `editedAt` key
- **WHEN** the feed renders that post
- **THEN** the DTO's `editedAt` is `null` AND the post's card shows no "Diedit" label
