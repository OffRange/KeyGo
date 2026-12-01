package de.davis.keygo.app.presentation.navigation

import android.net.Uri
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute
import de.davis.keygo.feature.totp.presentation.TotpImportDeepLinkMatcher

/** A link the app was opened with: where it leads, and what the gate in front of it says. */
data class DeepLink(val destination: NavKey, val pending: PendingLink)

/** Every link the app accepts, each with its manifest intent filter. The first match wins. */
private val deepLinkMatchers: List<(DeepLinkRequest) -> DeepLink?> = listOf(
    { request ->
        TotpImportDeepLinkMatcher.match(request)?.key
            ?.let { DeepLink(it, PendingLink.TotpImport) }
    },
)

fun Uri.toDeepLink(): DeepLink? {
    val request = DeepLinkRequest(this)
    return deepLinkMatchers.firstNotNullOfOrNull { match -> match(request) }
}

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
