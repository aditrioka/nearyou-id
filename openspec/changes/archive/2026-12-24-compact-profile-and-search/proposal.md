## Why

The feeds, the bars and the rows of people have their compact look since `compact-shell-bars` and `flat-post-rows`. Profile, the profile editor, the follow lists and search still have the old one: a "Profil" title above the profile's own name, a header that takes 480 dp before the first post, a "Koneksi" title that names no one, outlined cards for search results, and list states that hang at the top. The operator approved a mockup for each of these screens.

## What Changes

- **Own profile:** no title and no bar above the header. Avatar 68 dp, "Edit Profil" as a small outlined button and the settings gear beside it, the counts as one line of text in the order Postingan, Mengikuti, Pengikut. A bar with the name appears once the name has been scrolled away, so the name is never on the screen twice.
- **Another user's profile:** the 48 dp bar has only a back arrow and the kebab (Blokir / Laporkan), and the name after scrolling. "Kirim pesan" becomes a round icon button beside the follow button.
- **Premium** on a profile is the star that the post rows use. The word "Premium" beside it goes; screen readers still hear "Akun Premium".
- **Profile lists:** tabs with the look of the feed tabs. Empty, private and failed lists get an icon and are centered in the space below the header.
- **Edit Profil:** the 48 dp bar, a small "Simpan" button and flat fields with their counter beside the label.
- **Follow lists:** the bar names the owner of the lists instead of "Koneksi". States come from the shared kit, centered.
- **"Ikuti"** is filled in the brand color everywhere the shared follow button is used (follow lists, profile, post detail) and is 36 dp high instead of 34.
- **Cari:** the search field is the top bar. Results are flat rows like the posts in the feeds. Every state comes from the shared kit, centered. Search stays Premium only.
- **Copy:** the empty search result says that no **post** was found ("Tidak ada postingan untuk '{query}'. Coba kata kunci lain."), because a matching user can stand right above it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-profile`: header layout, bars, actions and large-text rules.
- `mobile-profile-post-tabs`: tab look, icons and centering of the list states.
- `profile-edit`: bar, flat fields and counters.
- `mobile-follow-lists`: title, states, look and height of the follow button.
- `mobile-search`: field as the bar, flat rows, states from the kit, empty copy.
- `mobile-design-system`: search and the follow lists leave the deferred part of "List states share one centered look"; one pill button for small actions.
- `mobile-post-detail`: only the look of the shared follow button.

## Impact

- **Code:** `screens/profile/**`, `screens/profileedit/**`, `screens/followlist/**`, `screens/search/**`. Shared: new `ui/components/PillButton.kt` and `TextTabRow.kt`, `FollowToggle` drawn with it, and optional parameters on `PostFeedList` (list state, arrangement) and `LetterAvatar` (size of the initials).
- **Strings:** `follow_list_title` and `profile_premium_badge` are removed, `search_empty_results` is reworded.
- **Docs:** `docs/02` § Profile screen, `docs/03` § Profile Tabs and § Search UX, the mockup board frames of these screens.
- **No** backend, database, admin, route or dependency change. Everything the new layout shows is already in the responses the app reads.
- **Parallel work:** `SearchField` as a pill and its `PillTextField` come from `flat-chat-and-notifications`, which needs the same field. This change only places it.
- **Not included:** columns on tablets and the final check on an iPhone. They follow for all screens together after the redesign.
