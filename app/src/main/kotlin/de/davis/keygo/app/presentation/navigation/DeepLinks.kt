package de.davis.keygo.app.presentation.navigation

import android.content.Intent
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import androidx.navigation3.runtime.deeplink.invoke
import de.davis.keygo.core.ui.navigation.LinkMatch
import de.davis.keygo.core.ui.navigation.LinkMatcher
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute
import de.davis.keygo.feature.settings.presentation.SettingsRoute

/**
 * A readable link the app was opened with: the path it leads down, bottom first, and what the gate
 * in front of it says.
 */
data class DeepLink(val backStack: List<NavKey>, val pending: PendingLink)

/**
 * The tab whose root a link's back stack is put on top of, so back walks up to the tab itself; null
 * for a link that stands on its own on the overlay and is left when it ends.
 */
fun PendingLink.tabRoot(): NavKey? = when (this) {
    PendingLink.TotpImport -> null
    PendingLink.ServerInvite -> SettingsRoute
}

/**
 * What the navigation starts as. [overlay] is the overlay stack, bottom first; [tab], when a link
 * is placed in a tab, is the tab selected at launch and the stack it starts with.
 */
data class NavigationLaunch(val overlay: List<NavKey>, val tab: TabLaunch? = null)

data class TabLaunch(val root: NavKey, val stack: List<NavKey>)

val NavigationLaunch.waitingLinkTab: NavKey?
    get() = if (overlay.isEmpty()) null else tab?.root

fun NavigationLaunch.tabStack(route: NavKey): List<NavKey> =
    if (tab?.root == route) tab.stack
    else listOf(route)

/**
 * The request an [Intent] carries, or null for one with nothing to match: a plain launch has no
 * data, and a [DeepLinkRequest] with neither a uri nor extras throws.
 */
fun Intent.toDeepLinkRequest(): DeepLinkRequest? =
    if (data == null && extras == null) null
    else DeepLinkRequest(this)

/**
 * The link an Activity was started with. None when Recents started it: Android hands back the
 * intent that first created the task, and the link in it was already followed.
 */
fun Intent.toLaunchLinkRequest(): DeepLinkRequest? =
    if ((flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) null
    else toDeepLinkRequest()

/** Asks every feature's matcher in turn, first match wins. */
fun List<LinkMatcher>.match(request: DeepLinkRequest): LinkMatch? =
    firstNotNullOfOrNull { matcher -> matcher.match(request) }

/**
 * What the app opens on. A link opened under a live session goes straight to its destination: the
 * user already unlocked, and the auto-lock setting is what decides how long that holds. Otherwise
 * the gate sits on top of the overlay, with the link waiting under it, revealed only by the gate
 * going and never by back. A link placed in a tab waits in that tab instead, which is selected but
 * hidden the same way: nothing under the overlay is shown while it holds anything.
 */
fun launchNavigation(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean): NavigationLaunch {
    val tab = link?.tabLaunch()
    val waiting = if (link == null || tab != null) emptyList() else link.backStack
    if (link != null && isSessionActive) return NavigationLaunch(waiting, tab)

    val gate = if (hasAccess) AuthRoute(pending = link?.pending)
    else OnboardingRoute(pending = link?.pending)

    return NavigationLaunch(waiting + gate, tab)
}

private fun DeepLink.tabLaunch(): TabLaunch? =
    pending.tabRoot()?.let { root -> TabLaunch(root, listOf(root) + backStack) }
