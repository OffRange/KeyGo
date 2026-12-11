package de.davis.keygo.feature.account.presentation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import de.davis.keygo.core.ui.navigation.LinkRejection
import de.davis.keygo.feature.account.R
import de.davis.keygo.rust.invite.InviteLinkError

/** Why an invite link could not be read, as the parser said. */
internal data class InvalidInviteLink(val error: InviteLinkError) : LinkRejection

/** Reports an invite link that could not be read. Worded for a tapped link, not a scanned code. */
@Composable
fun InvalidInviteDialog(
    rejection: LinkRejection?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = (rejection as? InvalidInviteLink)?.error ?: InviteLinkError.NotAnInvite
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.invite_scan_error_dismiss))
            }
        },
        modifier = modifier,
        title = { Text(text = stringResource(R.string.invite_link_error_title)) },
        text = { Text(text = stringResource(error.linkMessageRes)) },
    )
}

private val InviteLinkError.linkMessageRes: Int
    get() = when (this) {
        InviteLinkError.NotAnInvite -> R.string.invite_link_error_incomplete
        InviteLinkError.InvalidServer -> R.string.invite_scan_error_invalid_server
        InviteLinkError.InvalidCode -> R.string.invite_link_error_invalid_code
    }

@Preview
@Composable
private fun InvalidInviteDialogPreview() {
    InvalidInviteDialog(rejection = InvalidInviteLink(InviteLinkError.InvalidCode), onDismiss = {})
}
