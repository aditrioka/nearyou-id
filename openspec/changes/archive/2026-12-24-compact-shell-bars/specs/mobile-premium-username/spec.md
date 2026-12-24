## MODIFIED Requirements

### Requirement: UsernameCustomizationRoute is a parameterless serializable NavKey pushed onto the root back stack

The change SHALL introduce a `UsernameCustomizationRoute` `NavKey` (in `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/routing/NavKeys.kt`) that is a parameterless `@Serializable data object` — the user identity lives in the persisted token, never in the serialized back stack (the `SettingsRoute` precedent). It SHALL be registered in the `navSavedStateConfiguration` polymorphic `SerializersModule` (so the back stack is saveable on Kotlin/Native, where Nav3 reflection-based serialization is unavailable, per `mobile-app-scaffold` "Back stack uses serializable NavKey routes"). `UsernameCustomizationRoute` SHALL be reached by appending it onto the **root** back stack (above `HomeRoute`, overlaying the section `NavigationBar`) — the `SettingsRoute` / `PostDetailRoute` root-stack-push precedent — and SHALL NOT use a per-tab `NavDisplay` back stack.

#### Scenario: UsernameCustomizationRoute is registered and survives a serialized back-stack round-trip
- **GIVEN** a `UsernameCustomizationRoute` instance encoded + decoded via the `navSavedStateConfiguration` polymorphic serializer (the iOS-safe saved-state path)
- **THEN** decoding succeeds and yields a `UsernameCustomizationRoute` AND `UsernameCustomizationRoute` appears in the polymorphic `SerializersModule` registration alongside the other `NavKey` routes

#### Scenario: UsernameCustomizationRoute carries no payload
- **WHEN** inspecting the `UsernameCustomizationRoute` declaration in `NavKeys.kt`
- **THEN** it is a parameterless `data object` (no username/identity properties) — the current handle is fetched by the screen's ViewModel, not carried on the route
