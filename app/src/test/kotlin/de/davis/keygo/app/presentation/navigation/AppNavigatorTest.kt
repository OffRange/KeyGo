package de.davis.keygo.app.presentation.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.item.domain.alias.newItemId
import de.davis.keygo.core.item.generated.domain.model.VaultItemType
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.account.presentation.AccountRoute
import de.davis.keygo.feature.account.presentation.ChangePasswordRoute
import de.davis.keygo.feature.account.presentation.ConnectServerRoute
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.onboarding.presentation.OnboardingRoute
import de.davis.keygo.feature.password_health.presentation.PasswordHealthRoute
import de.davis.keygo.feature.settings.presentation.SettingsRoute
import de.davis.keygo.feature.totp.presentation.SelectItemForTotpRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppNavigatorTest {

    /** A navigator whose overlay starts as [overlay], bottom first; a cold start gate by default. */
    private fun navigator(vararg overlay: NavKey): AppNavigator {
        val launch = if (overlay.isEmpty()) arrayOf<NavKey>(AuthRoute()) else overlay
        val state = AppNavigationState(
            overlayStack = NavBackStack(*launch),
            topLevelRoute = mutableStateOf(RouteDestination.Home),
            backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
            waitingLinkTab = mutableStateOf(null),
        )
        return AppNavigator(state)
    }

    /** A navigator started the way [rememberAppNavigationState] starts one from [launch]. */
    private fun launched(launch: NavigationLaunch): AppNavigator {
        val state = AppNavigationState(
            overlayStack = NavBackStack(*launch.overlay.toTypedArray()),
            topLevelRoute = mutableStateOf(launch.tab?.root ?: RouteDestination.Home),
            backStacks = TOP_LEVEL_ROUTES.associateWith { route ->
                NavBackStack(*launch.tabStack(route).toTypedArray())
            },
            waitingLinkTab = mutableStateOf(launch.waitingLinkTab),
        )
        return AppNavigator(state)
    }

    private val AppNavigator.shown: List<NavKey>
        get() = if (state.isOverlaid) state.overlayStack.toList()
        else state.backStacks.getValue(state.topLevelRoute).toList()

    // ---- the overlay ----

    @Test
    fun `the overlay owns the window until it is cleared`() {
        // Cleared with a first run overlay: a gate refuses clearOverlay and is popped by unlock.
        val navigator = navigator(OnboardingRoute())

        assertTrue(navigator.state.isOverlaid)
        assertEquals(listOf(OnboardingRoute()), navigator.shown)

        navigator.clearOverlay()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    // ---- deep links ----

    @Test
    fun `a link opened with an account waits under the unlock gate`() {
        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            launchNavigation(TOTP_LINK, hasAccess = true, isSessionActive = false).overlay,
        )
    }

    @Test
    fun `a link opened without an account waits under first run`() {
        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), OnboardingRoute(pending = PendingLink.TotpImport)),
            launchNavigation(TOTP_LINK, hasAccess = false, isSessionActive = false).overlay,
        )
    }

    @Test
    fun `a link opened under a live session goes straight to its destination`() {
        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI)),
            launchNavigation(TOTP_LINK, hasAccess = true, isSessionActive = true).overlay,
        )
    }

    @Test
    fun `a plain launch under a live session still opens on the gate`() {
        assertEquals(listOf(AuthRoute()), launchNavigation(link = null, hasAccess = true, isSessionActive = true).overlay)
    }

    @Test
    fun `a plain launch opens on the gate alone`() {
        assertEquals(listOf(AuthRoute()), launchNavigation(link = null, hasAccess = true, isSessionActive = false).overlay)
        assertEquals(listOf(OnboardingRoute()), launchNavigation(link = null, hasAccess = false, isSessionActive = false).overlay)
    }

    @Test
    fun `a link waiting under the gate is not displayed until the unlock`() {
        val navigator = linkLaunched(hasAccess = true)

        assertEquals(listOf(AuthRoute(pending = PendingLink.TotpImport)), navigator.displayed)

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.displayed)
    }

    @Test
    fun `back on a link's gate cannot reach the link`() {
        val navigator = linkLaunched(hasAccess = true)

        navigator.goBack()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )
    }

    @Test
    fun `a link's gate is not gated a second time when the session is still ended`() {
        val navigator = linkLaunched(hasAccess = true)

        navigator.lock()

        assertEquals(2, navigator.shown.size)
    }

    @Test
    fun `finishing first run reveals the link that waited under it`() {
        val navigator = linkLaunched(hasAccess = false)

        navigator.finishFirstRun()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `first run holding back a link is displayed alone, so nothing peeks out under it`() {
        val navigator = linkLaunched(hasAccess = false)

        assertEquals(listOf(OnboardingRoute(pending = PendingLink.TotpImport)), navigator.displayed)
    }

    @Test
    fun `back on first run cannot skip it to reach the link under it`() {
        // Welcome hands back to the display. Popping first run here would land a user who has no
        // account yet on the picker, and the lock would then ask them to unlock an account that
        // does not exist.
        val navigator = linkLaunched(hasAccess = false)

        navigator.goBack()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), OnboardingRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )
    }

    @Test
    fun `a link arriving under a live session opens without a gate`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.displayed)
    }

    @Test
    fun `a link arriving on a tab after the session ended has to pass the gate`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )
        assertEquals(listOf(AuthRoute(pending = PendingLink.TotpImport)), navigator.displayed)
    }

    @Test
    fun `a link arriving during an earlier link's flow replaces it under a fresh gate`() {
        val navigator = navigator(
            OTHER_LINK_ROUTE,
            TestAssignRoute,
        )

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )
    }

    @Test
    fun `a link arriving during an earlier link's flow under a live session replaces it`() {
        val navigator = navigator(OTHER_LINK_ROUTE)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a second link under the gate replaces the one already waiting`() {
        val navigator = navigator(
            OTHER_LINK_ROUTE,
            AuthRoute(pending = PendingLink.TotpImport),
        )

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )

        navigator.unlock()
        navigator.goBack()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving while the gate is up slides in under it, without a second gate`() {
        val navigator = navigator()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving during first run slides in under it`() {
        val navigator = navigator(OnboardingRoute())

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), OnboardingRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )
    }

    @Test
    fun `back from a revealed link leaves the app instead of reaching the gate it waited under`() {
        val navigator = linkLaunched(hasAccess = true)
        navigator.unlock()

        navigator.goBack()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `assigning a code pushes onto the overlay and back returns to the picker`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))

        navigator.navigate(TestAssignRoute)
        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI), TestAssignRoute), navigator.shown)

        navigator.goBack()
        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `back never empties the overlay, so the app is what exits`() {
        val navigator = navigator()

        navigator.goBack()

        assertTrue(navigator.state.isOverlaid)
        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `a top level route is not switched to while the overlay owns the window`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))

        navigator.navigate(SettingsRoute)

        assertTrue(navigator.state.isOverlaid)
        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), SettingsRoute),
            navigator.shown,
        )
    }

    // ---- links placed in a tab ----

    @Test
    fun `an invite at launch waits in the settings tab under the gate`() {
        val launch = launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false)

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), launch.overlay)
        assertEquals(TabLaunch(SettingsRoute, listOf(SettingsRoute) + INVITE_LINK.backStack), launch.tab)
    }

    @Test
    fun `an invite at launch without an account waits under first run`() {
        val launch = launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false)

        assertEquals(listOf(OnboardingRoute(pending = PendingLink.ServerInvite)), launch.overlay)
        assertEquals(TabLaunch(SettingsRoute, listOf(SettingsRoute) + INVITE_LINK.backStack), launch.tab)
    }

    @Test
    fun `an invite at launch under a live session opens in its tab`() {
        val launch = launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = true)

        assertEquals(emptyList(), launch.overlay)
        assertEquals(TabLaunch(SettingsRoute, listOf(SettingsRoute) + INVITE_LINK.backStack), launch.tab)
    }

    @Test
    fun `a link that is not placed in a tab leaves the tabs at their roots`() {
        assertEquals(null, launchNavigation(TOTP_LINK, hasAccess = true, isSessionActive = false).tab)
        assertEquals(null, launchNavigation(link = null, hasAccess = true, isSessionActive = false).tab)
    }

    @Test
    fun `the gate hides the invite tab until unlock`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false))

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.displayed)

        navigator.unlock()

        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.displayed)
    }

    @Test
    fun `first run hides the invite tab until it finishes`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false))

        assertEquals(listOf(OnboardingRoute(pending = PendingLink.ServerInvite)), navigator.displayed)

        navigator.goBack()
        navigator.finishFirstRun()

        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.displayed)
    }

    @Test
    fun `back from the invite walks up to settings`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false))
        navigator.unlock()

        navigator.goBack()
        assertEquals(listOf(SettingsRoute, AccountRoute), navigator.displayed)

        navigator.goBack()
        navigator.goBack()
        assertFalse(navigator.state.isOverlaid)
        assertEquals(listOf(SettingsRoute), navigator.displayed)
    }

    @Test
    fun `an invite arriving under a live session replaces an import flow`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))

        navigator.openDeepLink(INVITE_LINK, isSessionActive = true)

        assertFalse(navigator.state.isOverlaid)
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.shown)
    }

    @Test
    fun `an invite arriving under a live session replaces what the tab held`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.navigate(RouteDestination.Home)

        navigator.openDeepLink(INVITE_LINK, isSessionActive = true)

        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.displayed)
    }

    @Test
    fun `an invite arriving after the session ended is gated`() {
        val navigator = unlocked()

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.state.overlayStack.toList())
        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.displayed)
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )

        navigator.goBack()
        navigator.lock()
        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.displayed)
    }

    @Test
    fun `an invite arriving under the gate slides into its tab`() {
        val navigator = navigator()

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.state.overlayStack.toList())
        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.displayed)
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )

        navigator.unlock()

        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.displayed)
    }

    @Test
    fun `an invite arriving under the gate drops an earlier link's flow`() {
        val navigator = navigator(OTHER_LINK_ROUTE, AuthRoute())

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.state.overlayStack.toList())

        navigator.unlock()

        assertEquals(listOf(SettingsRoute) + INVITE_LINK.backStack, navigator.displayed)
    }

    @Test
    fun `an invite arriving during first run slides into its tab`() {
        val navigator = navigator(OnboardingRoute())

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        val firstRun = OnboardingRoute(pending = PendingLink.ServerInvite)
        assertEquals(listOf(firstRun), navigator.state.overlayStack.toList())
        assertEquals(listOf(firstRun), navigator.displayed)
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
    }

    // ---- the gate names the newest link ----

    @Test
    fun `rewording the gate keeps its screen`() {
        assertEquals(AuthRoute().contentKey(), AuthRoute(pending = PendingLink.ServerInvite).contentKey())
    }

    @Test
    fun `a link arriving during first run rewords it`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false))

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(OnboardingRoute(pending = PendingLink.TotpImport), navigator.state.overlayStack.last())
    }

    // ---- a newer link wipes a link waiting in a tab ----

    @Test
    fun `an import arriving under the gate wipes a waiting invite`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false))

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(SettingsRoute), navigator.state.backStacks.getValue(SettingsRoute).toList())
        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute(pending = PendingLink.TotpImport)),
            navigator.shown,
        )

        navigator.unlock()
        navigator.clearOverlay()

        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    @Test
    fun `an import arriving during first run wipes a waiting invite`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false))

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(SettingsRoute), navigator.state.backStacks.getValue(SettingsRoute).toList())
    }

    @Test
    fun `an invite arriving under the gate replaces a waiting import`() {
        val navigator = launched(launchNavigation(TOTP_LINK, hasAccess = true, isSessionActive = false))

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute(pending = PendingLink.ServerInvite)), navigator.state.overlayStack.toList())
        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `an import wipes an invite that arrived under the gate while running`() {
        val navigator = navigator()
        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(SettingsRoute), navigator.state.backStacks.getValue(SettingsRoute).toList())
    }

    @Test
    fun `an import wipes an invite that arrived with a fresh gate`() {
        val navigator = unlocked()
        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(SettingsRoute), navigator.state.backStacks.getValue(SettingsRoute).toList())
    }

    @Test
    fun `a link after unlock leaves an earlier invite flow alone`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false))
        navigator.unlock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `a link under a later gate leaves an invite the user already saw`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = false))
        navigator.unlock()
        navigator.lock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `finishing first run ends the wait`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false))
        navigator.finishFirstRun()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `a link under a gate after first run leaves an invite the user already saw`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = false, isSessionActive = false))
        navigator.finishFirstRun()
        navigator.lock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(
            listOf(SettingsRoute) + INVITE_LINK.backStack,
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `an invite under a live session waits for nothing`() {
        val navigator = launched(launchNavigation(INVITE_LINK, hasAccess = true, isSessionActive = true))

        assertEquals(null, navigator.state.waitingLinkTab)
    }

    // ---- top level routes ----

    @Test
    fun `a top level route is the whole of what is shown, with nothing underneath it`() {
        val navigator = unlocked()

        navigator.navigate(SettingsRoute)

        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    @Test
    fun `coming back to a top level route lands where it was left`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)

        navigator.navigate(RouteDestination.Home)
        assertEquals(listOf(RouteDestination.Home), navigator.shown)

        navigator.navigate(SettingsRoute)
        assertEquals(listOf(SettingsRoute, ChangePasswordRoute), navigator.shown)
    }

    @Test
    fun `each top level route keeps a history of its own`() {
        val navigator = unlocked()
        val itemId = newItemId()
        navigator.showDetail(RouteDestination.ViewItem(itemId))

        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        assertEquals(listOf(SettingsRoute, ChangePasswordRoute), navigator.shown)

        navigator.navigate(RouteDestination.Home)
        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.ViewItem(itemId)),
            navigator.shown,
        )
    }

    @Test
    fun `back after switching tabs walks the history that tab kept`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.navigate(RouteDestination.Home)

        navigator.navigate(SettingsRoute)
        navigator.goBack()

        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    @Test
    fun `picking the top level route already shown pops back to its base`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)

        navigator.navigate(SettingsRoute)

        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    @Test
    fun `back at the base of a top level route leaves the stack for the display to exit through`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)

        navigator.goBack()
        assertEquals(listOf(SettingsRoute), navigator.shown)

        navigator.goBack()
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    // ---- the detail pane ----

    @Test
    fun `picking another item swaps the detail instead of stacking one behind it`() {
        val navigator = unlocked()
        val first = newItemId()
        val second = newItemId()

        navigator.showDetail(RouteDestination.ViewItem(first))
        navigator.showDetail(RouteDestination.ViewItem(second))

        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.ViewItem(second)),
            navigator.shown,
        )
    }

    @Test
    fun `an item opened from the health report lands beside it, not on the home stack`() {
        val navigator = unlocked()
        val itemId = newItemId()
        navigator.navigate(PasswordHealthRoute)

        navigator.showDetail(RouteDestination.ViewItem(itemId))

        assertEquals(
            listOf(PasswordHealthRoute, RouteDestination.ViewItem(itemId)),
            navigator.shown,
        )
        assertEquals(
            listOf(RouteDestination.Home),
            navigator.state.backStacks.getValue(RouteDestination.Home).toList(),
        )

        navigator.goBack()
        assertEquals(listOf(PasswordHealthRoute), navigator.shown)
    }

    @Test
    fun `editing stacks on the item it edits, so back returns to it`() {
        val navigator = unlocked()
        val itemId = newItemId()
        navigator.showDetail(RouteDestination.ViewItem(itemId))

        navigator.openOnTopOfDetail(RouteDestination.EditItem(VaultItemType.Login, itemId))

        assertEquals(
            listOf(
                RouteDestination.Home,
                RouteDestination.ViewItem(itemId),
                RouteDestination.EditItem(VaultItemType.Login, itemId),
            ),
            navigator.shown,
        )

        navigator.goBack()
        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.ViewItem(itemId)),
            navigator.shown,
        )
    }

    @Test
    fun `closing the detail leaves the list, however deep the detail went`() {
        val navigator = unlocked()
        val itemId = newItemId()
        navigator.showDetail(RouteDestination.ViewItem(itemId))
        navigator.openOnTopOfDetail(RouteDestination.EditItem(VaultItemType.Login, itemId))

        navigator.closeDetail()

        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    @Test
    fun `a narrowing window drops a detail the list picked, but not a form`() {
        val navigator = unlocked()
        navigator.showDetail(RouteDestination.ViewItem(newItemId()))

        navigator.dropAutoSelectedDetail()
        assertEquals(listOf(RouteDestination.Home), navigator.shown)

        navigator.showDetail(RouteDestination.CreateItem(VaultItemType.Login))
        navigator.dropAutoSelectedDetail()

        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.CreateItem(VaultItemType.Login)),
            navigator.shown,
        )
    }

    @Test
    fun `a dialog over the detail leaves the pane reporting what it shows`() {
        val navigator = unlocked()
        val itemId = newItemId()
        navigator.showDetail(RouteDestination.ViewItem(itemId))

        navigator.navigate(RouteDestination.SelectItemType)

        // The list reads this to decide whether to pick a row itself. Reading nothing here makes
        // it pick one, and that lands on top of the dialog and closes it.
        assertEquals(RouteDestination.ViewItem(itemId), navigator.state.openDetail)
        assertEquals(
            listOf(
                RouteDestination.Home,
                RouteDestination.ViewItem(itemId),
                RouteDestination.SelectItemType,
            ),
            navigator.shown,
        )
    }

    @Test
    fun `back at the start route leaves the stack alone for the display to exit through`() {
        val navigator = unlocked()

        navigator.goBack()

        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    // ---- locking ----

    @Test
    fun `locking leaves every tab exactly as it was`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.navigate(RouteDestination.Home)
        val itemId = newItemId()
        navigator.showDetail(RouteDestination.ViewItem(itemId))

        navigator.lock()

        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.ViewItem(itemId)),
            navigator.state.backStacks.getValue(RouteDestination.Home).toList(),
        )
        assertEquals(
            listOf(SettingsRoute, ChangePasswordRoute),
            navigator.state.backStacks.getValue(SettingsRoute).toList(),
        )
    }

    @Test
    fun `locking pushes the gate without clearing what was already on the overlay`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))

        navigator.lock()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute()),
            navigator.shown,
        )
    }

    @Test
    fun `locking from a tab pushes the gate onto an otherwise empty overlay`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)

        navigator.lock()

        assertTrue(navigator.state.isOverlaid)
        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `locking is refused while first run is showing`() {
        val navigator = navigator(OnboardingRoute())

        navigator.lock()

        assertEquals(listOf(OnboardingRoute()), navigator.shown)
    }

    @Test
    fun `unlocking reveals the active tab exactly as it was`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.lock()

        navigator.unlock()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(listOf(SettingsRoute, ChangePasswordRoute), navigator.shown)
    }

    @Test
    fun `unlocking reveals a picker that was preserved under the gate`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
        navigator.lock()

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `back cannot pop the gate away, even over a picker underneath it`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
        navigator.lock()

        navigator.goBack()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute()),
            navigator.shown,
        )
    }

    @Test
    fun `a tab selected from outside the app waits behind the gate until the unlock`() {
        val navigator = navigator()

        navigator.selectBehindOverlay(PasswordHealthRoute)

        assertEquals(listOf(AuthRoute()), navigator.shown)

        navigator.unlock()

        assertEquals(listOf(PasswordHealthRoute), navigator.shown)
    }

    @Test
    fun `a tab selected from outside the app keeps the history that tab had`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.navigate(RouteDestination.Home)

        navigator.selectBehindOverlay(SettingsRoute)

        assertEquals(listOf(SettingsRoute, ChangePasswordRoute), navigator.shown)
    }

    @Test
    fun `a route that is not a tab is not selected from outside the app`() {
        val navigator = unlocked()

        navigator.selectBehindOverlay(ChangePasswordRoute)

        assertEquals(RouteDestination.Home, navigator.state.topLevelRoute)
    }

    @Test
    fun `the chrome still standing behind the gate cannot navigate anywhere`() {
        // The navigation bar animates out rather than disappearing, so it stays clickable for a
        // moment after the gate goes up. A tap landing then must not push over the gate.
        val navigator = unlocked()
        navigator.lock()

        navigator.navigate(SettingsRoute)
        navigator.navigate(RouteDestination.Home)

        assertEquals(listOf(AuthRoute()), navigator.shown)
        assertEquals(RouteDestination.Home, navigator.state.topLevelRoute)
    }

    @Test
    fun `the create button still standing behind the gate cannot open a detail`() {
        val navigator = unlocked()
        navigator.lock()

        navigator.showDetail(RouteDestination.CreateItem(VaultItemType.Login))
        navigator.openOnTopOfDetail(RouteDestination.ViewItem(newItemId()))

        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `a narrowing window drops the tab's auto-selected detail even behind the gate`() {
        // Rotating at the lock screen is ordinary now that the gate shows on every resume. The
        // overlay's top is the gate, never a detail, so reading it would drop nothing and leave the
        // tab holding a selection the user never made.
        val navigator = unlocked()
        navigator.showDetail(RouteDestination.ViewItem(newItemId()))
        navigator.lock()

        navigator.dropAutoSelectedDetail()

        assertEquals(
            listOf(RouteDestination.Home),
            navigator.state.backStacks.getValue(RouteDestination.Home).toList(),
        )
        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `a form is still left alone when the window narrows behind the gate`() {
        val navigator = unlocked()
        navigator.showDetail(RouteDestination.CreateItem(VaultItemType.Login))
        navigator.lock()

        navigator.dropAutoSelectedDetail()

        assertEquals(
            listOf(RouteDestination.Home, RouteDestination.CreateItem(VaultItemType.Login)),
            navigator.state.backStacks.getValue(RouteDestination.Home).toList(),
        )
    }

    @Test
    fun `the gate is not cleared away by a flow finishing underneath it`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
        navigator.lock()

        navigator.clearOverlay()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute()),
            navigator.shown,
        )
    }

    @Test
    fun `back works normally again once unlocked`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.lock()
        navigator.unlock()

        navigator.goBack()

        assertEquals(listOf(SettingsRoute), navigator.shown)
    }

    @Test
    fun `unlocking a cold start gate hands the window to the app proper`() {
        // The cold-start screen is on the overlay as the launch route, not because lock() gated
        // it - but it is an AuthRoute all the same, so unlock() pops it.
        val navigator = navigator()

        navigator.unlock()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    @Test
    fun `finishing first run hands the window to the app proper`() {
        // First run is not a gate, so unlock() would refuse it. It is cleared instead.
        val navigator = navigator(OnboardingRoute())

        navigator.finishFirstRun()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    @Test
    fun `a gate restored from saved state is not pushed a second time`() {
        val state = AppNavigationState(
            overlayStack = NavBackStack(AuthRoute()),
            topLevelRoute = mutableStateOf(RouteDestination.Home),
            backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
            waitingLinkTab = mutableStateOf(null),
        )
        val navigator = AppNavigator(state)

        navigator.lock()

        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `back still cannot pop a gate restored from saved state, even over a preserved picker`() {
        val state = AppNavigationState(
            overlayStack = NavBackStack(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute()),
            topLevelRoute = mutableStateOf(RouteDestination.Home),
            backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
            waitingLinkTab = mutableStateOf(null),
        )
        val navigator = AppNavigator(state)

        navigator.goBack()

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute()),
            navigator.shown,
        )
    }

    @Test
    fun `an import restored on the overlay does not block back the way a gate does`() {
        // Out of reach is not the same as back being forbidden: stepping from the import's
        // assign screen back to its picker is ordinary navigation.
        val state = AppNavigationState(
            overlayStack = NavBackStack(SelectItemForTotpRoute(DEEP_LINK_URI), TestAssignRoute),
            topLevelRoute = mutableStateOf(RouteDestination.Home),
            backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
            waitingLinkTab = mutableStateOf(null),
        )
        val navigator = AppNavigator(state)

        navigator.goBack()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    // ---- what the display is handed ----

    private val AppNavigator.displayed: List<NavKey>
        get() = state.visible(state.overlayStack.toList(), state.backStacks)

    @Test
    fun `a gate over a preserved picker is displayed alone, so nothing peeks out under it`() {
        // A back gesture previews the entry under the top one. Handing the display only the gate
        // leaves it nothing to preview, and back on the gate exits the app as on a cold start.
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
        navigator.lock()

        assertEquals(listOf(AuthRoute()), navigator.displayed)
    }

    @Test
    fun `a cold start gate is displayed alone`() {
        assertEquals(listOf(AuthRoute()), navigator().displayed)
    }

    @Test
    fun `an overlay flow without a gate is displayed whole, so back steps through it`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI))
        navigator.pushOntoOverlay(TestAssignRoute)

        assertEquals(
            listOf(SelectItemForTotpRoute(DEEP_LINK_URI), TestAssignRoute),
            navigator.displayed,
        )
    }

    @Test
    fun `without an overlay the active tab's stack is displayed`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)

        assertEquals(listOf(SettingsRoute, ChangePasswordRoute), navigator.displayed)
    }

    private fun unlocked(): AppNavigator = navigator().apply { unlock() }

    /** A cold start with [TOTP_LINK] and no session: the link waits under the gate or first run. */
    private fun linkLaunched(hasAccess: Boolean): AppNavigator =
        launched(launchNavigation(TOTP_LINK, hasAccess, isSessionActive = false))

    private companion object {
        val TOP_LEVEL_ROUTES: Set<NavKey> = linkedSetOf(
            RouteDestination.Home,
            PasswordHealthRoute,
            RouteDestination.Connectivity,
            SettingsRoute,
        )

        const val DEEP_LINK_URI =
            "otpauth://totp/GitHub:me@github.com?secret=JBSWY3DPEHPK3PXP&issuer=github.com"

        val TOTP_LINK = DeepLink(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), PendingLink.TotpImport)

        val INVITE_LINK = DeepLink(
            listOf(AccountRoute, ConnectServerRoute(invite = "keygo://invite?s=x&c=y")),
            PendingLink.ServerInvite,
        )

        /** An earlier link's destination, which a newer one replaces. */
        val OTHER_LINK_ROUTE = SelectItemForTotpRoute("otpauth://totp/Other?secret=ABC")
    }
}

/** Stands in for a destination pushed on top of the picker, without pulling in its screen. */
private object TestAssignRoute : NavKey
