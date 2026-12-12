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
import de.davis.keygo.feature.account.presentation.setup.model.InviteScan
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
    if (state.inviteScan == InviteScan.Applying) CheckingInviteContent(navigateUp = navigateUp)
    else ConnectServerContent(
        state = state,
        usernameInputTransformation = rememberUsernameInputTransformation(),
        onEvent = viewModel::onEvent,
        navigateUp = navigateUp,
    )

    when (val scan = state.inviteScan) {
        InviteScan.Closed, InviteScan.Applying -> Unit

        InviteScan.Scanning -> QRScanner(
            onClose = { viewModel.onEvent(ConnectServerUiEvent.CloseScan) },
            success = { viewModel.onEvent(ConnectServerUiEvent.CodesScanned(it)) },
        )

        is InviteScan.Failed -> InviteScanErrorDialog(
            error = scan.error,
            onDismiss = { viewModel.onEvent(ConnectServerUiEvent.CloseScan) },
        )

        is InviteScan.AlreadyConnected -> AlreadyConnectedDialog(
            server = scan.authority,
            onDismiss = { viewModel.onEvent(ConnectServerUiEvent.DismissAlreadyConnected) },
        )
    }
}
