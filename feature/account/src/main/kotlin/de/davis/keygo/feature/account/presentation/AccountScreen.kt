package de.davis.keygo.feature.account.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.davis.keygo.core.qr_scanner.presentation.RequestCameraPermission
import de.davis.keygo.core.util.presentation.ObserveAsEvents
import de.davis.keygo.feature.account.presentation.models.AccountEvent
import de.davis.keygo.feature.account.presentation.models.AccountUiEvent
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun AccountScreen(
    onOpenChangePassword: () -> Unit,
    onOpenConnectServer: (ConnectServerRoute) -> Unit,
    onOpenDevices: () -> Unit,
    navigateUp: () -> Unit,
) {
    val viewModel = koinViewModel<AccountViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    ObserveAsEvents(flow = viewModel.event) {
        when (it) {
            AccountEvent.NavigateToChangePassword -> onOpenChangePassword()
            is AccountEvent.NavigateToConnectServer ->
                onOpenConnectServer(ConnectServerRoute(scanInvite = it.scanInvite))

            AccountEvent.NavigateToDevices -> onOpenDevices()
            AccountEvent.NavigateBack -> navigateUp()
        }
    }

    AccountContent(
        state = state,
        deleteAccountPassword = viewModel.deleteAccountPassword,
        onEvent = viewModel::onEvent,
    )

    if (state.requestingCameraPermission) RequestCameraPermission(
        onGranted = { viewModel.onEvent(AccountUiEvent.OnCameraGranted) },
        onDenied = { viewModel.onEvent(AccountUiEvent.OnCameraDenied) },
    )
}
