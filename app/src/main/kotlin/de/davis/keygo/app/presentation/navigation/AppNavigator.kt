package de.davis.keygo.app.presentation.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute

/**
 * Handles navigation events by updating [AppNavigationState]. Everything the UI can do to the back
 * stacks goes through here, so the rules for what replaces what live in one place.
 *
 * Every entry point the UI can reach refuses to run while the gate is up. The chrome does not
 * vanish the instant [lock] fires, it animates out, so the navigation bar and the create button
 * stay composed and clickable for a moment behind the gate. Without the guard a tap in that window
 * would push its destination onto the overlay, above the gate, and show it unauthenticated.
 */
class AppNavigator(val state: AppNavigationState) {

    /** The one choke point every gated mutator below shares, so none can forget the check. */
    private inline fun whenUnlocked(action: () -> Unit) {
        if (!state.isGated) action()
    }

    fun navigate(route: NavKey) = whenUnlocked {
        val isTopLevel = !state.isOverlaid && route in state.backStacks
        if (isTopLevel) selectTopLevel(route)
        else state.currentStack.add(route)
    }

    /**
     * Selects the top level [route] for a request from outside the app, such as a notification.
     * Not gated: it only changes what sits under the overlay, so a gate stays up and the unlock
     * reveals [route].
     */
    fun selectBehindOverlay(route: NavKey) {
        if (route in state.backStacks) state.topLevelRoute = route
    }

    /**
     * Switches to the top level [route], keeping whatever history it had. Picking the destination
     * already showing is what clears it, popping back to its base. Nothing sits underneath a base,
     * so back from there closes the app.
     */
    private fun selectTopLevel(route: NavKey) {
        if (route == state.topLevelRoute) state.backStacks.getValue(route).popToBase()
        else state.topLevelRoute = route
    }

    /**
     * Clears the overlay and hands the window to the app proper. Refused while the gate is up:
     * this is the one path that would drop a gate without anything having authenticated, and the
     * screens that call it sit under the gate rather than over it.
     */
    fun clearOverlay() = whenUnlocked { state.overlayStack.clear() }

    /**
     * Adds [route] to the overlay without disturbing whatever is already on it. Gated: stacking on
     * top of an existing gate would show [route] unauthenticated above it.
     */
    fun pushOntoOverlay(route: NavKey) = whenUnlocked { state.overlayStack.add(route) }

    /**
     * Hides what is showing behind an unlock gate and blocks back until [unlock]. Nothing
     * underneath is disturbed or torn down: a screen holding a secret clears it by observing the
     * session, the way ChangePasswordViewModel does. A no-op while a screen that runs without a
     * session is already up, which covers both a gate already in place and the caller re-firing.
     */
    fun lock() {
        if (state.isCovered) return
        pushOntoOverlay(AuthRoute())
    }

    /**
     * Lifts the gate, revealing what is under it or, when a link is waiting, placing that link.
     * Only gates reach here; first run is taken down with [finishFirstRun].
     */
    fun unlock() {
        if (!state.isGated) return
        state.overlayStack.removeLastOrNull()
        takePendingLink()
    }

    /** Takes first run down the same way, placing a link that waited for it. */
    fun finishFirstRun() {
        if (state.overlayStack.lastOrNull() !is OnboardingRoute) return
        state.overlayStack.removeLastOrNull()
        takePendingLink()
    }

    /**
     * Starts a freshly created navigation. A plain launch opens on the gate, or on first run without
     * an account, even under a live session. A [link] under a live session opens directly;
     * otherwise it waits for the gate or first run.
     */
    fun launch(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean) {
        if (link != null && isSessionActive) return place(link)
        state.pendingLink = link
        state.overlayStack.add(if (hasAccess) AuthRoute() else OnboardingRoute)
    }

    /**
     * Opens a link that arrived while the app was running. Under a live session with nothing
     * covering the app it is placed straight away: the user already unlocked, and the auto-lock
     * setting decides how long that holds. Otherwise it waits in [AppNavigationState.pendingLink]
     * behind the gate or first run, pushing a fresh gate if neither is up. The newest link replaces
     * one already waiting. Deliberately not gated itself - it never puts anything above a gate.
     */
    fun openDeepLink(link: DeepLink, isSessionActive: Boolean) {
        if (state.isCovered || !isSessionActive) {
            state.pendingLink = link
            lock()
        } else place(link)
    }

    private fun takePendingLink() {
        val link = state.pendingLink ?: return
        state.pendingLink = null
        place(link)
    }

    /**
     * The one place that knows where a link goes: on the overlay, replacing whatever flow is there,
     * or on top of its tab's root, replacing what that tab held, with the tab selected.
     */
    private fun place(link: DeepLink) {
        state.overlayStack.clear()
        val root = link.pending.tabRoot()
        if (root == null) state.overlayStack.addAll(link.backStack)
        else {
            state.backStacks.getValue(root).run {
                popToBase()
                addAll(link.backStack)
            }
            state.topLevelRoute = root
        }
    }

    /**
     * Shows [detail] in the dashboard's detail pane, replacing any detail already open, so back
     * from a detail always lands on the list.
     */
    fun showDetail(detail: RouteDestination.Detail) = whenUnlocked {
        closeDetail()
        state.currentStack.add(detail)
    }

    /** Opens [detail] on top of the detail already showing, so back returns to it. */
    fun openOnTopOfDetail(detail: RouteDestination.Detail) = whenUnlocked {
        state.currentStack.add(detail)
    }

    /** Closes whatever detail is open, leaving the list. */
    fun closeDetail() {
        val stack = state.currentStack
        while (stack.lastOrNull() is RouteDestination.Detail) stack.removeLastOrNull()
    }

    /**
     * Drops a detail the list picked on the user's behalf. A form is left alone: it may hold typing
     * that is not saved yet.
     *
     * Reaches past the overlay to the tab that owns the detail, rather than going through
     * [AppNavigationState.currentStack]. The window can narrow while the gate is up - rotating at
     * the lock screen is an ordinary thing to do - and the overlay's top entry is never a detail,
     * so this would find nothing to drop and the tab would keep a selection the user never made,
     * waiting full screen behind the unlock.
     */
    fun dropAutoSelectedDetail() {
        val stack = state.backStacks.getValue(state.topLevelRoute)
        if (stack.lastOrNull() is RouteDestination.ViewItem) stack.removeLastOrNull()
    }

    /**
     * Goes back one destination, never down to nothing, and never off the gate or first run: a
     * deep link can wait under either, so a depth check alone would pop them to reveal it.
     */
    fun goBack() {
        if (state.isCovered) return
        val stack = state.currentStack
        if (stack.size > 1) stack.removeLastOrNull()
    }
}

private fun NavBackStack<NavKey>.popToBase() {
    while (size > 1) removeLastOrNull()
}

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
