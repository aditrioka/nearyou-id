## MODIFIED Requirements

### Requirement: Floor at 5km, round-to-1km above

The module SHALL have one rounding rule, `DistanceRenderer.roundMeters(distanceMeters: Double): Double` in `commonMain`. It returns the distance the app shows, in meters:

- `5000.0` when `d < 5000.0`;
- `(d / 1000.0).roundToInt() * 1000.0` when `d >= 5000.0`, using Kotlin's `Double.roundToInt()` (banker's rounding is not required).

`render(d)` SHALL return `"<km>km"`, where `<km>` is `roundMeters(d)` in whole kilometres.

The rule SHALL NOT be written a second time. The backend applies `roundMeters` to the distance it sends (`nearby-timeline`), and the app calls `render` on the value it receives. Both functions SHALL accept an already rounded distance and leave it unchanged, so the text is the same whether the input was rounded before or not.

#### Scenario: Boundary
- **WHEN** `render(5000.0)` is called
- **THEN** the return value is exactly `"5km"`

#### Scenario: Documented matrix — 4.5km
- **WHEN** `render(4500.0)` is called
- **THEN** the return value is exactly `"5km"`

#### Scenario: Documented matrix — 7.4km
- **WHEN** `render(7400.0)` is called
- **THEN** the return value is exactly `"7km"`

#### Scenario: Documented matrix — 7.6km
- **WHEN** `render(7600.0)` is called
- **THEN** the return value is exactly `"8km"`

#### Scenario: Rounded distance in meters
- **WHEN** `roundMeters` is called with `0.0`, `4999.9`, `5000.0`, `7400.0`, `7500.0` and `7600.0`
- **THEN** it returns exactly `5000.0`, `5000.0`, `5000.0`, `7000.0`, `8000.0` and `8000.0`

#### Scenario: Rounding first does not change the text
- **WHEN** `d` takes values from 0 to 100 km in small steps, including the points where the rounding flips
- **THEN** `render(roundMeters(d))` equals `render(d)` AND `roundMeters(roundMeters(d))` equals `roundMeters(d)`
