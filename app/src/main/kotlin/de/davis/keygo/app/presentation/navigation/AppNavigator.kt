package de.davis.keygo.app.presentation.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.core.ui.navigation.PendingLink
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
     * Lifts the gate, revealing whatever waited under it: a deep link's destination, or, with
     * nothing on the overlay any more, the app proper. Only gates reach here; first run is taken
     * down with [finishFirstRun].
     */
    fun unlock() {
        if (!state.isGated) return
        state.overlayStack.removeLastOrNull()
        state.waitingLinkTab = null
    }

    /**
     * Opens a link that arrived while the app was already running. Under a live session it opens
     * directly: the user already unlocked, and the auto-lock setting decides how long that holds.
     * Otherwise it has to pass the gate: a gate or first run already up stays, anything else gets a
     * fresh gate pushed. Deliberately not gated itself - it never puts anything above a gate.
     *
     * A link placed on the overlay goes under that gate. One placed in a tab replaces that tab's
     * stack with the tab's root and the link's back stack, and selects it; the gate hides it the
     * same way, since nothing under the overlay shows while it holds anything.
     *
     * The newest link replaces an earlier one rather than queueing behind it. Below the gate or
     * first run, the overlay only ever holds a link's flow, so that flow is what gives way, and a
     * tab still holding a link the user has not seen is reset to its root. Under a live session
     * nothing is waiting: an earlier tab flow has been seen, so it is left as it is.
     *
     * A gate or first run already up is reworded for the newest link. Its content key leaves the
     * link out, so the swap keeps the same screen: no second biometric prompt, no lost typing.
     */
    fun openDeepLink(link: DeepLink, isSessionActive: Boolean) {
        val wasCovered = state.isCovered
        if (wasCovered) dropWaitingLink()
        when (val placement = link.pending.placement()) {
            LinkPlacement.Overlay -> openOnOverlay(link, isSessionActive)
            is LinkPlacement.Tab -> openInTab(placement.root, link, isSessionActive)
        }
        if (wasCovered) rewordCover(link.pending)
    }

    private fun rewordCover(pending: PendingLink) {
        val overlay = state.overlayStack
        overlay[overlay.lastIndex] = when (val cover = overlay.last()) {
            is AuthRoute -> cover.copy(pending = pending)
            is OnboardingRoute -> cover.copy(pending = pending)
            else -> return
        }
    }

    private fun openOnOverlay(link: DeepLink, isSessionActive: Boolean) {
        val overlay = state.overlayStack
        if (state.isCovered) {
            overlay.subList(0, overlay.lastIndex).clear()
            overlay.addAll(0, link.backStack)
            return
        }

        overlay.clear()
        overlay.addAll(link.backStack)
        if (!isSessionActive) overlay.add(AuthRoute(pending = link.pending))
    }

    private fun openInTab(root: NavKey, link: DeepLink, isSessionActive: Boolean) {
        val overlay = state.overlayStack
        if (state.isCovered) overlay.subList(0, overlay.lastIndex).clear()
        else {
            overlay.clear()
            if (!isSessionActive) overlay.add(AuthRoute(pending = link.pending))
        }

        val tab = state.backStacks.getValue(root)
        tab.subList(1, tab.size).clear()
        tab.addAll(link.backStack)
        state.topLevelRoute = root
        if (state.isCovered) state.waitingLinkTab = root
    }

    private fun dropWaitingLink() {
        val tab = state.waitingLinkTab ?: return
        state.backStacks.getValue(tab).popToBase()
        state.waitingLinkTab = null
    }

    /**
     * Takes first run down the same way: only first run itself goes, so a deep link's destination
     * that waited under it is what shows next.
     */
    fun finishFirstRun() {
        if (state.overlayStack.lastOrNull() !is OnboardingRoute) return
        state.overlayStack.removeLastOrNull()
        state.waitingLinkTab = null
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
