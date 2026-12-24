## ADDED Requirements

### Requirement: Screens open and close with a short directional motion

`NavDisplay` SHALL use the app's own transitions instead of its 700 ms default:

- **Open** (a screen is pushed): the new screen slides in from the right edge over 250 ms. The screen below stays in place and is dimmed lightly.
- **Close** (a screen is popped): the top screen slides out to the right over 220 ms, and the dimming of the screen below goes away.
- **Predictive back**: the same movement as Close, driven by the finger; a cancelled gesture puts the screen back.
- **The whole stack changes** (`replaceAll`: sign-in, sign-out, an expired session): a fade of 200 ms, because this is no step to the side.

Where the system asks for less motion (Android "Remove animations", iOS "Reduce Motion"), the change SHALL be immediate. The transitions SHALL be defined once, in `screens/routing`, and no entry SHALL bring its own.

#### Scenario: Push and pop take their written time
- **GIVEN** the app's `NavDisplay` transitions over a test back stack and a test clock
- **WHEN** a screen is pushed
- **THEN** half way it stands between the right edge and its place while the old screen is still drawn at its own place AND after 250 ms only the new screen is composed
- **AND WHEN** it is popped **THEN** after 220 ms only the old screen is composed

#### Scenario: A new root fades
- **WHEN** the stack is replaced by another root
- **THEN** the new screen is never drawn at a sideways offset AND after 200 ms only it is composed
