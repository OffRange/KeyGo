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

    entry<ConnectServerRoute>(metadata = metadata) { route ->
        ConnectServerScreen(route = route, navigateUp = navigateUp)
    }

    entry<DevicesRoute>(metadata = metadata) {
        DevicesScreen(navigateUp = navigateUp)
    }
}
