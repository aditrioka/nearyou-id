## MODIFIED Requirements

### Requirement: Timeline native-ad placement every N posts

When ads are enabled for the viewer, native ads SHALL be interleaved into the Nearby, Following, and Global feeds once every `timeline_frequency` posts (the `ads-config` value, 5–7 per docs/01 § Placement), rendered through the canonical `PostFeedList<T>` / `ui/components` list seam (docs/11 §2.1) as a sealed feed item with a stable `key` + `contentType` (docs/11 §2.4). The native ad SHALL look like a post row (`mobile-post-card`): no outline, the same paddings, column, line below and background. In place of the avatar it shows the ad's icon as a 40 dp rounded square (nothing when the ad has none), then the headline in bold and, on the same line, a localized sponsored label from `:shared:resources` in `primary` (no hardcoded UI string), the text and the call to action as an outlined pill. A long headline SHALL give way to the label. A screen reader SHALL reach the ad's texts and its call to action. Post-fetch behavior of the feeds SHALL be unchanged.

#### Scenario: Ad slot appears every `timeline_frequency` posts

- **WHEN** a Free viewer with ads enabled scrolls a feed longer than `timeline_frequency` posts
- **THEN** a native-ad slot is rendered after every `timeline_frequency` posts, each showing the localized "Bersponsor" label

#### Scenario: Feed shorter than the frequency shows no ad

- **WHEN** a feed contains fewer than `timeline_frequency` posts
- **THEN** no native-ad slot is rendered

#### Scenario: Ads are placed without changing post fetching

- **WHEN** ad slots are interleaved into a feed
- **THEN** the post list contents and ordering from the timeline endpoint are unchanged — ads are an overlay

#### Scenario: A long headline keeps the label

- **WHEN** a native ad with a headline longer than the line is rendered
- **THEN** the "Bersponsor" label is shown in full

#### Scenario: A screen reader reads the ad

- **WHEN** a screen reader moves through a feed with a native ad
- **THEN** it reads the headline, the "Bersponsor" label, the text and the call to action, the last one as a button
