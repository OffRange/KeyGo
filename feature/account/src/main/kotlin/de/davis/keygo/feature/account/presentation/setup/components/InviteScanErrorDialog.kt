package de.davis.keygo.feature.account.presentation.setup.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.sync.presentation.messageRes
import de.davis.keygo.feature.account.R
import de.davis.keygo.feature.account.domain.model.InviteError
import de.davis.keygo.rust.invite.InviteLinkError
import de.davisalessandro.keygo.rust.InviteLink

@Composable
internal fun InviteScanErrorDialog(
    error: InviteError,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.invite_scan_error_dismiss))
            }
        },
        modifier = modifier,
        title = { Text(text = stringResource(error.titleRes)) },
        text = { Text(text = error.message()) },
    )
}

private val InviteError.titleRes: Int
    get() = when (this) {
        is InviteError.Invalid -> R.string.invite_scan_error_title
        is InviteError.Unreachable -> R.string.invite_scan_error_unreachable_title
    }

@Composable
private fun InviteError.message(): String = when (this) {
    is InviteError.Invalid -> stringResource(error.messageRes)
    is InviteError.Unreachable -> stringResource(
        R.string.invite_scan_error_unreachable,
        stringResource(error.messageRes),
    )
}

private val InviteLinkError.messageRes: Int
    get() = when (this) {
        InviteLinkError.NotAnInvite -> R.string.invite_scan_error_not_an_invite
        InviteLinkError.InvalidServer -> R.string.invite_scan_error_invalid_server
        InviteLinkError.InvalidCode -> R.string.invite_scan_error_invalid_code
    }

@Preview
@Composable
private fun InviteScanErrorDialogPreview() {
    InviteScanErrorDialog(
        error = InviteError.Invalid(InviteLinkError.NotAnInvite),
        onDismiss = {},
    )
}

@Preview
@Composable
private fun InviteScanErrorDialogUnreachablePreview() {
    InviteScanErrorDialog(
        error = InviteError.Unreachable(
            error = SyncError.Network(NetworkFailure.Timeout),
            invite = InviteLink(serverUrl = "https://vault.example.org", code = "7KQ2M9XD4HPA"),
        ),
        onDismiss = {},
    )
}
