package de.davis.keygo.app.presentation.navigation

import android.content.Intent
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import androidx.navigation3.runtime.deeplink.invoke
import de.davis.keygo.core.ui.navigation.LinkMatch
import de.davis.keygo.core.ui.navigation.LinkMatcher
import de.davis.keygo.core.ui.navigation.PendingLink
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
