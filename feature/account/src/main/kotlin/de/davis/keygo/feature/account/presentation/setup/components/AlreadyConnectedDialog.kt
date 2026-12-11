package de.davis.keygo.feature.account.presentation.setup.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import de.davis.keygo.feature.account.R

@Composable
internal fun AlreadyConnectedDialog(
    server: String,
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
        title = { Text(text = stringResource(R.string.invite_already_connected_title)) },
        text = { Text(text = stringResource(R.string.invite_already_connected_text, server)) },
    )
}

@Preview
@Composable
private fun AlreadyConnectedDialogPreview() {
    AlreadyConnectedDialog(server = "home.example.net", onDismiss = {})
}
