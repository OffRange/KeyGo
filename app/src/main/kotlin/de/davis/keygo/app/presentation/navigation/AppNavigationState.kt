package de.davis.keygo.app.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.serialization.NavKeySerializer
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.core.ui.navigation.rememberNavEntryDecorators
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Creates the app's navigator. Its state survives configuration changes and process death, and only
 * a freshly created one is launched, so [launchLink] is never opened a second time.
 *
 * @param startRoute the top level route the app opens on. Must be one of [topLevelRoutes].
 * @param topLevelRoutes the navigation bar's destinations, one back stack each.
 */
@Composable
fun rememberAppNavigator(
    startRoute: NavKey,
    topLevelRoutes: Set<NavKey>,
    launchLink: DeepLink?,
    hasAccess: Boolean,
    isSessionActive: Boolean,
): AppNavigator {
    val state = rememberSerializable(serializer = AppNavigationState.Serializer) {
        AppNavigationState(
            overlayStack = NavBackStack(),
            topLevelRoute = startRoute,
            backStacks = topLevelRoutes.associateWith { NavBackStack<NavKey>(it) },
        ).also { AppNavigator(it).launch(launchLink, hasAccess, isSessionActive) }
    }
    return remember(state) { AppNavigator(state) }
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
    topLevelRoute: NavKey,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
    private val pendingLinkStack: NavBackStack<NavKey> = NavBackStack(),
    pendingLinkKind: PendingLink? = null,
) {

    /** The selected navigation bar destination. */
    var topLevelRoute: NavKey by mutableStateOf(topLevelRoute)

    /** What the pending link is for, the one part of it the gate and first run show. */
    var pendingLinkKind: PendingLink? by mutableStateOf(pendingLinkKind)
        private set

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

    object Serializer : KSerializer<AppNavigationState> {
        private val saved = SavedNavigation.serializer()
        override val descriptor = saved.descriptor

        override fun serialize(encoder: Encoder, value: AppNavigationState) =
            encoder.encodeSerializableValue(
                saved,
                SavedNavigation(
                    overlay = value.overlayStack.toList(),
                    topLevelRoute = value.topLevelRoute,
                    tabs = value.backStacks.map { (root, stack) -> SavedTab(root, stack.toList()) },
                    pendingLinkStack = value.pendingLinkStack.toList(),
                    pendingLinkKind = value.pendingLinkKind,
                ),
            )

        override fun deserialize(decoder: Decoder): AppNavigationState =
            decoder.decodeSerializableValue(saved).run {
                AppNavigationState(
                    overlayStack = NavBackStack(*overlay.toTypedArray()),
                    topLevelRoute = topLevelRoute,
                    backStacks = tabs.associate { it.root to NavBackStack(*it.stack.toTypedArray()) },
                    pendingLinkStack = NavBackStack(*pendingLinkStack.toTypedArray()),
                    pendingLinkKind = pendingLinkKind,
                )
            }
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

private typealias SavedKey = @Serializable(with = SavedKeySerializer::class) NavKey

private object SavedKeySerializer : KSerializer<NavKey> by NavKeySerializer()

@Serializable
private class SavedTab(val root: SavedKey, val stack: List<SavedKey>)

@Serializable
private class SavedNavigation(
    val overlay: List<SavedKey>,
    val topLevelRoute: SavedKey,
    val tabs: List<SavedTab>,
    val pendingLinkStack: List<SavedKey>,
    val pendingLinkKind: PendingLink?,
)
