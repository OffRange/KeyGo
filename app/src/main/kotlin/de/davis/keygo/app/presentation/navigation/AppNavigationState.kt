package de.davis.keygo.app.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.serialization.NavKeySerializer
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.core.ui.navigation.rememberNavEntryDecorators
import kotlinx.serialization.builtins.nullable

/**
 * Creates the app's navigation state. It survives configuration changes and process death.
 *
 * @param startRoute the top level route the app opens on. Must be one of [topLevelRoutes].
 * @param topLevelRoutes the navigation bar's destinations, one back stack each.
 * @param onCreated runs once on a freshly created state, never on a restored one, so whatever it
 *   opens is not opened again after a configuration change or process death.
 */
@Composable
fun rememberAppNavigationState(
    startRoute: NavKey,
    topLevelRoutes: Set<NavKey>,
    onCreated: (AppNavigationState) -> Unit,
): AppNavigationState {
    var isNew = false
    val topLevelRoute = rememberSerializable(
        startRoute, topLevelRoutes,
        serializer = MutableStateSerializer(NavKeySerializer()),
    ) {
        isNew = true
        mutableStateOf(startRoute)
    }
    val pendingLinkKind = rememberSerializable(
        startRoute, topLevelRoutes,
        serializer = MutableStateSerializer(PendingLink.serializer().nullable),
    ) {
        mutableStateOf<PendingLink?>(null)
    }

    val overlayStack = rememberNavBackStack()
    val pendingLinkStack = rememberNavBackStack()
    val backStacks = topLevelRoutes.associateWith { key -> rememberNavBackStack(key) }

    return remember(startRoute, topLevelRoutes) {
        AppNavigationState(
            overlayStack = overlayStack,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
            pendingLinkStack = pendingLinkStack,
            pendingLinkKind = pendingLinkKind,
        ).also { if (isNew) onCreated(it) }
    }
}

/**
 * The app's navigation state, modified through [AppNavigator]. It holds:
 *
 * - The **overlay stack**: the unlock gate, first run, or a placed flow that stands on its own.
 *   While it holds anything it is all that shows.
 * - One **back stack per top level route**, each keeping its own history. Only the selected one is
 *   shown, with nothing underneath it, so back out of its base leaves the app.
 * - The **pending link**: a link that has not been shown yet because the gate or first run is up.
 *   It sits in no stack until it is placed.
 */
class AppNavigationState(
    val overlayStack: NavBackStack<NavKey>,
    topLevelRoute: MutableState<NavKey>,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
    val pendingLinkStack: NavBackStack<NavKey>,
    pendingLinkKind: MutableState<PendingLink?>,
) {

    /** The selected navigation bar destination. */
    var topLevelRoute: NavKey by topLevelRoute

    private var pendingLinkKind: PendingLink? by pendingLinkKind

    var pendingLink: DeepLink?
        get() = pendingLinkKind?.let { DeepLink(pendingLinkStack.toList(), it) }
        set(link) {
            pendingLinkStack.clear()
            link?.let { pendingLinkStack.addAll(it.backStack) }
            pendingLinkKind = link?.pending
        }

    /** Whether the overlay owns the window, hiding the app proper underneath. */
    val isOverlaid: Boolean get() = overlayStack.isNotEmpty()

    /**
     * True while the unlock gate is the overlay's top entry. Derived, so a restored gate reports
     * itself. The type is what decides it: deep link destinations share this stack, so neither
     * emptiness nor depth tells a gate from a screen back may legitimately pop.
     */
    val isGated: Boolean get() = overlayStack.lastOrNull() is AuthRoute

    /**
     * True while the overlay's top entry is one a deep link can wait under: the gate, or first run
     * for a user with no account yet. Both run before there is a session, and both hide what is
     * under them completely - nothing under them is displayed, and back never pops them to it.
     */
    val isCovered: Boolean
        get() = when (overlayStack.lastOrNull()) {
            is AuthRoute, is OnboardingRoute -> true
            else -> false
        }

    /** The stack destinations are currently pushed onto and popped from. */
    val currentStack: NavBackStack<NavKey>
        get() = if (isOverlaid) overlayStack else backStacks.getValue(topLevelRoute)

    /**
     * What the detail pane is showing, or null while the list has the window to itself.
     *
     * A dialog is pushed onto the same stack but drawn over the pane, so it is looked past.
     * Reporting nothing while one is open makes the list pick a row and push it above the dialog,
     * closing it.
     */
    val openDetail: RouteDestination.Detail?
        get() = currentStack.filterIsInstance<RouteDestination.Detail>().lastOrNull()

    /**
     * Turns the state into the entries the display renders. Every stack keeps its own decorators,
     * so a route that is off screen still holds its saved state and view models.
     */
    @Composable
    fun toDecoratedEntries(
        entryProvider: (NavKey) -> NavEntry<NavKey>,
    ): List<NavEntry<NavKey>> {
        val overlayEntries = rememberDecoratedEntries(overlayStack, entryProvider)
        val topLevelEntries = backStacks.mapValues { (_, stack) ->
            rememberDecoratedEntries(stack, entryProvider)
        }

        return visible(overlayEntries, topLevelEntries)
    }

    /**
     * Picks what the display is handed. While the gate or first run is up that is it alone: everything
     * under it stays decorated, holding its state, but the display never learns it exists. It
     * would otherwise draw it on its own - a back gesture previews the entry under the top one -
     * showing a screen the lock was meant to hide. With a single entry, back on the gate exits the
     * app, the same as on a cold start.
     */
    fun <T> visible(overlay: List<T>, tabs: Map<NavKey, List<T>>): List<T> = when {
        isCovered -> listOf(overlay.last())
        isOverlaid -> overlay
        else -> tabs.getValue(topLevelRoute)
    }
}

@Composable
private fun rememberDecoratedEntries(
    backStack: NavBackStack<NavKey>,
    entryProvider: (NavKey) -> NavEntry<NavKey>,
): List<NavEntry<NavKey>> = rememberDecoratedNavEntries(
    backStack = backStack,
    entryDecorators = rememberNavEntryDecorators(),
    entryProvider = entryProvider,
)
