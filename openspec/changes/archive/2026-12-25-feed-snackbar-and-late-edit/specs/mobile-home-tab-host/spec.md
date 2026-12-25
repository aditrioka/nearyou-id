## ADDED Requirements

### Requirement: A feed's snackbar stands above the composer button

On every Beranda feed where the composer button is shown, a snackbar SHALL stand wholly above that button, at every font size. The host that draws the button SHALL say how much room it takes, in one place for the three feeds. Where the button is not shown (the tablet window), the snackbar SHALL keep its place at the bottom of the feed.

#### Scenario: The message is not covered

- **WHEN** a card action on the Sekitar, Mengikuti or Global feed shows a snackbar, at font scale 1.0, 1.3 or 2.0
- **THEN** the lower edge of the message is above the upper edge of the composer button

#### Scenario: Without the button nothing moves

- **WHEN** a feed is shown in a tablet window and a card action shows a snackbar
- **THEN** the snackbar stands at the bottom of the feed
