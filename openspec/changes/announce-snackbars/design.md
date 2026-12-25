## Context

Twelve files in `mobile/app/src/commonMain` call Material's `SnackbarHost`. Eleven use its default snackbar. `ConsentSettingsScreen` draws its own since #765, with the live region on the text.

Read in Compose for iOS 1.12.2, `Accessibility.ios.kt` (`traverseChildren`): a node with `LiveRegion` is announced when its own label or value is new. Material's `SnackbarHost` sets `liveRegion`, `paneTitle` and `dismiss` on a `Box`; none of these is a label.

## Goals / Non-Goals

**Goals:** VoiceOver announces every snackbar; TalkBack still speaks each one once; no new look.

**Non-Goals:** other messages that appear without a snackbar; how long a snackbar stays.

## Decisions

### D1: One shared host, not a fix per screen

`NearYouSnackbarHost(hostState, modifier)` wraps Material's `SnackbarHost`, so queueing, timing, animation and the pane title stay Material's. It passes its own content: Material's `Snackbar` with the same 12 dp padding, and the message `Text` as a polite live region. The screens keep their `SnackbarHostState` and their `showSnackbar` calls.

Rejected: a live region with merged semantics on Material's ready-made `Snackbar(data)`. It is shorter, but `Surface` is a traversal group, and on iOS that node becomes a container with its label in a second element. The variant with the text is the one that #765 checked with TalkBack.

### D2: Action and close button are carried over

No snackbar of the app has an action or a close button today. `SnackbarHostState.showSnackbar` accepts both, so a host that ignored them would drop a later "Coba lagi" without a word. The host draws them as Material does: a text button in `SnackbarDefaults.actionColor` for `actionLabel`, and the app's `CloseNavigationIcon` for `withDismissAction`.

### D3: A source test keeps screens on the shared host

`SnackbarHostSourceGuardTest` reads the main source sets of `:mobile:app` and fails when a file other than the host names Material's `SnackbarHost`, `Snackbar` or `BottomSheetScaffold` (it brings that host by default), or imports `material3.*`. This is the pattern of the other source guards. A Detekt rule would cost more for one import.

## Standards conformance

- `docs/11` § 2.8 lists the shared bars, buttons and sheets; the host is added there and named in § 4 as the pattern for this concern.
- One-time events (§ 2.2) stay as they are.

**Layers (docs/12):** mobile only. There is no server or admin part to a screen-reader announcement.

## Preflight

- **Human-required tasks:** none that block. Hearing VoiceOver needs an iPhone; the simulator bring-up is off during the staging push (operator, 2026-12-06).
- **Cohesion:** no field is added or read.
- **Doc reconciliation:** `mobile-settings` § "Consent settings reuse the existing mobile consent seam and submit via PATCH" asks for a Material snackbar whose text is a polite live region; the shared host is that.
- **Tests:** four scenarios map to `NearYouSnackbarHostTest` or `SnackbarHostSourceGuardTest`. "TalkBack speaks a message once" needs a real TalkBack, so task 3.3 covers it by hand. Nothing here hears VoiceOver; the first scenario tests the condition that Compose for iOS checks.

## Risks / Trade-offs

- [TalkBack could speak a message twice, because the box and the text are both live regions] → checked in TalkBack's speech log on an emulator; #765 saw one phrase per save.
- [A Material update changes its default snackbar and ours does not follow] → the host passes no color, shape or size of its own except the 12 dp around it.
