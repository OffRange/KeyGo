package de.davis.keygo.feature.onboarding.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink
import kotlinx.serialization.Serializable

fun EntryProviderScope<NavKey>.onboardingEntries(
    metadata: Map<String, Any> = emptyMap(),
    pendingLink: () -> PendingLink?,
    onSuccess: () -> Unit,
) {
    entry<OnboardingRoute>(
        metadata = metadata,
        clazzContentKey = { ONBOARDING_CONTENT_KEY },
    ) { route ->
        OnboardingScreen(route = route, pendingLink = pendingLink(), onSuccess = onSuccess)
    }
}

/** [pending] names a deep link waiting under first run, so the welcome can mention it. */
@Serializable
data class OnboardingRoute(val pending: PendingLink? = null) : NavKey

// A link arriving during first run rewords it by replacing the route. One content key for every
// [OnboardingRoute] keeps the flow, and what the user already typed, across that swap.
private const val ONBOARDING_CONTENT_KEY = "OnboardingRoute"
