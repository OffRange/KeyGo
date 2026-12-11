package de.davis.keygo.feature.account.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.feature.account.presentation.changepassword.ChangePasswordScreen
import de.davis.keygo.feature.account.presentation.devices.DevicesScreen
import de.davis.keygo.feature.account.presentation.setup.ConnectServerScreen
import kotlinx.serialization.Serializable

@Serializable
object AccountRoute : NavKey

@Serializable
object ChangePasswordRoute : NavKey

@Serializable
data class ConnectServerRoute(
    val scanInvite: Boolean = false,
    val invite: String? = null,
) : NavKey {
    override fun toString() =
        "ConnectServerRoute(scanInvite=$scanInvite, invite=${if (invite == null) "null" else "<redacted>"})"

    // Navigation derives its default key from toString(), which hides the invite, so two
    // different invites would share a ViewModel. A hash tells them apart without the code.
    internal fun contentKey(): Any = "ConnectServerRoute:$scanInvite:${invite?.hashCode()}"
}

@Serializable
object DevicesRoute : NavKey

fun EntryProviderScope<NavKey>.accountEntries(
    metadata: Map<String, Any> = emptyMap(),
    onOpenChangePassword: () -> Unit,
    onOpenConnectServer: (ConnectServerRoute) -> Unit,
    onOpenDevices: () -> Unit,
    navigateUp: () -> Unit,
) {
    entry<AccountRoute>(metadata = metadata) {
        AccountScreen(
            navigateUp = navigateUp,
            onOpenChangePassword = onOpenChangePassword,
            onOpenConnectServer = onOpenConnectServer,
            onOpenDevices = onOpenDevices,
        )
    }

    entry<ChangePasswordRoute>(metadata = metadata) {
        ChangePasswordScreen(onUp = navigateUp)
    }

    entry<ConnectServerRoute>(
        metadata = metadata,
        clazzContentKey = { it.contentKey() },
    ) { route ->
        ConnectServerScreen(route = route, navigateUp = navigateUp)
    }

    entry<DevicesRoute>(metadata = metadata) {
        DevicesScreen(navigateUp = navigateUp)
    }
}
