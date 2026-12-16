## ADDED Requirements

### Requirement: Following carries no private gate (deliberate)

Nearby and Global hide an effectively private author's posts from viewers who do not follow the author. The Following query MUST NOT carry that gate. Its `author_id IN (SELECT followee_id FROM follows WHERE follower_id = :viewer)` filter already returns only authors the viewer follows, and a follow is exactly what lifts the gate, so the clause could never remove a row.

#### Scenario: A private author appears in Following only while followed
- **GIVEN** an effectively private author A with a visible post
- **WHEN** V requests Following before following A, after following A, and after unfollowing A
- **THEN** A's post appears only in the second response
