## ADDED Requirements

### Requirement: A sideways swipe on a section opens nothing

A sideways drag on the content of a section SHALL NOT count as a tap on the item under the finger, on Android and on iOS. Taps, vertical scrolling, pull-to-refresh and the swipe between the feed tabs SHALL keep working.

#### Scenario: A swipe on a notification row does not open it

- **GIVEN** Notifikasi with a row that opens a post
- **WHEN** the user drags sideways on that row and lifts the finger inside it
- **THEN** nothing opens AND the row stays unread

#### Scenario: A tap still opens the row

- **WHEN** the user taps the same row
- **THEN** its target opens

#### Scenario: The feed tabs still swipe

- **WHEN** the user swipes sideways on the Sekitar feed
- **THEN** the next feed tab is shown
