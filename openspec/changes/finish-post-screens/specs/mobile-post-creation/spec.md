## MODIFIED Requirements

### Requirement: Successful post returns to Home and refreshes the Nearby and Global feeds

On a `Success` outcome the composer's ViewModel SHALL invoke the hoisted `onPosted()` callback, and `appEntryProvider` SHALL then raise a one-shot post-created signal. After that the composer SHALL invoke its hoisted `onPostCreated()` callback, and `appEntryProvider` SHALL remove the composer entry from the back stack (`backStack.close(PostCreationRoute)`) to return to the home surface.

The `HomeRoute` entry SHALL consume that signal into a **feed reload key**. The key is an integer counter held with `rememberSaveable` inside the `HomeRoute` entry, so it is saved and restored together with the HomeRoute-scoped feed ViewModels across a configuration change. The entry SHALL pass the key down `AppShellScreen` → `HomeScreen` to the Nearby and Global feed screens.

`NearbyTimelineViewModel` and `GlobalTimelineViewModel` SHALL each record the first key they observe without fetching, because a freshly constructed ViewModel's own initial load is already current. Whenever the observed key changes, each SHALL re-fetch page 1 through its existing `reload()`: the prior list stays mounted and only `isRefreshing` toggles. A key change can arrive while a page-1 load issued under the previous key is still in flight (the viewer posted during a slow refresh). That load predates the post, so when it lands the ViewModel SHALL re-fetch page 1 once more. A load issued before any key was observed, which is the ViewModel's own first load, gets no follow-up. Both feeds carry the own-content self arm, so the viewer's new post appears in whichever of the two is on screen on return, and in the other the next time its pager page is shown.

The Following feed SHALL NOT be refreshed by a post. The viewer's own posts never appear in Following, because self-follow is impossible (`following-timeline` § "Following carries NO own-content self-arm").

The composer screen SHALL stay feed-agnostic: it references no timeline type and no reload trigger. The signal SHALL be state hoisted through the entry provider. It SHALL NOT be a `Channel`/`SharedFlow`/singleton event bus, a Nav3 result, or a `NavKey` parameter. Leaving the composer without a successful post (back / close) SHALL NOT change the key.

A post that is on its way when the composer closes SHALL still be sent (§ "Leaving the composer asks before a draft is lost"). The composer's screen stops reading its state as soon as it starts to close, so `onPostCreated()` can no longer be reached. `onPosted()` SHALL therefore come from the ViewModel itself, for every `Success`: with the composer open, sliding away or gone. It is the only place that raises the signal, so one post reloads the feeds once. The ViewModel SHALL use the callback of the current composition, also when a rotation came between the submit and the answer. A post that fails SHALL NOT change the key.

#### Scenario: A successful post re-fetches the Nearby feed on return

- **GIVEN** the real `appEntryProvider` hosting `HomeRoute` with the Nearby feed loaded once (fetch count 1)
- **WHEN** the composer is opened and a post is submitted with a `Success` outcome
- **THEN** the composer entry is removed from the back stack AND the Nearby feed is shown again AND the Nearby first-page fetch count becomes 2

#### Scenario: Leaving the composer without posting does not re-fetch

- **GIVEN** the real `appEntryProvider` hosting `HomeRoute` with the Nearby feed loaded once (fetch count 1)
- **WHEN** the composer is opened and then popped without a successful post
- **THEN** the Nearby first-page fetch count stays 1

#### Scenario: A post that arrives after the composer closed refreshes the feeds

- **GIVEN** the real `appEntryProvider` with the Nearby feed loaded once (fetch count 1), and a post submitted in the composer without an answer yet
- **WHEN** the composer is closed AND the server then accepts the post
- **THEN** the fetch count stays 1 until the answer AND becomes 2 after it

#### Scenario: A post that arrives while the composer slides away refreshes the feeds

- **GIVEN** the real `appEntryProvider` with the Nearby feed loaded once (fetch count 1), and a post submitted in the composer without an answer yet
- **WHEN** the close ✕ is tapped AND the server accepts the post while the composer is still sliding away
- **THEN** the fetch count becomes 2, and not more

#### Scenario: A post that arrives after a rotation reaches the current screen

- **GIVEN** a submitted post without an answer yet, and a rotation that composed the screen again over the same ViewModel
- **WHEN** the server accepts the post
- **THEN** the `onPosted` of the new composition is called once AND the one of the old composition is not

#### Scenario: A feed ViewModel records its first key and reloads only on a change

- **GIVEN** a `NearbyTimelineViewModel` (and, separately, a `GlobalTimelineViewModel`) whose initial load has completed (fetch count 1)
- **WHEN** it observes a feed reload key for the first time, then the same key again, then a different key
- **THEN** the first observation and the repeat do not fetch (count stays 1) AND the changed key re-fetches page 1 once (count 2) while the prior outcome is retained during the refresh

#### Scenario: A post made during an in-flight refresh still refreshes the feed

- **GIVEN** a feed ViewModel that has observed key `k` and has a pull-to-refresh in flight
- **WHEN** it observes key `k + 1` before that refresh lands, and the refresh then lands
- **THEN** exactly one more page-1 fetch is issued after the refresh lands (no concurrent fetch while it is in flight)

#### Scenario: An off-screen Global feed refreshes when next shown, Following never does

- **GIVEN** `HomeScreen` with the Nearby, Following and Global feeds each loaded once
- **WHEN** the feed reload key changes while the Nearby page is on screen, and the viewer then swipes to Following and then to Global
- **THEN** the Nearby fetch count becomes 2 AND the Following fetch count stays 1 AND the Global fetch count becomes 2 once its page is shown

#### Scenario: The reload key is hoisted saveable state, not an event bus

- **WHEN** inspecting `AppEntryProvider.kt`, `PostCreationScreen.kt` and the feed ViewModels
- **THEN** the `HomeRoute` entry holds the key with `rememberSaveable` AND `onPosted` raises the provider's one-shot signal AND `onPostCreated` pops the composer AND `PostCreationScreen.kt` references no `NearbyTimeline` / `GlobalTimeline` type, no `reload`, and no `ResultEventBus` AND no `Channel` / `SharedFlow` is introduced for the signal

### Requirement: Leaving the composer asks before a draft is lost

When the content field holds text that is not blank, leaving the composer SHALL first ask. The close ✕, the system back button and the back gesture SHALL then open a dialog instead of closing the composer: the title `stringResource(Res.string.post_create_discard_title)` ("Buang postingan ini?"), the text `stringResource(Res.string.post_create_discard_body)`, and two buttons of full width below each other:

- `stringResource(Res.string.post_create_discard_confirm)` ("Buang"), filled in the `error` color, closes the composer. No post is sent and the feeds do not reload.
- `stringResource(Res.string.post_create_discard_keep)` ("Lanjut menulis"), outlined, closes the dialog. The text stays as it was. A tap outside and system back on the dialog do the same.

Without such text, the composer SHALL close at once, also when an image is attached, and the back gesture SHALL keep its normal preview. While a post is in flight it SHALL also close at once, because the server may already have the text, and the post SHALL still be sent: closing the composer does not cancel it. An image upload is different. It SHALL stop with the composer, because without a post nobody would see the image. A successful post SHALL never ask. The question SHALL take system back only while `PostCreationRoute` is the last entry of the root back stack.

#### Scenario: Closing with a draft asks first

- **GIVEN** the composer with the text "halo"
- **WHEN** the close ✕ is tapped
- **THEN** the dialog is shown AND the composer is still open

#### Scenario: System back with a draft asks first

- **GIVEN** the composer with the text "halo" on the root back stack
- **WHEN** system back is pressed
- **THEN** the dialog is shown AND the back stack is unchanged

#### Scenario: Throwing the draft away closes the composer

- **GIVEN** the dialog over a draft
- **WHEN** "Buang" is tapped
- **THEN** the composer closes AND no post is submitted AND the feeds do not reload

#### Scenario: Going on keeps the text

- **GIVEN** the dialog over the draft "halo"
- **WHEN** "Lanjut menulis" is tapped
- **THEN** the dialog is gone AND the content field still contains "halo"

#### Scenario: Without text there is nothing to ask

- **GIVEN** the composer with an empty field, and again with spaces only
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the composer closes without a dialog

#### Scenario: A posted draft does not ask

- **GIVEN** the composer with the text "halo"
- **WHEN** it is submitted and the server accepts it
- **THEN** the composer closes without a dialog

#### Scenario: A post in flight does not ask

- **GIVEN** the composer with the text "halo", submitted, and no answer from the server yet
- **WHEN** the close ✕ is tapped, or system back is pressed
- **THEN** the composer closes without a dialog

#### Scenario: System back over the composer is not the composer's

- **GIVEN** the composer with the text "halo" AND it is not the last entry of the root back stack
- **WHEN** system back is pressed
- **THEN** the composer does not take it AND no dialog is shown

#### Scenario: A post on its way survives closing the composer

- **GIVEN** a submitted post without an answer from the server yet
- **WHEN** the composer closes, so its ViewModel is cleared, AND the server then answers
- **THEN** the submit ran to its end AND `onPosted` was called once when the server accepted the post, and not at all when it failed

#### Scenario: An image upload stops with the composer

- **GIVEN** an image upload in flight
- **WHEN** the composer closes, so its ViewModel is cleared
- **THEN** the upload is cancelled
