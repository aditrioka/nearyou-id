## ADDED Requirements

### Requirement: The signup display name is the generated username

Signup SHALL store the generated username (at most its first 50 characters) as `users.display_name`. It SHALL NOT take a display name from the request body or from the provider's id token. Signup SHALL NOT run the reserved-display-name check (`profile-edit` § "Reserved display names are rejected"), so that check can never make a signup fail. No combination of the username generator's words SHALL match the reserved display names.

#### Scenario: A new account's display name equals its username

- **WHEN** a signup succeeds
- **THEN** the new row's `display_name` equals its `username`

#### Scenario: A name in the request or the token is ignored

- **GIVEN** a request body with an extra `"display_name": "Admin NearYou"` key
- **WHEN** the signup succeeds
- **THEN** the response is `201` AND the new row's `display_name` is the generated username

#### Scenario: No generated name is reserved

- **WHEN** the reserved-display-name check runs over every adjective, noun and modifier combination of the shipped word list, with and without a five-digit suffix
- **THEN** none of them is reserved
