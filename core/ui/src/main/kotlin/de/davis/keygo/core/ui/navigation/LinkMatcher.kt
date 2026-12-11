package de.davis.keygo.core.ui.navigation

import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.deeplink.DeepLinkMatcher

/**
 * A link one feature accepts. Each feature contributes its own through Koin, bound as
 * [LinkMatcher], and the app asks every one of them, first match wins: the app holds no list of
 * links and knows nothing about what any of them carries.
 *
 * @param filters checked against the request before [matchRequest] runs.
 */
abstract class LinkMatcher(
    filters: List<Filter> = emptyList(),
) : DeepLinkMatcher<NavKey, LinkMatch>(filters)

/**
 * A request a [LinkMatcher] recognised.
 *
 * @param key where the link leads.
 * @param kind what the gate in front of it says while it waits.
 * @param backStack what is placed, in order, to reach [key]; just [key] unless it needs a parent.
 * @param isReadable whether its content could be read. The matcher reads it straight away, so a
 *   broken link is reported before the gate goes up rather than after the user unlocks for it.
 */
class LinkMatch(
    key: NavKey,
    val kind: PendingLink,
    val isReadable: Boolean,
    val backStack: List<NavKey> = listOf(key),
) : DeepLinkMatcher.MatchResult<NavKey>(key)
