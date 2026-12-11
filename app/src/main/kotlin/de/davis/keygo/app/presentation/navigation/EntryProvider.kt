package de.davis.keygo.app.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.scene.DialogSceneStrategy
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import de.davis.keygo.R
import de.davis.keygo.core.presentation.model.RouteDestination
import de.davis.keygo.dashboard.presentation.dashboardEntries
import de.davis.keygo.feature.account.presentation.AccountRoute
import de.davis.keygo.feature.account.presentation.ChangePasswordRoute
import de.davis.keygo.feature.account.presentation.DevicesRoute
import de.davis.keygo.feature.account.presentation.accountEntries
import de.davis.keygo.feature.auth.presentation.authEntries
import de.davis.keygo.feature.backup.presentation.BackupHubRoute
import de.davis.keygo.feature.backup.presentation.backupEntries
import de.davis.keygo.feature.item.create.presentation.totp.AssignTotpRoute
import de.davis.keygo.feature.item.create.presentation.totp.assignTotpEntries
import de.davis.keygo.feature.onboarding.presentation.onboardingEntries
import de.davis.keygo.feature.password_health.presentation.component.PasswordHealthDetailPlaceholder
import de.davis.keygo.feature.password_health.presentation.passwordHealthEntries
import de.davis.keygo.feature.settings.presentation.settingsEntries
import de.davis.keygo.feature.totp.presentation.selectItemForTotpEntries
import de.davis.keygo.item.dialog.SelectItemContent

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun keyGoEntryProvider(navigator: AppNavigator): (NavKey) -> NavEntry<NavKey> {
    return entryProvider {
        selectItemForTotpEntries(
            metadata = WindowOwning,
            onItemSelected = { totpUri, itemId ->
                navigator.navigate(AssignTotpRoute(totpUri, itemId.toString()))
            },
            onCreateNew = { totpUri -> navigator.navigate(AssignTotpRoute(totpUri)) },
            // A backstop: the link's matcher rejects an unreadable one before the gate. Shown
            // after the unlock, so the user lands in the app rather than leaving it.
            onRejected = { navigator.clearOverlay() },
        )

        assignTotpEntries(
            metadata = WindowOwning,
            onImportFinished = { navigator.clearOverlay() },
            navigateUp = { navigator.goBack() },
        )

        authEntries(
            metadata = WindowOwning,
            pendingLink = { navigator.state.pendingLink?.pending },
            onSuccess = { navigator.unlock() },
        )

        onboardingEntries(
            metadata = WindowOwning,
            pendingLink = { navigator.state.pendingLink?.pending },
            onSuccess = { navigator.finishFirstRun() },
        )

        dashboardEntries(navigator = navigator)

        entry<RouteDestination.SelectItemType>(
            // The sheet sits over the dashboard, which keeps its shell while the sheet is open.
            metadata = DialogSceneStrategy.dialog() + appShell(ShellVisibility.Always),
        ) {
            SelectItemContent(
                onSelect = { type ->
                    navigator.goBack()
                    navigator.showDetail(RouteDestination.CreateItem(type))
                },
            )
        }

        settingsEntries(
            metadata = NavigationOnly,
            onShowLibraries = { navigator.navigate(RouteDestination.Libraries) },
            onOpenBackup = { navigator.navigate(BackupHubRoute) },
            onOpenAccount = { navigator.navigate(AccountRoute) },
        )

        accountEntries(
            metadata = WindowOwning,
            onOpenChangePassword = { navigator.navigate(ChangePasswordRoute) },
            onOpenConnectServer = { navigator.navigate(it) },
            onOpenDevices = { navigator.navigate(DevicesRoute) },
            navigateUp = { navigator.goBack() },
        )

        backupEntries(
            metadata = WindowOwning,
            navigateToDestination = { navigator.navigate(it) },
            navigateUp = { navigator.goBack() },
        )

        entry<RouteDestination.Connectivity>(metadata = NavigationOnly) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(id = R.string.coming_soon),
                    style = MaterialTheme.typography.displaySmall,
                )
            }
        }

        entry<RouteDestination.Libraries>(metadata = WindowOwning) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
            ) { innerPadding ->
                val libs by produceLibraries()
                LibrariesContainer(
                    libraries = libs,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = innerPadding,
                )
            }
        }

        passwordHealthEntries(
            metadata = ListDetailSceneStrategy.listPane(
                detailPlaceholder = { PasswordHealthDetailPlaceholder() },
            ) + NavigationOnly,
            openItemId = (navigator.state.openDetail as? RouteDestination.ViewItem)?.id,
            openItem = { itemId -> navigator.showDetail(RouteDestination.ViewItem(itemId)) },
        )
    }
}
