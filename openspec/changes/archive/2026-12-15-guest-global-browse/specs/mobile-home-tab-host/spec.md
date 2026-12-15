## MODIFIED Requirements

### Requirement: The authenticated default tab is Nearby

When the shell is first composed for an authenticated session, the selected **section** SHALL default to **Home**, and within the Home section the selected **feed tab** SHALL default to **Nearby** (preserving the pre-restructure landing). Both the selected-section value and the selected-feed-tab value SHALL be held in `rememberSaveable` so they survive configuration change and process death. (The `docs/03-UX-Design.md` "Default tab: Global" describes the guest home, `mobile-guest-browse`, NOT the authenticated home — the authenticated landing is Nearby.)

#### Scenario: First composition selects Home → Nearby

- **WHEN** the shell is composed fresh (no saved selected-section/feed-tab state)
- **THEN** the Home section is selected AND within it the Nearby feed tab is selected AND the body renders the Nearby feed surface (its list or loading skeleton — asserted via the Nearby feed list test tag / Nearby-only content, NOT the removed `timeline_nearby_title` header), NOT the Global or Following surface
