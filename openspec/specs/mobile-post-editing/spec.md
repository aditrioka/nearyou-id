# mobile-post-editing Specification

## Purpose

The `mobile-post-editing` capability is the `:mobile:app` surface for the shipped premium post-editing backend (`PATCH /api/v1/posts/{post_id}` + `GET /api/v1/posts/{post_id}/edits`). On the post-detail screen it adds: an Edit affordance for the viewer's own post within the 30-minute window (gated by the server-authoritative `isAuthor` from `single-post-read`), a prefilled edit screen reusing the post-creation content editor, reactive premium gating (a `403 premium_required` raises the "Aktifkan Premium" upsell — no client-side premium flag) with the full edit error-contract mapped to Bahasa Indonesia UX, a "Diedit [relative time]" label driven by the `editedAt` projection, and a "Riwayat edit" bottom sheet listing the chronological "Versi ke-N" content versions (no location). Post-detail reads this edit state via a `single-post-read` refresh on each resume, degrading silently on failure. The same `editedAt` projection also drives the "Diedit" label on the Nearby, Following, Global and profile-list cards; `mobile-post-card` renders it. The chat context-card edit-history navigation is tracked follow-up work and is not part of this capability.
## Requirements
### Requirement: The post-detail screen offers an Edit affordance on the viewer's own recent post

The `:mobile:app` post-detail screen SHALL present an **Edit** affordance for a post when, and only when, the post was authored by the current viewer AND the post is within the 30-minute edit window measured from its `createdAt`. Authorship SHALL be determined by the server-authoritative `isAuthor` flag from the `single-post-read` projection (the client cannot otherwise determine ownership — neither the post-detail route payload nor the projection carries `author_id`); the 30-minute window SHALL be a client-side hint computed from `createdAt`. For a post authored by another user (`isAuthor` false or not yet resolved), or the viewer's own post whose `createdAt` is more than 30 minutes ago, the Edit affordance SHALL NOT be shown. The window hint is advisory only; the backend `PATCH /api/v1/posts/{post_id}` remains the authoritative gate, so a boundary case (clock skew) that surfaces the affordance and then receives `409 edit_window_expired` SHALL be handled gracefully (see the error-mapping requirement) rather than crashing or showing a generic failure.

#### Scenario: Own fresh post shows the Edit affordance

- **WHEN** the viewer opens post-detail for their own post created 5 minutes ago
- **THEN** the Edit affordance is shown

#### Scenario: Own stale post hides the Edit affordance

- **WHEN** the viewer opens post-detail for their own post created 45 minutes ago
- **THEN** the Edit affordance is not shown

#### Scenario: Another user's post never shows the Edit affordance

- **WHEN** the viewer opens post-detail for a post authored by someone else
- **THEN** the Edit affordance is not shown regardless of the post's age

### Requirement: Post-detail reads edit state from a single-post-read refresh

Because the post-detail screen is otherwise driven by its navigation route payload (which carries no edit state), it SHALL fetch the `single-post-read` projection (`GET /api/v1/posts/{post_id}`) on each resume — the first open AND the return from the edit screen — to obtain the current `content` (freshening a post edited elsewhere or just now), `editedAt` (the "Diedit" label signal), and `isAuthor` (the Edit-affordance gate). A failed refresh SHALL degrade silently: the header keeps its route-payload content and the "Diedit" label / Edit affordance stay hidden — it SHALL NOT error the post-detail surface.

#### Scenario: A successful edit is reflected on return to post-detail

- **WHEN** the viewer edits their post and the edit screen pops back to post-detail
- **THEN** post-detail's resume refresh re-reads the post and renders the updated content and the "Diedit" label

#### Scenario: A failed refresh degrades silently

- **WHEN** the single-post-read refresh fails (a non-200 or transport error)
- **THEN** post-detail keeps its route-payload content and shows no "Diedit" label and no Edit affordance (no error chrome)

### Requirement: Selecting Edit opens a prefilled editor that submits a content edit

Selecting the Edit affordance SHALL open a dedicated edit destination prefilled with the post's current content, reusing the post-creation content editor (the 280-character limit and the same empty/over-length client validation). The editor SHALL submit the new content to `PATCH /api/v1/posts/{post_id}`. On a `200` response the flow SHALL return to post-detail rendering the updated content and the "Diedit" label, without requiring a manual refresh. The edit SHALL change content only — the editor SHALL NOT expose a location or any other post field.

The editor SHALL look like the composer (mockup frame 6, `mobile-post-creation`): the shared 48 dp top bar with the close ✕, the title `stringResource(Res.string.post_edit_title)` and "Simpan" as a filled pill; the text without a box in 18/26; and the counter with its ring in a bar directly above the keyboard. An error SHALL stand below the text.

Like the composer, the field SHALL take the focus once, when the editor opens, so the keyboard opens by itself. The cursor SHALL stand behind the text. Coming back from the paywall does not take the focus again. Screen readers SHALL hear the title as the name of the screen. With a screen reader on, the field SHALL take the focus one second after the screen opens, so the name of the screen is said first.

#### Scenario: Successful edit updates the post in place

- **WHEN** the viewer edits their fresh post to new valid content and submits, and the backend returns `200`
- **THEN** the flow returns to post-detail showing the new content
- **AND** the "Diedit" label is shown

#### Scenario: Client validation mirrors post creation

- **WHEN** the viewer clears the editor or types past 280 characters
- **THEN** the submit action is blocked by the same client-side validation post creation uses (no network call is made)

#### Scenario: The text field has the cursor when the editor opens

- **GIVEN** a post with the text "isi awal"
- **WHEN** its editor opens AND the viewer types " baru" without tapping the field
- **THEN** the field contains "isi awal baru"

#### Scenario: A screen reader says the name of the editor first

- **GIVEN** a screen reader is on
- **WHEN** the editor opens
- **THEN** the field has no focus after 0.9 seconds AND has it after 1.2 seconds

#### Scenario: The counter stands in the bar at the bottom

- **WHEN** the editor opens with a text of 8 characters
- **THEN** it shows the title "Edit postingan" AND the counter "8/280" below the text field

#### Scenario: The editor exposes content only

- **WHEN** the edit destination is shown
- **THEN** it presents only the text content field (no location control or other post field)

### Requirement: Premium gating is reactive on the backend 403

The edit flow SHALL NOT read a client-side premium flag before allowing an edit attempt. It SHALL attempt the `PATCH` and react to the response, mirroring the shipped `mobile-search` reactive-gate house pattern.

When the submit returns `403 premium_required`, the flow SHALL present the Premium upsell ("Aktifkan Premium" CTA) rather than a generic error, and the post SHALL remain unchanged in the UI. The upsell's CTAs:
- "Aktifkan Premium" SHALL dismiss the upsell AND invoke the edit screen's hoisted `onActivatePremium`. `appEntryProvider` wires that to push `PaywallRoute(entry = PaywallEntry.EDIT_GATE)` onto the root back stack (the `mobile-paywall` capability, frame 17).
- The dismiss action SHALL only dismiss.

During the post-purchase webhook-lag window (`mobile-premium-entitlement` § "Upsell surfaces show the activating notice during the webhook-lag window") the `403 premium_required` upsell SHALL render the shared `PremiumActivatingDialog` instead: the `premium_activating_title` / `premium_activating_body` copy and a single "Tutup" that dismisses, with no "Aktifkan Premium" CTA and no `EDIT_GATE` push. The editor text stays as typed, so the viewer can submit again. This reads the signal only to choose the upsell's rendering after the `403`. The attempt itself is still never gated on a client premium flag (§ "No premium pre-check gates the attempt").

The edit screen stays navigation-free (no back-stack reference). The CTA MUST NOT be a dismiss-only dead end: the paywall shipped, so the v1 "no paywall yet" placeholder is retired.

#### Scenario: Free-tier user is shown the Premium upsell

- **WHEN** a Free-tier viewer submits an edit and the backend returns `403 premium_required`
- **THEN** the Premium upsell is presented (the "Aktifkan Premium" CTA), not a generic error
- **AND** the displayed post content is unchanged

#### Scenario: The upsell CTA invokes the hoisted callback

- **GIVEN** `EditPostScreen` composed with a recording `onActivatePremium` over a `PostEditFlow` returning `PremiumRequired`
- **WHEN** the viewer submits an edit and taps "Aktifkan Premium"
- **THEN** `onActivatePremium` fires exactly once AND the upsell is dismissed

#### Scenario: The edit gate opens the paywall as EDIT_GATE

- **GIVEN** the edit upsell shown under the real `appEntryProvider`
- **WHEN** "Aktifkan Premium" is tapped
- **THEN** the root back stack's top entry is `PaywallRoute(entry = PaywallEntry.EDIT_GATE)`

#### Scenario: Dismissing the upsell does not open the paywall

- **GIVEN** the edit upsell shown with a recording `onActivatePremium`
- **WHEN** the dismiss action is tapped
- **THEN** the upsell is dismissed AND `onActivatePremium` is not invoked

#### Scenario: No premium pre-check gates the attempt

- **WHEN** the viewer selects Edit
- **THEN** the editor opens and the attempt is made without first reading any client-side premium/entitlement flag (the 403 path is the gate)

#### Scenario: The 403 upsell shows the activating notice after a confirmed purchase

- **GIVEN** `EditPostScreen` whose Koin graph binds a `PremiumEntitlementSession` on which `onPurchaseConfirmed()` has run, over a `PostEditFlow` returning `PremiumRequired`, with a recording `onActivatePremium`
- **WHEN** the viewer submits an edit
- **THEN** the activating notice (`premium_activating_title` + `premium_activating_body`) is shown with no "Aktifkan Premium" control AND tapping "Tutup" dismisses it AND `onActivatePremium` is never invoked AND the editor keeps the typed content

### Requirement: The full backend edit error contract maps to distinct user-facing outcomes

The edit flow SHALL map each documented `PATCH /api/v1/posts/{post_id}` failure to a distinct, localized (Bahasa Indonesia) user-facing outcome, and in every failure case SHALL leave the displayed post content unchanged:

- `409 edit_window_expired` → an "edit window has passed" message (safe to reveal to the owner)
- `400` over-length / empty → inline editor validation (no separate error chrome)
- `400 no_changes` → a "no changes to save" message
- `400 content_moderated_profanity` (and other `content_moderated_*` codes) → a content-rejected-by-moderation message
- `409` temporal-collision (the retryable conflict) → the message "Coba lagi sebentar."
- `429` → a rate-limit message that respects the `Retry-After` hint
- `404` → a generic not-found message

#### Scenario: Expired window is distinguished from a generic error

- **WHEN** an edit submit returns `409 edit_window_expired`
- **THEN** the flow shows the window-expired message (distinct from the temporal-collision and not-found messages)

#### Scenario: Moderation rejection is surfaced as such

- **WHEN** an edit submit returns `400 content_moderated_profanity`
- **THEN** the flow shows the moderation-rejected message and the displayed content is unchanged

#### Scenario: Temporal collision shows the retry copy

- **WHEN** an edit submit returns the retryable `409` temporal-collision
- **THEN** the flow shows "Coba lagi sebentar."

#### Scenario: Rate limit respects Retry-After

- **WHEN** an edit submit returns `429` with a `Retry-After` header
- **THEN** the flow shows a rate-limit message and does not silently retry before the hinted delay

#### Scenario: No-op edit shows the no-changes message

- **WHEN** an edit submit returns `400 no_changes`
- **THEN** the flow shows the "no changes to save" message (distinct from the over-length/empty inline validation and the generic not-found message) and the displayed content is unchanged

#### Scenario: Not-found renders the generic message

- **WHEN** an edit submit returns `404`
- **THEN** the flow shows the generic not-found message (distinct from `409 edit_window_expired` and the moderation/temporal/rate-limit messages) and the displayed content is unchanged

### Requirement: Edited posts display a "Diedit" label in post-detail

A post that the post-detail projection reports as edited (its `editedAt` is present) SHALL display a "Diedit [relative time]" label, where the relative time is rendered from `editedAt`. A post with no `editedAt` (never edited) SHALL NOT display the label. The label is the entry point to the edit-history modal.

#### Scenario: Edited post shows the Diedit label

- **WHEN** post-detail renders a post whose projection carries a non-null `editedAt`
- **THEN** a "Diedit [relative time]" label is shown

#### Scenario: Unedited post shows no Diedit label

- **WHEN** post-detail renders a post whose projection has no `editedAt`
- **THEN** no "Diedit" label is shown

### Requirement: Tapping the Diedit label opens the "Riwayat edit" history modal

Tapping the "Diedit" label SHALL open a screen-local "Riwayat edit" modal, the shared bottom sheet (`mobile-design-system` § "Sheets open in 250 ms and close in 200 ms"), that loads `GET /api/v1/posts/{post_id}/edits` and lists the content versions in chronological order, each labelled "Versi ke-N" (1-based, as returned by the endpoint). The modal SHALL render content, version label, and edit time only — never a location field (matching the endpoint's no-location contract). Each version SHALL be a flat row with a 1 dp line below it: the label in bold and the edit time on one line, then the content. System back, a drag down and a tap outside SHALL close the modal and leave post detail open. The modal SHALL present, with the shared list states, a loading state while fetching, an empty state for a post with no recorded versions, and an error state (with a retry affordance) on a failed load.

The client history DTO MUST bind the endpoint's actual wire keys, which are **snake_case** — `version_label`, `content`, `edited_at` — as emitted by `PostEditRoutes.kt` (a hand-built JSON object, NOT the stale spec JSON example). A client DTO derived from camelCase would silently fail to parse (the PR #128 casing-drift precedent); a negative-guard test SHOULD assert the snake_case binding.

#### Scenario: History versions bind the snake_case wire keys

- **WHEN** the history modal deserializes a `GET /api/v1/posts/{post_id}/edits` response
- **THEN** each version binds from the snake_case keys `version_label`, `content`, and `edited_at` (a camelCase `editedAt`/`versionLabel` body does NOT populate the version)

#### Scenario: History modal lists versions in order

- **WHEN** the viewer taps the Diedit label for a post edited twice and the history loads
- **THEN** the modal lists the two snapshots in chronological order labelled "Versi ke-1" and "Versi ke-2"

#### Scenario: History modal renders no location

- **WHEN** the history modal renders a version
- **THEN** it shows the content snapshot, its "Versi ke-N" label, and the edit time, and shows no location/coordinate value

#### Scenario: History load failure shows a retry state

- **WHEN** the `GET /api/v1/posts/{post_id}/edits` call fails
- **THEN** the modal shows an error state with a retry affordance (not a crash or blank modal)

#### Scenario: System back closes the history only

- **GIVEN** the history modal open over post-detail
- **WHEN** the viewer presses system back
- **THEN** the modal closes AND post-detail is still shown

### Requirement: This change does not add chat context-card edit-history navigation

This change SHALL NOT add edit-history navigation or the "post edited after you chatted" banner to chat context cards (the embedded-post surface in chat). That behavior (`docs/03` § Chat Context Card UX; Phase 4 item 14) is deferred to a separate follow-up change and SHALL be tracked as a `follow-up` issue, not silently dropped.

#### Scenario: Chat embeds are unchanged by this change

- **WHEN** a chat message embeds a post that has edit history
- **THEN** the chat context card is unchanged by this change (no edit-history banner or navigation added)

#### Scenario: The deferred chat edit-nav is tracked

- **WHEN** this change is implemented
- **THEN** the chat context-card edit-history navigation remains tracked as explicit follow-up work (a filed `follow-up` issue) for a later change

### Requirement: Timeline cards surface the edited state through the shared post card

The edited state SHALL NOT be a post-detail-only surface. The Nearby, Following and Global timeline cards, and the profile list cards that reuse the same shared card, SHALL show the same "Diedit [relative time]" label as post detail whenever the post has edit history. That label is the `post_edit_edited_label` string with the sentence-form relative age of the most recent edit. Its source SHALL be the per-post `editedAt` that the timeline and profile list reads project (`nearby-timeline`, `following-timeline`, `global-timeline`, `profile-post-lists`). That projection SHALL come from the same shared `MAX(post_edits.edited_at)` fragment that `single-post-read` uses, so a card and its post detail never disagree about whether a post is edited. The card label opens post detail through the whole-card tap; the "Riwayat edit" history stays a post-detail affordance. Rendering is owned by `mobile-post-card` § "The card shows the \"Diedit\" label for an edited post". This supersedes the deferral tracked by issue #338.

#### Scenario: An edited post shows Diedit on its timeline card and on post detail

- **GIVEN** a post with edit history is returned by a Nearby, Following or Global read
- **WHEN** the feed renders its card and the viewer then opens it
- **THEN** the card shows the "Diedit" label AND post detail shows the "Diedit" label for the same most recent edit

#### Scenario: A never-edited post shows no Diedit label on its card

- **GIVEN** a post with no edit history is returned by a Nearby, Following or Global read
- **WHEN** the feed renders its card
- **THEN** the card shows no "Diedit" label

### Requirement: Leaving the editor asks before unsaved changes are lost

When the text in the editor differs from the text it opened with, leaving the editor SHALL first ask. Spaces and line breaks at the start and the end do not count as a difference; an emptied field does. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the editor: the title `stringResource(Res.string.post_edit_discard_title)` ("Buang perubahan ini?"), the text `stringResource(Res.string.post_edit_discard_body)`, and the two buttons of the composer's question (`mobile-post-creation`), below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang") closes the editor. No edit is sent and the post stays as it was.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis") closes the dialog. The changed text stays. A tap outside and system back on the dialog do the same.

Without a difference the editor SHALL close at once, and the back gesture SHALL keep its normal preview. While a save is in flight it SHALL also close at once, because the server may already have the text, and the save SHALL still run to its end. A successful save SHALL never ask. After a failed save, also the `403 premium_required`, leaving SHALL ask again. The question SHALL be asked, and SHALL take system back, only while `EditPostRoute` is the last entry of the root back stack.

#### Scenario: Closing with a change asks first

- **GIVEN** the editor opened with "isi awal" and changed to "isi baru", and again with the field emptied
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the editor is still open

#### Scenario: System back with a change asks first

- **GIVEN** the editor with a changed text on the root back stack
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the change away closes the editor

- **GIVEN** the dialog over a changed text
- **WHEN** "Buang" is tapped
- **THEN** the editor closes AND no edit is sent

#### Scenario: Going on keeps the changed text

- **GIVEN** the dialog over the changed text "isi baru"
- **WHEN** "Lanjut menulis" is tapped, or system back is pressed on the dialog
- **THEN** the dialog is gone AND the field still contains "isi baru"

#### Scenario: Without a change there is nothing to ask

- **GIVEN** the editor opened with "isi awal" and not touched, and again changed and changed back, and again with only a space added at the end
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the editor closes without a dialog

#### Scenario: A save in flight does not ask

- **GIVEN** the editor with a changed text, "Simpan" tapped, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the editor closes without a dialog AND the save is not cancelled

#### Scenario: A saved change does not ask

- **GIVEN** the editor with a changed text
- **WHEN** it is saved and the server accepts it
- **THEN** the editor closes without a dialog

#### Scenario: A failed save still asks

- **GIVEN** the editor with a changed text, "Simpan" tapped, the backend answered `403 premium_required`, and the upsell dismissed
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the editor is still open

#### Scenario: An editor that is sliding away does not ask

- **GIVEN** "Buang" was tapped and the editor is still sliding away
- **WHEN** the close ✕ is tapped again
- **THEN** no dialog is shown AND no other screen closes

#### Scenario: Back belongs to the screen over the editor

- **GIVEN** the editor with a changed text and the paywall over it
- **WHEN** system back is pressed
- **THEN** only the paywall closes AND no dialog is shown

### Requirement: Post-detail follows a save that ends after the editor was closed

Leaving the editor does not cancel a save on its way, so the save can end after post-detail has read the post. Post-detail SHALL then show the saved text and read the post again for the "Diedit" label. A read that ran while the save ended SHALL NOT bring the old text or the old label state back. When the second read fails, the saved text SHALL stay.

#### Scenario: The save ends after the read

- **GIVEN** the viewer closed the editor during a save, and post-detail has read the post with the old text
- **WHEN** the save succeeds
- **THEN** post-detail shows the new text, reads the post once more, and shows the "Diedit" label

#### Scenario: The save ends during the read

- **WHEN** the save succeeds while post-detail's read is on its way, and that read answers with the old text
- **THEN** post-detail shows the new text

#### Scenario: The second read fails

- **WHEN** the save succeeds after post-detail's read and the next read fails
- **THEN** post-detail shows the new text

#### Scenario: The post is open on two pages

- **GIVEN** two open post-detail pages of the same post
- **WHEN** a save succeeds and both pages read the post
- **THEN** both show the new text and the "Diedit" label, whichever read answers first

#### Scenario: Another post or another kind of change

- **WHEN** an edit of another post, or a like of this post, is recorded
- **THEN** post-detail does not read the post again

