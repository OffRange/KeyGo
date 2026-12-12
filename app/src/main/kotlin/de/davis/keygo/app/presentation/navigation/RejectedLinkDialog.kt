package de.davis.keygo.app.presentation.navigation

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.davis.keygo.core.ui.navigation.LinkRejection
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.account.presentation.InvalidInviteDialog
import de.davis.keygo.feature.totp.presentation.component.TotpParseErrorDialog

/** Reports a link that could not be read, in the words of the feature it was meant for. */
@Composable
fun RejectedLinkDialog(
    pending: PendingLink,
    rejection: LinkRejection?,
    onDismiss: () -> Unit,
) {
    when (pending) {
        PendingLink.TotpImport -> TotpParseErrorDialog(
            onDismiss = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            onDismissRequest = onDismiss,
        )

        PendingLink.ServerInvite -> InvalidInviteDialog(rejection = rejection, onDismiss = onDismiss)
    }
}
