package de.davis.keygo.feature.account.presentation.setup.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import de.davis.keygo.feature.account.R

@Composable
internal fun InviteNoticeDialog(
    title: String,
    text: String,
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
        title = { Text(text = title) },
        text = { Text(text = text) },
    )
}
