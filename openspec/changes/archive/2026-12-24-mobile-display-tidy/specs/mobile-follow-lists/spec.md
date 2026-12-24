## ADDED Requirements

### Requirement: The follow toggle shows its whole label at every text size

The shared inline follow toggle (the member rows and the post-detail header) SHALL grow in height with the system text size, so that "Ikuti" and "Mengikuti" are never cut. At normal text size and below it SHALL keep its 34 dp height.

#### Scenario: The label is not cut at the largest text size

- **WHEN** the toggle is shown at the largest system text size
- **THEN** the height of the button is at least the height of its label

#### Scenario: Normal text size is unchanged

- **WHEN** the toggle is shown at font scale 1.0
- **THEN** the button is 34 dp tall
