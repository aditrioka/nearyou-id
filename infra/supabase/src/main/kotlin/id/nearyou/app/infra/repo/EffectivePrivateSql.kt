package id.nearyou.app.infra.repo

internal val SQL_ALIAS = Regex("^[a-z][a-z0-9_]*$")

/**
 * The canonical effective-private formula (`docs/05-Implementation.md` § Effective private), as a boolean SQL
 * expression over the `users`-shaped row aliased [alias]: a Premium (`premium_active` / `premium_billing_retry`)
 * opt-in, OR the 72 h privacy-flip grace window. Every private read gate interpolates this ONE fragment, so a gate
 * cannot drift from the formula (the search gate once dropped the grace term — `private-profile`).
 *
 * A deleted account needs no subscription: `AccountHardDeleteWorker` stores the outcome of this formula in
 * `private_profile_opt_in`, and a later expiry must not make the posts public again (#718).
 *
 * [alias] is a compile-time SQL alias at every call site, never user input; it is still checked against a plain
 * identifier shape so the fragment can never splice anything else.
 */
fun effectivePrivateSql(alias: String): String {
    require(SQL_ALIAS.matches(alias)) { "not a SQL alias: $alias" }
    return "(($alias.private_profile_opt_in AND ($alias.subscription_status IN ('premium_active', 'premium_billing_retry')" +
        " OR $alias.deleted_at IS NOT NULL))" +
        " OR ($alias.privacy_flip_scheduled_at IS NOT NULL AND $alias.privacy_flip_scheduled_at > now()))"
}
