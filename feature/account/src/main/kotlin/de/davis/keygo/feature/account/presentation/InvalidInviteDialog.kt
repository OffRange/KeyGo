package de.davis.keygo.feature.account.presentation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import de.davis.keygo.feature.account.R

@Composable
fun InvalidInviteDialog(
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
        title = { Text(text = stringResource(R.string.invite_scan_error_title)) },
        text = { Text(text = stringResource(R.string.invite_scan_error_not_an_invite)) },
    )
}

@Preview
@Composable
private fun InvalidInviteDialogPreview() {
    InvalidInviteDialog(onDismiss = {})
}
