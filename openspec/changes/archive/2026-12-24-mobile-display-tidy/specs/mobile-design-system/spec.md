## ADDED Requirements

### Requirement: The posts loading text is shown only where posts load

`stringResource(Res.string.timeline_loading)` ("Sedang memuat postingan…") SHALL be used only by surfaces that load a list of posts: the Nearby, Following, Global and guest feeds, the posts on a profile, and the search results. Every other surface that shows a loading text SHALL use a text for its own content or the neutral `stringResource(Res.string.loading)` ("Sedang memuat…").

#### Scenario: Surfaces that load no posts show the neutral text

- **WHEN** a chat thread, the replies of a post, the blocked users, the edit history, the username page or the appeal page is loading
- **THEN** the loading text is `stringResource(Res.string.loading)`

#### Scenario: A new use outside the posts lists fails a test

- **WHEN** the source-scan test reads the `commonMain` sources
- **THEN** only the posts surfaces named above reference `timeline_loading`
