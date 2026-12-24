## Context

`ConsentSettingsViewModel.save()` sets `outcome = Success`, and nothing reads it. The outcome stays in the state until the next result. The other screens show a one-time message with a snackbar inside `LaunchedEffect(flag)` and clear the flag after the snackbar has closed.

## Goals / Non-Goals

**Goals:** a visible and announced confirmation, once per successful save.

**Non-Goals:** the consent page at sign-up; a confirmation after the user has left the page while the save was in flight; other snackbars.

## Decisions

### D1: The result is cleared before the message is shown

The screen calls `onSuccessShown()` first and then shows the snackbar from the screen's coroutine scope. Clearing after the snackbar has closed, as the other screens do, fails twice here: a rotation in those four seconds shows the message again, and a second save in those four seconds changes `Success` to `Success`, which is no change and shows nothing. The cost: a rotation while the message is visible takes it away early.

### D2: "Simpan" closes the previous message

A tap on "Simpan" dismisses the visible snackbar before the save starts. So a failed save never stands beside "Pilihan tersimpan", and a repeated message is a new one for a screen reader. The error already goes away in the same way.

### D3: No live region of our own

The Material `SnackbarHost` marks a snackbar as a polite live region and keeps it longer when an accessibility service is on. A test asserts the live region, because the requirement depends on it.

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
