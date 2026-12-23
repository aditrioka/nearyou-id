package id.nearyou.app.infra.repo

/**
 * Whether the author of a post or reply shows the Premium badge (`content-author-premium`), as a boolean SQL
 * expression over the `users`-shaped row aliased [alias]. Every read that returns content projects this one
 * fragment as `author_is_premium`.
 *
 * The rule is the profile's: `premium_active` only. A payment retry keeps Premium access but shows no badge, so
 * this is not `isPremiumStatus`. A deleted account shows none, whatever its status was at the deletion.
 *
 * [alias] must be the row that supplies the author's name. A shadow-banned viewer has no `visible_users` row, so
 * their own badge would vanish and give the ban away. The alias is checked like the one of [effectivePrivateSql].
 */
fun premiumBadgeSql(alias: String): String {
    require(SQL_ALIAS.matches(alias)) { "not a SQL alias: $alias" }
    return "($alias.subscription_status = 'premium_active' AND $alias.deleted_at IS NULL)"
}
