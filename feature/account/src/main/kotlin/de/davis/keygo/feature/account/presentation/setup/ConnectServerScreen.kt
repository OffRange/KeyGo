package de.davis.keygo.feature.account.presentation.setup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.davis.keygo.core.qr_scanner.presentation.QRScanner
import de.davis.keygo.core.util.presentation.ObserveAsEvents
import de.davis.keygo.feature.account.presentation.ConnectServerRoute
import de.davis.keygo.feature.account.presentation.setup.components.AlreadyConnectedDialog
import de.davis.keygo.feature.account.presentation.setup.components.InviteScanErrorDialog
import de.davis.keygo.feature.account.presentation.setup.model.ConnectServerEvent
import de.davis.keygo.feature.account.presentation.setup.model.ConnectServerUiEvent
import de.davis.keygo.feature.account.presentation.setup.transformation.rememberUsernameInputTransformation
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun ConnectServerScreen(
    route: ConnectServerRoute,
    navigateUp: () -> Unit,
) {
    val viewModel = koinViewModel<ConnectServerViewModel> { parametersOf(route) }
    val state by viewModel.state.collectAsStateWithLifecycle()

    ObserveAsEvents(flow = viewModel.event) {
        when (it) {
            ConnectServerEvent.AccountCreated,
            ConnectServerEvent.SignedIn,
            ConnectServerEvent.LeaveAlreadyConnected -> navigateUp()
        }
    }

    // Injected here rather than in the content, so the previewable composables below stay free
    // of Koin and need no fakes.
    ConnectServerContent(
        state = state,
        usernameInputTransformation = rememberUsernameInputTransformation(),
        onEvent = viewModel::onEvent,
        navigateUp = navigateUp,
    )

    if (state.scanInvite) QRScanner(
        onClose = { viewModel.onEvent(ConnectServerUiEvent.CloseScan) },
        success = { viewModel.onEvent(ConnectServerUiEvent.CodesScanned(it)) },
    )

    state.inviteScanError?.let {
        InviteScanErrorDialog(
            error = it,
            onDismiss = { viewModel.onEvent(ConnectServerUiEvent.CloseScan) },
        )
    }

    state.alreadyConnectedTo?.let {
        AlreadyConnectedDialog(
            server = it,
            onDismiss = { viewModel.onEvent(ConnectServerUiEvent.DismissAlreadyConnected) },
        )
    }
}
