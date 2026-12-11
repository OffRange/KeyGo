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
import de.davis.keygo.core.ui.navigation.rememberNavEntryDecorators
import kotlinx.serialization.builtins.nullable

/**
 * Creates the app's navigation state. It survives configuration changes and process death.
 *
 * @param launch what the overlay starts as, and the tab a link placed in one waits in. Only used the
 *   first time the state is created; after that the saved stacks win.
 * @param startRoute the top level route the app opens on, unless [launch] selects another. Must be
 *   one of [topLevelRoutes].
 * @param topLevelRoutes the navigation bar's destinations, one back stack each.
 */
@Composable
fun rememberAppNavigationState(
    launch: NavigationLaunch,
    startRoute: NavKey,
    topLevelRoutes: Set<NavKey>,
): AppNavigationState {
    val topLevelRoute = rememberSerializable(
        startRoute, topLevelRoutes,
        serializer = MutableStateSerializer(NavKeySerializer()),
    ) {
        mutableStateOf(launch.tab?.root ?: startRoute)
    }
    val waitingLinkTab = rememberSerializable(
        startRoute, topLevelRoutes,
        serializer = MutableStateSerializer(NavKeySerializer<NavKey>().nullable),
    ) {
        mutableStateOf(launch.waitingLinkTab)
    }

    val overlayStack = rememberNavBackStack(*launch.overlay.toTypedArray())
    val backStacks = topLevelRoutes.associateWith { key ->
        rememberNavBackStack(*launch.tabStack(key).toTypedArray())
    }

    return remember(startRoute, topLevelRoutes) {
        AppNavigationState(
            overlayStack = overlayStack,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
            waitingLinkTab = waitingLinkTab,
        )
    }
}

/**
 * The app's navigation state, modified through [AppNavigator]. It holds two things:
 *
 * - The **overlay stack**: the unlock gate, first run, and a deep link placed on the overlay, which
 *   waits under the gate until it goes. While it holds anything it is all that shows.
 * - One **back stack per top level route**, each keeping its own history. Only the selected one is
 *   shown, with nothing underneath it, so back out of its base leaves the app. A link placed in a
 *   tab is put on top of that tab's root.
 */
class AppNavigationState(
    val overlayStack: NavBackStack<NavKey>,
    topLevelRoute: MutableState<NavKey>,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
    waitingLinkTab: MutableState<NavKey?>,
) {

    /** The selected navigation bar destination. */
    var topLevelRoute: NavKey by topLevelRoute

    /** The tab holding a link the user has not seen yet, under the gate or first run. */
    var waitingLinkTab: NavKey? by waitingLinkTab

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
