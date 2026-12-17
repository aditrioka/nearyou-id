# mobile-faq Specification

## Purpose
The `mobile-faq` capability is the in-app "Pertanyaan umum" page (`FaqRoute`, `FaqScreen`): five static answers about a lost Google or Apple account, separate accounts per provider, who can read chats, released usernames, and the daily quotas. It opens from Pengaturan > Lainnya and from the sign-in screen, so a guest can read it before making an account. It calls no endpoint and stores nothing.
## Requirements
### Requirement: The app has a "Pertanyaan umum" page that works without a session

The app SHALL provide `FaqScreen` (`screens/faq/`), mapped from the `@Serializable` parameterless `FaqRoute` (registered in `AppNavSerialization.kt`). It is a pushed screen with its own `Scaffold`, a top bar titled "Pertanyaan umum", and a back control that returns to the screen it was opened from. Both the push and the pop SHALL act only while their own screen is on top, so a double tap can neither stack two pages nor remove the entry below. The page is static: it MUST NOT call any API or read the session.

It SHALL show these five entries in this order, each question as a semantic heading with its answer always visible:

| # | Question | Answer |
|---|---|---|
| 1 | "Apa yang terjadi kalau akun Google atau Apple hilang?" | The first onboarding disclosure (`mobile-onboarding` § "The username page shows the new username and the account disclosures") |
| 2 | "Apakah akun Google dan akun Apple bisa digabung?" | `account_separation_disclosure` |
| 3 | "Siapa yang bisa membaca chat?" | The third onboarding disclosure |
| 4 | "Apa yang terjadi dengan username lama?" | "Setelah kamu ganti username, username lama akan ditahan selama 30 hari agar tidak langsung dipakai orang lain. Ini untuk melindungi kamu dari impersonasi." (`docs/03-UX-Design.md` § 30-Day Release Hold Explanation) |
| 5 | "Kapan kuota harian reset?" | "Kuota harian reset setiap hari sekitar jam 00:00-01:00 WIB. Waktu tepat bisa berbeda sedikit per akun." (`docs/03-UX-Design.md`, daily quota copy) |

Answers 1 to 3 SHALL use the same string resources as onboarding, so the two surfaces cannot drift apart. The page SHALL scroll, and SHALL use `NearYouTheme` tokens in light and dark.

The page opens from the sign-in screen (`mobile-auth-signin` § "SignInScreen renders Google Sign-In entry point") and from Pengaturan (`mobile-settings` § "Backed rows are wired; deferred rows show a non-writing "Segera hadir" affordance and ship no dead control").

#### Scenario: All five entries are shown

- **WHEN** the page is opened and scrolled to the end
- **THEN** the five questions and answers are shown in order AND each question is a heading

#### Scenario: Opened without a session

- **GIVEN** no stored session AND the back stack `[GuestHomeRoute, SignInRoute, FaqRoute]`
- **WHEN** the page is shown and the user goes back
- **THEN** no request is sent AND the sign-in screen is shown

#### Scenario: Double tap on the back control

- **GIVEN** the back stack `[SignInRoute, FaqRoute]`
- **WHEN** the back control is activated twice in quick succession
- **THEN** the back stack is `[SignInRoute]`

#### Scenario: Opened from Pengaturan

- **GIVEN** the back stack `[HomeRoute, SettingsRoute, FaqRoute]`
- **WHEN** the user taps the back control
- **THEN** Pengaturan is shown

#### Scenario: The route survives serialization

- **WHEN** a back stack holding `FaqRoute` is serialized and restored
- **THEN** the restored stack equals the original

#### Scenario: Both themes

- **WHEN** the page is rendered in light and in dark
- **THEN** questions and answers take the theme's own text colours AND the source contains no colour literal

