## Context

`PaywallScreen` in the Content state has two parts (`ScrollWithFooter`): hero, benefits, plans and "Pulihkan pembelian" scroll; the messages, "Aktifkan Premium", the renewal sentence and the disclosure stay in view at the bottom. The sign-up page and Pengaturan already link to both legal pages with `TERMS_URL`, `PRIVACY_POLICY_URL`, `legal_terms` and `legal_privacy_policy`.

Patterns used (`docs/11` Pattern Registry): `ScrollWithFooter`, Compose resources for copy, `LocalUriHandler` for external links. No deviation.

## Goals / Non-Goals

**Goals:** both texts can be opened from the page that sells the subscription.

**Non-Goals:** a new acceptance. The account was made by accepting both (`signup-terms-acceptance`), and the terms already cover Premium. The links inform; no sentence says that buying accepts anything.

## Decisions

**D1. Below "Pulihkan pembelian", not in the fixed part.** What a store requires at the button (price, period, renewal, where to cancel) stands there already and is kept short on purpose. Two more targets of 48 dp would take that height from the plans on every phone, and at 200% text twice that. *Alternative:* links inside the small print at the bottom, as on the sign-up page: they would be 18 dp high, close together, right above the system's gesture area. On the sign-up page they are part of a sentence that says what the button does; here there is no such sentence.

**D2. Two text buttons next to each other, 48 dp high.** With large text the second moves below the first. They are underlined and `primary` like the links on the sign-up page, and smaller and lighter than "Pulihkan pembelian", which is an action on this page.

**D3. Shown whenever a plan can be bought, also while a payment is pending or running.** Reading them changes nothing. The states with nothing to buy (loading, failed, not on sale, restored) have no links; Pengaturan has them.

**D4. One guard for "no app can open this".** On Android `UriHandler.openUri` throws then and would close the app. `SettingsScreen` catches it in a local function; the Premium page is the second caller, so the function moves to `UriHandler.openOrIgnore` and both use it.

**D5. `ScrollWithFooter` measures its content instead of asking for its intrinsic height.** Where the whole page scrolls (landscape, very large text), the component gave the content its intrinsic height. A `FlowRow` counts its rows there by the widest word and then draws more of them, so on a 360 dp phone at 200% text the content was 165 dp too short and the footer covered its end: the links, and before this change "Pulihkan pembelian". A drag on the content still reached them, a drag on the footer did not. The content is now measured without a limit, which also covers the age check, the other user of the component. *Alternative:* a fixed intrinsic width on each link: repairs the links and leaves the plan rows wrong.

## Risks / Trade-offs

- [On a small phone the links are below the first screenful] → the page scrolls and a line above the fixed part shows it; Apple asks for the links in the app and not for a place on the page.
- [The pages go offline or move] → the addresses are constants shared by three places; the sign-up has the same dependency.
