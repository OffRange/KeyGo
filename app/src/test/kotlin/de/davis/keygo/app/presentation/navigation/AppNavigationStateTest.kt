package de.davis.keygo.app.presentation.navigation

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.account.presentation.AccountRoute
import de.davis.keygo.feature.auth.presentation.AuthRoute
import de.davis.keygo.feature.password_health.presentation.PasswordHealthRoute
import de.davis.keygo.feature.settings.presentation.SettingsRoute
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppNavigationStateTest {

    @Test
    fun `a saved navigation comes back as it was, waiting link included`() {
        val state = AppNavigationState(
            overlayStack = NavBackStack(AuthRoute(showBiometricPromptIfPossible = false)),
            topLevelRoute = SettingsRoute,
            backStacks = TABS.associateWith { NavBackStack<NavKey>(it) },
        ).apply {
            backStacks.getValue(SettingsRoute).add(AccountRoute)
            pendingLink = DeepLink(listOf(SettingsRoute, AccountRoute), PendingLink.ServerInvite)
        }

        val restored = decodeFromSavedState(
            AppNavigationState.Serializer,
            encodeToSavedState(AppNavigationState.Serializer, state),
        )

        assertEquals(state.overlayStack.toList(), restored.overlayStack.toList())
        assertEquals(SettingsRoute, restored.topLevelRoute)
        assertEquals(
            state.backStacks.mapValues { it.value.toList() },
            restored.backStacks.mapValues { it.value.toList() },
        )
        assertEquals(state.pendingLink, restored.pendingLink)
        assertEquals(PendingLink.ServerInvite, restored.pendingLinkKind)
    }

    private companion object {
        val TABS: Set<NavKey> = linkedSetOf(RouteDestination.Home, PasswordHealthRoute, SettingsRoute)
    }
}
