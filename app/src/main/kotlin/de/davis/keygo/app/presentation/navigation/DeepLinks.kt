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

/** A readable link the app was opened with: where it leads, and what the gate in front of it says. */
data class DeepLink(val destination: NavKey, val pending: PendingLink)

/**
 * The request an [Intent] carries, or null for one with nothing to match: a plain launch has no
 * data, and a [DeepLinkRequest] with neither a uri nor extras throws.
 */
fun Intent.toDeepLinkRequest(): DeepLinkRequest? =
    if (data == null && extras == null) null
    else DeepLinkRequest(this)

/** Asks every feature's matcher in turn, first match wins. */
fun List<LinkMatcher>.match(request: DeepLinkRequest): LinkMatch? =
    firstNotNullOfOrNull { matcher -> matcher.match(request) }

/**
 * The overlay the app opens on. A link opened under a live session goes straight to its
 * destination: the user already unlocked, and the auto-lock setting is what decides how long that
 * holds. Otherwise the gate sits on top, with the link's destination waiting under it, revealed
 * only by the gate going and never by back.
 */
fun launchStack(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean): List<NavKey> {
    if (link != null && isSessionActive) return listOf(link.destination)

    val gate = if (hasAccess) AuthRoute(pending = link?.pending)
    else OnboardingRoute(pending = link?.pending)

    return listOfNotNull(link?.destination, gate)
}
