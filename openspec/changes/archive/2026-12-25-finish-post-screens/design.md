## Context

The composer and the editor share their parts in `PostWriting.kt`. Post detail reads the post again on every resume (`GET /api/v1/posts/{post_id}`), and since `feed-like-count` that answer carries the like count and the like state.

## Goals / Non-Goals

**Goals:** close the four gaps with the parts that are already there.

**Non-Goals:** telling the viewer about a post that fails after the composer has closed; keeping a draft; the other view models of #577; removing the `/likes/count` endpoint, which older app versions still call.

## Decisions

### D1: One shared function gives both writing screens the focus

The composer's block (name the screen for screen readers, then focus the field once) moves into `PostWriting.kt`, and the editor calls it too. The field now keeps the cursor position itself. A field that gets plain text puts the cursor in front of a prefilled text, and the viewer would type at the wrong end.

With a screen reader on, the cursor waits one second. TalkBack on the emulator showed why: a cursor that arrives before Android has told it the name of the screen sends it to the last text of the page ("41/280"), and a keyboard that opens too early swallows the name. The composer had the second fault already. Everyone else gets the keyboard at once, as before.

### D2: `NonCancellable` around the submit, and a callback for the late success

The rule of docs/11 § 2.2 for writes, as in the editor. The submit also reads the position of the phone; it stays inside, because the text is lost just the same when that part is cut off. The position read has its own time limit, and the HTTP client has one too.

An outcome in the UI state reaches nobody once the composer starts to close: Navigation 3 stops the screen's state reads at once, 220 ms before the ViewModel is cleared. So the view model itself tells about every success, through `onPosted`, and the entry provider raises the signal there and nowhere else. The signal lives in the provider, not in the composer's entry, so it is still there. `onPostCreated` only closes the composer.

`onPosted` is a property that the screen sets again with every composition. An argument of `onSubmit` would keep the callback of a screen that a rotation has replaced. One gap stays: submit, close, rotate, and only then the answer. The post is sent, and the feed shows it with the next reload.

*Alternative:* a singleton that sends posts in the background. The spec forbids an event bus for this signal, and nothing else needs one.

The image upload stays cancellable. A finished upload without a post would only leave an image that nobody sees.

### D3: The city is filled in only when the read brings one

The city of a post does not change, so the read normally brings what is already shown. An empty answer keeps the known city.

### D4: The separate count request goes away

It answered without a like state, so the screen needed two rules to keep it from undoing a tap. The freshness read carries both together, runs at the same moment, and is needed anyway. When that read fails, the number of the card stays; without one, no number is shown.

## Risks / Trade-offs

- A post opened from a chat card shows its like count a little later when only the freshness read is slow. Both requests started together before, so in practice nothing changes.
- When a post fails after the composer has closed, nobody tells the viewer. The editor does the same.
