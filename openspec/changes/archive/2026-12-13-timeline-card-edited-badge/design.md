## Context

- `post_edits` (V22) is the append-only edit history: one row per edit, holding the BEFORE-edit snapshot.
  - It has two indexes with `post_id` leading: `post_edits_temporal_idx (post_id, edited_at)` UNIQUE and `post_edits_post_id_idx (post_id, edited_at DESC)`.
  - `posts` has no edited column. The V22 header says the edit lands on `posts.content` / `updated_at`, and the `single-post-read` spec forbids `updated_at` as the edited signal (it is not reliable).
- `single-post-read` already derives `editedAt` as `MAX(post_edits.edited_at)` via a `LEFT JOIN LATERAL` keyed on the resolved post id. Post detail renders "Diedit {sentence age}" from it.
- The timeline queries (docs/05 § Timeline Implementation) are the hot read path. Nearby and Global merge a visible arm and an own-content self arm (each `LIMIT 31`) and then apply the final `ORDER BY … LIMIT 31`. Following is a single arm. The profile lists reuse the Global element (`GlobalPostDto`) and the shared card.
- Issue #440 (chat "edited since shared" banner, closed) reads the same "is edited" source. Nothing in this change touches chat embeds.

## Goals / Non-Goals

**Goals**
- Every feed card for an edited post shows "Diedit {relative time}", the same label as post detail.
- One definition of "edited" for every read path that renders a post card or the post detail.
- No measurable cost on the hot timeline path, and a test that proves the lookup is index-served.

**Non-Goals**
- No denormalized `posts.edited_at` column, trigger or backfill (D1).
- No tap target on the card label. History stays a post-detail affordance.
- Search results and chat embeds are unchanged (D5).

## Decisions

### D1: Per-row index probe, not a denormalized column

Two options:
- **A. A `MAX(edited_at)` subquery per row** over the existing index.
- **B. A new `posts.edited_at` column**, stamped in the edit transaction, plus a backfill migration.

B would put a nullable column on `posts`. It would need a V46 migration, a backfill from `post_edits`, and a second write in `PostEditService`'s transaction, and it would change the `posts` row width. The `visible_posts` view selects `*`, so it would also have to be recreated (the frozen `SELECT *` view trap). That is a lot of migration and invariant surface for a value the index already answers.

A is a single index probe per row. The planner rewrites `MAX(edited_at) WHERE post_id = $1` into `LIMIT 1` over an ordered index path on `(post_id, edited_at)`. The page is bounded: at most 31 output rows, and at most 62 merged candidates on the two-arm queries. PostgreSQL may also postpone an expensive target-list subplan past the final Sort + LIMIT. The cost is the same order as the reply counter already on every row. **Chosen: A.**

The planner has the choice of two `post_id`-leading indexes. Both serve the probe, so the test accepts either (D4).

### D2: One shared SQL fragment, used by every card read path and post detail

`infra/supabase/.../PostsTimelineRepository.kt` declares:

```kotlin
const val POST_EDITED_AT_SQL: String = "(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)"
```

Each query projects `$POST_EDITED_AT_SQL AS edited_at`:
- Nearby, Following and Global: on the outer select, so it is keyed on the merged, resolved row `p`.
- The three profile list queries: own, author and liked.
- `JdbcSinglePostRepository`: its private `LEFT JOIN LATERAL (SELECT MAX(pe.edited_at) …) e` is replaced by the same fragment.

The scalar form fits every query shape. It also lives inside each query's own string literal, so the `BlockExclusionJoinRule` literal co-location is undisturbed. `post_edits` is matched by neither lint rule (`\bFROM\s+posts\b` is word-bounded).

The fragment is keyed on the row the visibility arms already resolved. So an invisible or blocked post never reaches it, and it leaks no edit-existence signal. That is the same reasoning `single-post-read` documents.

### D3: Wire shape: optional bare camelCase `editedAt`

`NearbyPostDto`, `FollowingPostDto` and `GlobalPostDto` each gain `val editedAt: String? = null`. It is bare camelCase, matching the shipped mixed-case convention in `TimelineRoutes.kt` (`createdAt` / `imageUrl` are bare, only `city_name` / `liked_by_viewer` / `reply_count` are snake) and the `single-post-read` `editedAt` key. The value is `Instant.toString()`, the same ISO-8601 form as `createdAt`.

A null value is omitted by the app-wide `explicitNulls = false`. So an unedited post's JSON is byte-identical to today's, and the field is purely additive. `TimelineRow.editedAt: Instant? = null` keeps every existing constructor valid.

The profile lists map through the shared `TimelineRow.toGlobalPostDto`, so they carry the field once the profile repository projects it.

### D4: EXPLAIN test plans the fragment alone

Per the repo pattern (PR #599 / #631), the test does not EXPLAIN a timeline query: a joined EXPLAIN under index toggles is plan-unstable. Instead it plans the shared fragment against a single synthetic outer row:

```sql
EXPLAIN SELECT ${POST_EDITED_AT_SQL} FROM (SELECT ?::uuid AS id) p
```

It runs inside a rolled-back transaction with `SET LOCAL enable_seqscan = off`. The assertions:
- the plan names one of the two `post_id`-leading `post_edits` indexes;
- it has no `Seq Scan on post_edits`.

Accepting either index is deliberate. Both are valid probes, and on a near-empty table they tie, which flips the pick between local and CI (#631). The property under test is "index-served, never a per-row seq scan", not which of two equivalent indexes wins. A drift that broke index use (for example, wrapping `pe.post_id` in a function) leaves only the disabled seq scan, and the test fails.

### D5: Read-path enumeration (docs/12 § 2.3)

Read paths that return a post to a client:

| Read path | Renders | `editedAt` |
|---|---|---|
| Nearby / Following / Global | shared `PostCard` | **added** |
| Profile own / author / liked lists | shared `PostCard` (via the Global model) | **added** |
| `single-post-read` (post detail, reply parent) | detail header label | already present; now via the shared fragment |
| `premium-search` results | `SearchResultCard` snippet (identity + content + time only; no city, image, like or reply state) | not added: the snippet carries none of the card's post-state fields, and tapping a hit opens post detail, which shows the label |
| Chat embedded posts | immutable snapshot card; its own "Diedit sejak dibagikan" banner logic (#440) | unchanged: a different signal (edited since shared) |
| Notifications | notification row text, no post card | not applicable |

Admin has no user-feed card. The per-post edit history is already in `admin-post-edit-history`.

### D6: Card placement and style mirror post detail

`dev/mockups/nearyou-screens-mockup.html` has no frame with a card-level edited marker. The binding reference is therefore the post-detail label (`PostDetailHeader`), and the card mirrors it:
- **Order:** post detail goes content → image → "Diposting dari {city}, {age}" → "Diedit {age}". The card goes content → image → location meta row → **"Diedit {age}"** → action row.
- **Style:** `bodySmall`, `colorScheme.primary`, with the post-detail sentence age (`relativeAgeLabel(editedAt, form = SENTENCE)`, "Diedit 5 menit lalu"). docs/03 pins the "Diedit [relative time]" copy for an edited post, and the sentence form for a time inside a sentence.
- **Spacing:** top padding 4 dp below the meta row (the post-detail gap). When the meta row is omitted (no city and no distance), the label takes the meta row's 12 dp gap below the content instead.
- **Interaction:** not its own tap target. The whole-card tap opens post detail, where the same label opens "Riwayat edit". A second tap target inside the card would conflict with the whole-card `onOpen`.
- **Accessibility:** it is plain text inside the card's merged semantics, so TalkBack reads it with the card.
- **Ticking:** the label advances each minute through `relativeAgeLabel`'s shared ticker, like the identity line's age.

### D7: Mobile data flow

- `{Nearby,Following,Global}PostDto` (client) add `val editedAt: String? = null`.
- `{Nearby,Following,Global}TimelinePost` add `editedAt: String?`, and `toUi()` passes it through.
- The three `toCardModel()` mappers set `PostCardModel.editedAt`.
- The profile tabs reuse `GlobalPostDto.toUi()` → `GlobalTimelinePost.toCardModel()`, so they need no extra code.
- `PostCardModel.editedAt: String? = null` keeps other constructors (tests, previews) valid.

A local edit followed by a return to the feed does not optimistically patch the card. The badge appears on the next feed load or refresh, the same as the content itself, which the feed also does not patch today.

## Risks / Trade-offs

- **Two equivalent indexes on `post_edits`.** This is a pre-existing redundancy: both have `post_id` leading. Dropping one is out of scope and would need a migration.
- **Per-row probe cost at scale.** The probe is bounded per page, and with no edit rows (most posts) it is a single empty index descent. If profiling ever shows it hot, D1-B (a denormalized column) remains available as a later, migration-backed change.
- **Label in `primary` without its own tap target.** This mirrors post detail for recognisability. The card itself is the tap target and lands on the screen where the label is interactive.
