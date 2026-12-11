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

    private fun state(vararg overlay: NavKey) = AppNavigationState(
        overlayStack = NavBackStack(*overlay),
        topLevelRoute = mutableStateOf(RouteDestination.Home),
        backStacks = TOP_LEVEL_ROUTES.associateWith { NavBackStack<NavKey>(it) },
        pendingLinkStack = NavBackStack<NavKey>(),
        pendingLinkKind = mutableStateOf(null),
    )

    /** A navigator whose overlay starts as [overlay], bottom first; a cold start gate by default. */
    private fun navigator(vararg overlay: NavKey): AppNavigator =
        AppNavigator(if (overlay.isEmpty()) state(AuthRoute()) else state(*overlay))

    private fun launched(link: DeepLink?, hasAccess: Boolean, isSessionActive: Boolean = false) =
        AppNavigator(state()).apply { launch(link, hasAccess, isSessionActive) }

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
        val navigator = launched(TOTP_LINK, hasAccess = true)

        assertEquals(listOf(AuthRoute()), navigator.state.overlayStack.toList())
        assertEquals(TOTP_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `a link opened without an account waits under first run`() {
        val navigator = launched(TOTP_LINK, hasAccess = false)

        assertEquals(listOf(OnboardingRoute()), navigator.state.overlayStack.toList())
        assertEquals(TOTP_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `a link opened under a live session goes straight to its destination`() {
        val navigator = launched(TOTP_LINK, hasAccess = true, isSessionActive = true)

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
        assertEquals(null, navigator.state.pendingLink)
    }

    @Test
    fun `a plain launch under a live session still opens on the gate`() {
        assertEquals(listOf(AuthRoute()), launched(null, hasAccess = true, isSessionActive = true).shown)
    }

    @Test
    fun `a plain launch opens on the gate alone`() {
        assertEquals(listOf(AuthRoute()), launched(null, hasAccess = true).shown)
        assertEquals(listOf(OnboardingRoute()), launched(null, hasAccess = false).shown)
    }

    @Test
    fun `a link waiting under the gate is not displayed until the unlock`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)

        assertEquals(listOf(AuthRoute()), navigator.displayed)

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.displayed)
    }

    @Test
    fun `unlock empties the slot`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)

        navigator.unlock()

        assertEquals(null, navigator.state.pendingLink)
    }

    @Test
    fun `unlocking with nothing waiting changes nothing under the gate`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute())

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `the slot round-trips a link`() {
        val state = state()

        state.pendingLink = INVITE_LINK
        assertEquals(INVITE_LINK, state.pendingLink)

        state.pendingLink = null
        assertEquals(null, state.pendingLink)
        assertTrue(state.pendingLinkStack.isEmpty())
    }

    @Test
    fun `back on a link's gate cannot reach the link`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)

        navigator.goBack()

        assertEquals(listOf(AuthRoute()), navigator.shown)
        assertEquals(TOTP_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `a link's gate is not gated a second time when the session is still ended`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)

        navigator.lock()

        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `finishing first run reveals the link that waited under it`() {
        val navigator = launched(TOTP_LINK, hasAccess = false)

        navigator.finishFirstRun()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `first run holding back a link is displayed alone, so nothing peeks out under it`() {
        val navigator = launched(TOTP_LINK, hasAccess = false)

        assertEquals(listOf(OnboardingRoute()), navigator.displayed)
    }

    @Test
    fun `back on first run cannot skip it to reach the link`() {
        // Welcome hands back to the display. Skipping first run here would land a user who has no
        // account yet on the picker, and the lock would then ask them to unlock an account that
        // does not exist.
        val navigator = launched(TOTP_LINK, hasAccess = false)

        navigator.goBack()

        assertEquals(listOf(OnboardingRoute()), navigator.shown)
        assertEquals(TOTP_LINK, navigator.state.pendingLink)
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

        assertEquals(listOf(AuthRoute()), navigator.displayed)
        assertEquals(TOTP_LINK, navigator.state.pendingLink)

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving during an earlier link's flow replaces it under a fresh gate`() {
        val navigator = navigator(OTHER_LINK_ROUTE, TestAssignRoute)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute()), navigator.displayed)

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving during an earlier link's flow under a live session replaces it`() {
        val navigator = navigator(OTHER_LINK_ROUTE)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a second link under the gate replaces the one already waiting`() {
        val navigator = launched(OTHER_LINK, hasAccess = true)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(TOTP_LINK, navigator.state.pendingLink)

        navigator.unlock()
        navigator.goBack()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving while the gate is up waits for it, without a second gate`() {
        val navigator = navigator()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute()), navigator.state.overlayStack.toList())

        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
    }

    @Test
    fun `a link arriving during first run waits for it`() {
        val navigator = navigator(OnboardingRoute())

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(listOf(OnboardingRoute()), navigator.state.overlayStack.toList())
        assertEquals(TOTP_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `the newest link is the one that waits`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)

        assertEquals(TOTP_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `back from a revealed link leaves the app instead of reaching the gate it waited under`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)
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
    fun `an invite at launch waits in the slot under the gate`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)

        assertEquals(listOf(AuthRoute()), navigator.state.overlayStack.toList())
        assertEquals(INVITE_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `an invite at launch without an account waits under first run`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)

        assertEquals(listOf(OnboardingRoute()), navigator.state.overlayStack.toList())
        assertEquals(INVITE_LINK, navigator.state.pendingLink)
    }

    @Test
    fun `an invite at launch under a live session opens in its tab at once`() {
        val navigator = launched(INVITE_LINK, hasAccess = true, isSessionActive = true)

        assertEquals(null, navigator.state.pendingLink)
        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `the gate keeps the invite out of every tab until unlock`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)

        assertEquals(listOf(AuthRoute()), navigator.displayed)
        assertEquals(RouteDestination.Home, navigator.state.topLevelRoute)
        assertEquals(listOf(SettingsRoute), navigator.settingsTab)

        navigator.unlock()

        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `first run keeps the invite waiting until it finishes`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)

        assertEquals(listOf(OnboardingRoute()), navigator.displayed)

        navigator.goBack()
        navigator.finishFirstRun()

        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `back from the invite walks up to settings`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)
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
        assertEquals(INVITE_TAB, navigator.shown)
    }

    @Test
    fun `an invite arriving under a live session replaces what the tab held`() {
        val navigator = unlocked()
        navigator.navigate(SettingsRoute)
        navigator.navigate(ChangePasswordRoute)
        navigator.navigate(RouteDestination.Home)

        navigator.openDeepLink(INVITE_LINK, isSessionActive = true)

        assertEquals(SettingsRoute, navigator.state.topLevelRoute)
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `an invite arriving after the session ended is gated`() {
        val navigator = unlocked()

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute()), navigator.displayed)
        assertEquals(listOf(SettingsRoute), navigator.settingsTab)
        assertEquals(INVITE_LINK, navigator.state.pendingLink)

        navigator.goBack()
        navigator.lock()
        assertEquals(listOf(AuthRoute()), navigator.displayed)

        navigator.unlock()
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `an invite arriving under the gate waits for it`() {
        val navigator = navigator()

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(AuthRoute()), navigator.state.overlayStack.toList())
        assertEquals(INVITE_LINK, navigator.state.pendingLink)

        navigator.unlock()

        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `an invite arriving under the gate drops an earlier link's flow`() {
        val navigator = navigator(OTHER_LINK_ROUTE, AuthRoute())

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)
        navigator.unlock()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `an invite arriving during first run waits for it`() {
        val navigator = navigator(OnboardingRoute())

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        assertEquals(listOf(OnboardingRoute()), navigator.displayed)
        assertEquals(RouteDestination.Home, navigator.state.topLevelRoute)
        assertEquals(INVITE_LINK, navigator.state.pendingLink)
    }

    // ---- a newer link replaces a waiting invite ----

    @Test
    fun `an import arriving under the gate replaces a waiting invite`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)
        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
        assertEquals(listOf(SettingsRoute), navigator.settingsTab)

        navigator.clearOverlay()

        assertEquals(listOf(RouteDestination.Home), navigator.shown)
    }

    @Test
    fun `an import arriving during first run replaces a waiting invite`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)
        navigator.finishFirstRun()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
        assertEquals(listOf(SettingsRoute), navigator.settingsTab)
    }

    @Test
    fun `an invite arriving under the gate replaces a waiting import`() {
        val navigator = launched(TOTP_LINK, hasAccess = true)

        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)
        navigator.unlock()

        assertFalse(navigator.state.isOverlaid)
        assertEquals(INVITE_TAB, navigator.displayed)
    }

    @Test
    fun `an import replaces an invite that arrived with a fresh gate`() {
        val navigator = unlocked()
        navigator.openDeepLink(INVITE_LINK, isSessionActive = false)

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)
        navigator.unlock()

        assertEquals(listOf(SelectItemForTotpRoute(DEEP_LINK_URI)), navigator.shown)
        assertEquals(listOf(SettingsRoute), navigator.settingsTab)
    }

    @Test
    fun `a link after unlock leaves an earlier invite flow alone`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)
        navigator.unlock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(INVITE_TAB, navigator.settingsTab)
    }

    @Test
    fun `a link under a later gate leaves an invite the user already saw`() {
        val navigator = launched(INVITE_LINK, hasAccess = true)
        navigator.unlock()
        navigator.lock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)
        navigator.unlock()

        assertEquals(INVITE_TAB, navigator.settingsTab)
    }

    @Test
    fun `finishing first run ends the wait`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)
        navigator.finishFirstRun()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = true)

        assertEquals(INVITE_TAB, navigator.settingsTab)
    }

    @Test
    fun `a link under a gate after first run leaves an invite the user already saw`() {
        val navigator = launched(INVITE_LINK, hasAccess = false)
        navigator.finishFirstRun()
        navigator.lock()

        navigator.openDeepLink(TOTP_LINK, isSessionActive = false)
        navigator.unlock()

        assertEquals(INVITE_TAB, navigator.settingsTab)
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
            navigator.settingsTab,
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
        val navigator = navigator(AuthRoute())

        navigator.lock()

        assertEquals(listOf(AuthRoute()), navigator.shown)
    }

    @Test
    fun `back still cannot pop a gate restored from saved state, even over a preserved picker`() {
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI), AuthRoute())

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
        val navigator = navigator(SelectItemForTotpRoute(DEEP_LINK_URI), TestAssignRoute)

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

    private val AppNavigator.settingsTab: List<NavKey>
        get() = state.backStacks.getValue(SettingsRoute).toList()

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

        val INVITE_TAB = listOf(SettingsRoute) + INVITE_LINK.backStack

        /** An earlier link's destination, which a newer one replaces. */
        val OTHER_LINK_ROUTE = SelectItemForTotpRoute("otpauth://totp/Other?secret=ABC")

        val OTHER_LINK = DeepLink(listOf(OTHER_LINK_ROUTE), PendingLink.TotpImport)
    }
}

/** Stands in for a destination pushed on top of the picker, without pulling in its screen. */
private object TestAssignRoute : NavKey
