## Context

`ReferralScreen` shows the invite code, a full-width "Salin kode" button and the progress toward the reward (mockup frame 20). The app has no share seam: nothing in `mobile/` uses `ACTION_SEND` or `UIActivityViewController`.

What a friend can do with the code today: type it into the optional "Kode undangan" field on the age gate while signing up. That is shipped on both platforms.

What the reward really does today (`docs/01` § Referral System, `ReferralService`, `ReferralActivityCheckWorker`): the friend gets one week of Premium only if the inviter's account is older than 30 days, the inviter has not passed 3 new referrals this week, the two do not share a device, and the friend is active within 14 days (3 login days, 2 posts, 5 sessions). When a condition fails at sign-up, nothing is recorded and nobody is told.

## Goals / Non-Goals

**Goals:**
- One tap on "Bagikan" opens the phone's share menu with a text that contains the code.
- The text is true for every sender and every receiver.
- The share menu opens on an iPad without a crash.

**Non-Goals:**
- A link, a deep link that fills in the code, or a store page.
- Knowing whether the user really sent something. The app does not ask the share menu for a result and does not track the tap.
- Moving "Salin kode" to the new seam. The clipboard stays on `LocalClipboardManager`.

## Layers (docs/12)

| Layer | This change |
|---|---|
| Backend | None. The code comes from the shipped `GET /api/v1/user/referral`. |
| Wire | None. |
| Mobile | The button, the text and the sharer, on Android and iOS. |
| Admin | None. Sharing leaves no server-side trace. |

## Decisions

### D1 — `TextSharer` is an interface bound per platform

```kotlin
interface TextSharer {
    fun share(text: String)
}
```

It lives in `id.nearyou.app.share`, with `AndroidTextSharer` in `androidMain` and `IosTextSharer` in `iosMain`, both bound in `platformModule` (`docs/11` § 2.5). Issue #434 also suggests `expect fun shareText`. An interface is the repo's rule for platform services, and it lets a test pass a fake. The function returns nothing: no caller needs to know what the user picked.

The screen resolves it with `koinInject` and calls it in the button's `onClick`, as it calls the clipboard for "Salin kode". No ViewModel state changes, because opening the share menu is neither a data write nor screen state.

### D2 — How each platform opens the menu

**Android.** `Intent(ACTION_SEND)`, type `text/plain`, `EXTRA_TEXT`, wrapped in `Intent.createChooser(…, null)` and started from the foreground Activity in the existing `CurrentActivityHolder`. Starting from the Activity keeps the menu in the app's own task, so Back returns to the referral screen. The holder is empty only while the app is paused, and then there is no tap to handle. The chooser also handles a phone with no app that accepts text: it shows its own message, so no `ActivityNotFoundException` can reach us.

**iOS.** `UIActivityViewController` with the text, presented from the top view controller. On an iPad it is shown as a popover, and UIKit throws if the popover has no anchor. So the sharer sets `sourceView` to the presenting view and allows no arrow. `sourceRect` stays unset: since iOS 13.2 the popover then follows the source view, also after a rotation or in Split View (`UIPopoverPresentationController.h`; our minimum is iOS 16). Where exactly the menu lands is seen on an iPad only. Anchoring to the button itself would need its window position from Compose, which buys nothing here.

`GoogleSignInClient` and `IosImagePicker` each hold an identical private `topViewController()`. It becomes one `internal` function in `iosMain`, used by all three. The copy in `:infra:admob` stays: it is another module, and it differs.

### D3 — The shared text promises no reward

`referral_share_message` = "Yuk, gabung di NearYouID! Masukkan kode undanganku saat mendaftar: %1$s"

- "Saat mendaftar" is the only moment the code can be used, and the age gate is the screen that asks for it.
- No reward. A message can go to a group, and only 3 new referrals a week count for one inviter. The fourth friend would have been promised a week of Premium that never comes, with no explanation. The same happens to every friend of an inviter whose account is younger than 30 days. The in-app explainer above the button already tells the inviter about the reward.
- No link. There is no public store page or website to open. A link can be added to this one string when there is.
- The code is last, with no full stop after it, so a long press or a double tap selects only the code.

Alternative for the operator: append "Kalau kamu aktif, kamu bisa dapat 1 minggu Premium." It is softer, but it still fails for the cases above.

### D4 — Two buttons side by side, "Bagikan" filled

"Salin kode" becomes an `OutlinedButton` and "Bagikan" is the filled `Button`, equal widths, with "Bagikan" on the right. Two filled buttons next to each other would have equal weight, and sharing is what the screen is for: its explainer starts with "Bagikan kode undanganmu". The row is a `FlowRow` (the component `ProfileHeader` uses for its actions) with equally weighted buttons, so they go on separate lines when large text no longer fits instead of breaking a word. `FlowRow` wraps on a weighted child's minimum width, its longest word, and then splits the row in equal halves, so without help "Bagikan" broke at 320 dp and 1.8x text; `width(IntrinsicSize.Max)` on each button makes it wrap on the whole label. Between the two, on a narrow phone, "Salin kode" can take two lines beside a one-line "Bagikan"; the device check looks at that size and at the largest one.

Alternative: two full-width buttons, one under the other. It avoids the uneven middle size but pushes the progress down and is not what was asked ("next to").

The buttons exist only in the loaded state, so while the code is loading or failed there is nothing to tap.

## Standards conformance

- Platform code: interface in `commonMain`, one implementation per platform, bound in Koin (`docs/11` § 2.5).
- State: unchanged. `ReferralViewModel` keeps its single `StateFlow` (`docs/11` § 2.2).
- UI: M3 components, theme tokens, copy from `:shared:resources`, mockup frame 20 updated in the same PR (`docs/11` § 2.8).
- No new library, no Pattern Registry entry, no deviation.
- `docs/11` § 5 skips the iOS simulator for each change during the staging push. This change runs one anyway, because its task asks for it: the iOS half is new platform UI that no unit test can show.

## Risks / Trade-offs

- [The iPad popover is the one path an iPhone cannot show: there `UIActivityViewController` has no popover controller] → a unit test checks the anchoring function, a source pin checks that `IosTextSharer` calls it before presenting, and an iPad simulator run is asked for. Without that run the PR says so.
- [A fast double tap could open two share menus: on Android the app is paused only after the first one starts, on iOS the second tap would present from the first menu] → accepted. They close one by one, and nothing is sent without a choice in the menu. The device check tries it on both.
- [Some apps ignore or rewrite shared text] → accepted; "Salin kode" stays for that.
