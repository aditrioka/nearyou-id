## ADDED Requirements

### Requirement: The profile header stays readable at large text sizes

The three counts of the profile header (Postingan, Pengikut, Mengikuti) and their labels SHALL each stay on one line at every system text size. When a label does not fit its column, the three labels SHALL shrink together to one shared size, never below their size at normal text scale; the counts SHALL do the same among themselves. When the joined date does not fit next to the city, it SHALL move to the next line as a whole. At normal text size the header SHALL look as it did before this rule.

#### Scenario: Labels stay whole at 200% text on a narrow screen

- **WHEN** a profile is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** "Postingan", "Pengikut" and "Mengikuti" are each one line at one shared size AND none ends in an ellipsis

#### Scenario: The joined date moves down whole

- **WHEN** a profile with a city and a joined date is shown at font scale 2.0 on a screen 320 dp wide
- **THEN** the "Gabung …" text is one line, below the city

#### Scenario: Normal text size is unchanged

- **WHEN** the same profile is shown at font scale 1.0
- **THEN** the labels have their `labelMedium` size AND the city and the joined date share one line
