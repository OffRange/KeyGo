package de.davis.keygo.feature.account.presentation.setup.components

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
    InviteNoticeDialog(
        title = stringResource(R.string.invite_already_connected_title),
        text = stringResource(R.string.invite_already_connected_text, server),
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun AlreadyConnectedDialogPreview() {
    AlreadyConnectedDialog(server = "home.example.net", onDismiss = {})
}
