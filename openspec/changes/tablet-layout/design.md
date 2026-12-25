## Context

`App.kt` holds one `NavDisplay`. The section shell is its `HomeRoute` entry, and every other page is pushed over it. Navigation 3 composes only the page on top, so the shell with its bottom bar is not in the composition while a post is open. The selected section lives in the shell, the unread counts in a ViewModel of the `HomeRoute` entry.

What must keep working: the kept section and feed positions, back from a section to Beranda, a tap on the open section, predictive back, one owner of the window insets, the sideways swipe that is no tap, and the whole phone layout.

## Goals / Non-Goals

**Goals:** the tablet layout of mockups 20 and 21, with the pages themselves unchanged.

**Non-Goals:** a layout for phones in landscape; a list and a detail side by side outside Pesan (the operator chose one column); hinge handling on foldables.

## Decisions

### D1: What a tablet is

Width and height of the window are both at least 600 dp. That is Android's own `sw600dp` rule, applied to the window, so split screen, Stage Manager and iPad need no rule of their own. A phone in landscape is 800 to 930 dp wide and about 410 high. A side bar of five items, a logo and a button does not fit that height.

*Alternative:* the Material window size classes. They come with a new library (`material3.adaptive`) and end in the same two comparisons.

### D2: The side bar stands beside the navigation host

The bar must not move while a page opens, so it is no part of a page: `AppNavHost` puts it next to `NavDisplay`. `App.kt` and the tests' `TestNavHost` both call `AppNavHost`, so tests drive the real host.

The bar needs the selected section and the unread counts, also while the shell is not composed. A small `ShellState` holds both. The host creates it, once per session: it is keyed by whether `HomeRoute` is the root, so a sign-out and a new sign-in start on Beranda. A shell that is fading out keeps the state it started with. The section is saved with the host as it was saved with the shell. The ViewModel stays where it is, and the shell hands it over.

*Alternative:* the bar as a part of every page, held in place by a shared element. It needs the same state and adds a transition to keep still.

Limit: after a process restart straight into an open post, the shell's ViewModel does not exist yet, so the bar shows no badge until the page is closed.

### D3: The column is a scene decorator

A `SceneDecoratorStrategy` wraps every scene in the 600 dp column. No page knows about it, and a new page gets it by itself. Two pages use the whole width: the guest home, which draws its own side bar, and Pesan with two columns.

The decorator is always installed and asks for the window size inside its content, because `NavDisplay` does not recompute its scenes when only the list of decorators changes.

### D4: A fade instead of a slide

On a phone a page slides in from the right edge. On a tablet it would cross up to 1,200 dp in 250 ms, past a column that both pages share. The new page fades in over the old one in 200 ms, and fades out on the way back. The side bar and the lines stay still. Predictive back runs the same fade under the finger.

### D5: Leaving a page from the side bar

A tap on a section closes the pages above the shell and selects the section. With a page open, a tap on the selected section only closes the page: the feed comes back where it was, and does not also jump to the top.

While the composer, the post editor or the profile editor is open, the bar is dimmed and does not answer. On a phone these drafts end only with the page's own close button or with back; a slip on the bar must not end them. A reply under a post and a text in a conversation stay lighter: they already end without a question when the user goes back, and a tap on the bar ends them the same way.

### D6: Pesan in two columns

A `SceneStrategy` takes the `HomeRoute` entry with the thread directly above it, while Pesan is selected and the window is at least 840 dp wide (Material's limit for two panes). It shows the list at 400 dp and the thread in the rest. The thread keeps its own entry, so its ViewModel and realtime connection end when it is closed, as on a phone.

The scene has the same key as the shell's own scene, so opening a conversation or changing the section is no transition.

- Opening another conversation replaces the open one. Back closes it.
- The thread has no back button there, and its row is marked in the list.
- On a phone the list and the count are read again on the way back from a thread. Beside the list there is no way back, so the list is read again when the open conversation changes or closes, when the thread marked it as read (that follows every message from the partner), and when a message was sent. The thread counts the last two up (`ChatThreadViewModel.listChanges`), and the host passes the open conversation with that count down to the list as one value, `OpenConversation`.

## Risks

- `ShellState` moves the owner of the selected section, on phones too. The tests for kept sections, process death and back to Beranda stay unchanged and must pass.
- A page that measures the window instead of its own space would be too wide. None does: no page reads the window size.

## Standards conformance

- `docs/11` § 2.2: no data work in a composable; the counts stay in `AppShellViewModel`.
- `docs/11` § 2.8: colors, line and icon sizes from the existing tokens; the side bar reuses the items of the bottom bar.
- `docs/12`: one layer. There is no counterpart in the backend or the admin panel.
