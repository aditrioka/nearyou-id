## Context

`UserProfileUpdateService.update` sanitizes both fields, runs `ContentLengthGuard`, runs keyword moderation and writes. There is no check on who a name claims to be. Keyword moderation is not the place for one: its lists are hidden, its message says that the text contains a forbidden word, and its matching keeps a split word ("a d m i n") apart on purpose.

`reserved_usernames` is an exact-match table for handles, which are limited to lowercase letters, digits and underscore. It also holds every one- and two-character handle. A display name is free text in any script, so an exact lookup in that table would catch almost nothing and would reject the name "Al".

## Goals / Non-Goals

**Goals**
- A name that reads as the brand, our staff or the deleted-account label cannot be saved.
- Ordinary Indonesian names and words pass.
- The list can be changed in one place, in one line.
- The user learns why the save failed.

**Non-Goals**
- A verified badge, an admin editor for the list, or a migration.
- Renaming existing accounts. A profile that still imitates us is handled through reports, as today.
- Any change to the bio, to keyword moderation or to the failed-save limit.

## Decisions

### D1: The list is code, not a table

`ReservedDisplayNames` is one `object` with three short lists. The words change rarely and need a matching rule and tests next to them, so a pull request is the right way to change them. Rejected: reusing `reserved_usernames` (see Context), and Remote Config (a hidden list helps only when the reason is hidden, and here the app states it).

### D2: Three groups, because one rule gives wrong answers

| Group | Rejected when | Why |
|---|---|---|
| Brand | it appears anywhere, also glued to other letters, or spelled with gaps as whole words | No Indonesian word contains "nearyou". The gap form needs word edges, or "Linear Youth" would match. |
| Staff words and the placeholder | it is a whole word of the name | "Administrasi", "Adminto" and "Stafford" contain such a word and are fine. |
| General words ("official", "support", "akun resmi", …) | the whole name consists of reserved words | "Toko Kue Official" claims to be a shop. "Official" alone claims to be us. |

"Resmi" and "Tim" alone are not in the list: both are given names. Only fixed phrases such as "akun resmi" and "tim support" are.

### D3: One pass per name, with look-alikes per letter

The name is first brought into `KeywordMatcher.normalizeForMatch` form (invisible characters removed, NFKC, lowercase). Then it loses its combining marks (NFD), and enclosed letters (U+1F150, U+1F170), which NFKC leaves as symbols, become a-z. After that the name is read once, character by character. For every list word the code keeps which of its letters can just have been read. A letter accepts itself and its look-alikes and may repeat, and any character that is neither a letter nor a digit may stand between two letters.

The name check runs in one pass with bounded time, and the length guard runs before it, so its input is always short. A test pins the time. Rejected: one regular expression per word, because its time is not bounded.

Rejected: mapping the name's characters to letters first and then comparing words. A character can stand for two letters (`1` for i or l) or be plain punctuation ("Admin!"), so a fixed mapping needs several passes. Rejected: ICU's confusables (`SpoofChecker`), which is a large new dependency for a short list.

A word's right edge is "no letter follows, also not after digits": "Admin123" is the staff word with a number, while a longer word written with digits inside is not. Only Latin, Greek and Cyrillic letters make a word longer. A letter of another script next to a Latin word is decoration, as in many nicknames.

### D4: Keeping your own name is always allowed

When a name matches, the service reads the caller's stored name and skips the check if the two are equal. The read runs only on a match, so an ordinary save costs nothing extra. It is an own-row read of raw `users` (`@AllowMissingBlockJoin`, the precedent of the other own-row reads), so it works for every caller. A database fault in this read hands the failed-save slot back, like a fault in the write.

### D5: A service result, not an exception

`Result.NameReserved` sits next to `RateLimited` and `AccountGone`, and the route answers with `400 display_name_reserved` in the shared error envelope. The code belongs to this route only, so it needs no `StatusPages` entry. The check runs before moderation because it needs no I/O in the common case. The failed-save slot stays spent.

### D6: App message and older apps

The seam maps `400` with the new code to `ProfileEditOutcome.NameReserved`, which the screen shows in the existing inline error slot. The name field gets the error state too, since the problem is in that field. The message names the reason: the list is not a secret, and a user with an honest name needs to know what to change.

An older app maps any unknown `400` code to `Invalid`. It shows "Nama tampilan atau bio tidak valid. Periksa panjangnya, lalu coba lagi." and keeps the typed text. That is the wrong hint but not a broken state, and there is no released app yet.

### D7: Signup takes no name and its words never form a reserved one

`SignupRequest` carries no name and the provider token's name claim is not read. `UsernameGenerator` stores the generated username as the display name. Its `displayNameOverride` input has no caller and is removed. A test runs the check over every adjective, noun and modifier combination, so a later change to either list fails the build instead of reaching a user. The random hexadecimal suffix of the last-resort username is not covered; a match there has no effect, because signup does not call the check and a stored name is exempt. Signup can never fail because of the check.

### Standards conformance

- Layers (`docs/12`): backend and mobile ship together. Admin has no surface for this capability.
- Patterns (`docs/11`): route → service → repository with the bounded JDBC dispatcher (§ 3.1, § 3.2), the shared error envelope (§ 3.3), one `StateFlow` UI state and a sealed outcome (§ 2.2, § 2.6). No new pattern.
- Visual reference: mockup frame 8. It shows no error state, so the message uses the slot that the other save errors already use.

## Risks / Trade-offs

- **A shop or a group admin cannot use "Admin Toko Berkah".** Accepted by default, because such a name in a chat request can pass for our staff. Moving a word to the third group is a one-line change.
- **The look-alike table is small.** It covers common look-alikes; reports and account actions handle the rest, as they do today.
- **Names that exist already stay.** There are only test accounts before launch.
