package id.nearyou.app.location

/**
 * Thrown by a real `LocationProvider` actual when permission is granted but no device coordinate can
 * be acquired (GPS off / timeout / null fix, or iOS delivered one that is too old). The
 * `LocationProvider.current(): LatLng` signature is non-nullable and unchanged (per the
 * `mobile-nearby-timeline` delta), so "no fix" is signalled by an exception rather than a sentinel
 * coordinate (a fake coordinate would silently mislocate the user).
 *
 * Never shown as a network failure (`nearby-missing-position`): Nearby falls back to
 * `LocationProvider.lastKnown()` and otherwise shows `PositionUnavailable`; the composer shows its own
 * `PositionUnavailable` and never uses the older position. The message MUST NOT carry the coordinate
 * (not even a refused one).
 */
class LocationUnavailableException(
    message: String = "No location fix available",
) : Exception(message)
