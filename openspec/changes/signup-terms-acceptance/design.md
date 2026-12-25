## Context

An account comes into being in one place: `AgeGateScreen` → `AgeGateViewModel.onCreateAccountClick` → `POST /api/v1/auth/signup`. Guests can read Global and nothing else, so everything a person can write needs an account first. Sign in with Apple is deferred and will use the same page.

The terms page in #773 already says "Dengan membuat akun atau memakai NearYouID, kamu setuju dengan ketentuan ini", and that important changes are announced before they apply. The privacy page names the agreement (the terms) as the basis for running the service, not consent; what does need consent (analytics, personalised ads) has its own page and its own record, `users.analytics_consent`.

Patterns used (`docs/11` Pattern Registry): the existing `AgeGateViewModel` and its single `uiState` stay as they are, `ScrollWithFooter` for the footer, Compose resources for copy, `LocalUriHandler` for external links. No deviation.

## Goals / Non-Goals

**Goals:** nobody can write anything without having had the terms and the privacy policy in front of them and having accepted; both pages can be opened from the sign-up and from Pengaturan.

**Non-Goals:** the text of the pages and publishing them (#773), links on the Premium page (#769), asking again after the terms change.

## Decisions

**D1. A sentence above the button, no checkbox.** The policy asks for acceptance and does not say in which form. The sentence says what tapping does, stands next to the button and is read before it by a screen reader. A checkbox would add a second reason for the button to be disabled on a page people already find long, and says nothing the button does not. *Alternative:* a separate terms page before the age check: one more step, and someone under 18 would accept terms they cannot use.

**D2. Nothing extra is stored.** A `terms_accepted_at` column would always hold the same moment as `users.created_at`, because the two events are one tap and one transaction. A version sent by the app would be worse than none: the links open the live page, so an old app would report an old version while showing the new text. The version is therefore the page in force at `created_at`; the pages carry their effective date and `web/halaman` in git has the history. This holds because the change ships before production has its first account.
*When this stops being enough:* the day the terms change in a way that needs a new yes from existing accounts. That change adds the column, fills it from `created_at`, and adds the prompt. Nothing is lost by waiting.
*Alternative:* a required `terms_accepted: true` in the signup body. Every app that can reach production sends it always, so the server would learn nothing.

**D3. Existing accounts are not asked.** There are none in production. Staging accounts are test data, and asking them would mean building the prompt from D2 for nobody.

**D4. Message, sentence, button, in that order.** Today the outcome message stands directly above the button. The sentence takes that place and the message moves above it. The footer grows upwards, so a message moves neither the rows nor the sentence, and nothing comes between the sentence and the button it is about.

**D5. One sentence with inline links.** `age_gate_terms` has two placeholders, filled with `legal_terms` and `legal_privacy_policy`; the links are laid over those names (`LinkAnnotation.Url`). The same two names title the rows in Pengaturan, so the documents have one name everywhere. The links are underlined as well as `primary`, so colour is not the only sign. A device without a browser: `LinkAnnotation.Url` ignores the failure, so the sign-up goes on.

**D6. Two rows in Pengaturan.** One row cannot open two pages without a page or sheet in between. "Kebijakan Privasi" gets the shield icon that is already in the catalog.

## Risks / Trade-offs

- [The pages are not published: someone would accept a text they cannot open] → release blocker, listed in the PR's human-required tasks; #773 refuses to deploy while a field is empty. Staging has test accounts only, so merging first is safe. The Premium page keeps its rule of no link before publication: unlike the sign-up, nothing there depends on it yet.
- [Large text makes the footer higher] → `ScrollWithFooter` already lets the footer scroll along when less than 200 dp is left for the rows; covered at 200% text and in landscape.
- [#766 (tablet layout) edits the same mockup file and `strings.xml`] → different lines.
