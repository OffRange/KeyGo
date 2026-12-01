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
 * The overlay the app opens on: a gate, with the link's destination waiting under it. Every link
 * needs the gate, and the destination is only revealed by the gate going, never by back.
 */
fun launchStack(link: DeepLink?, hasAccess: Boolean): List<NavKey> {
    val gate = if (hasAccess) AuthRoute(pending = link?.pending)
    else OnboardingRoute(pending = link?.pending)

    return listOfNotNull(link?.destination, gate)
}
