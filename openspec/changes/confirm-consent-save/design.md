## Context

`ConsentSettingsViewModel.save()` sets `outcome = Success`, and nothing reads it. The outcome stays in the state until the next result. The other screens show a one-time message with a snackbar inside `LaunchedEffect(flag)` and clear the flag after the snackbar has closed.

## Goals / Non-Goals

**Goals:** a visible and announced confirmation, once per successful save.

**Non-Goals:** the consent page at sign-up; a confirmation after the user has left the page while the save was in flight; other snackbars.

## Decisions

### D1: The result is cleared before the message is shown

The screen calls `onSuccessShown()` first and then shows the snackbar from the screen's coroutine scope. Clearing after the snackbar has closed, as the other screens do, shows the message again after a rotation in those four seconds. The cost: a rotation while the message is visible takes it away early.

### D2: "Simpan" closes the previous message

A tap on "Simpan" dismisses the visible snackbar before the save starts. So a failed save never stands beside "Pilihan tersimpan", and a repeated message is a new one for a screen reader. The error already goes away in the same way.

### D3: The live region stands on the text

The Material `SnackbarHost` puts its live region on a box around the snackbar. TalkBack announces that. Compose for iOS (1.12.2, `Accessibility.ios.kt`) announces a live region only when the node itself has a label, and the box has none. So this host draws the same Material `Snackbar` with a polite live region on the text, as the error text of this page has. A test asserts it on the text node.

The other snackbars of the app have the same gap on iOS. They are not changed here; that is a change of its own.

### D4: A refused save is an error

`ConsentRepository` refuses a save while another one runs and answers `Cancelled`. The view model blocks its own double taps, so here `Cancelled` always means: a save of an earlier visit is still running, and this one was not sent. That was silent. It now shows the retryable error.

## Standards conformance

- State (`docs/11` § 2.2): one-time events are state, cleared by an `onXxxShown()` callback. No event stream, no new pattern.
- Copy through `:shared:resources`; the snackbar is the Material component in the screen's own `Scaffold`, as on Undang teman.

**Layers (docs/12):** mobile only. The server already answers `200` with the stored values.

## Preflight

- **Human-required tasks:** the text was new copy; the operator approved "Pilihan tersimpan" on 24 December 2026. Nothing else.
- **Cohesion:** no field is added or read.
- **Tests:** every new scenario maps to `ConsentSettingsScreenTest`; the clearing also to `ConsentSettingsViewModelTest`, which runs on iOS too.

## Risks / Trade-offs

- [The snackbar covers the end of the page for four seconds] → at 100% text the page is shorter than the screen; at 200% it scrolls and the snackbar goes away by itself.
