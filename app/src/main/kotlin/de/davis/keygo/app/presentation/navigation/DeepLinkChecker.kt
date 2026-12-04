package de.davis.keygo.app.presentation.navigation

import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.totp.domain.usecase.IsReadableTotpUriUseCase
import de.davis.keygo.feature.totp.presentation.SelectItemForTotpRoute
import org.koin.core.annotation.Factory

/**
 * Reads a link's content before the gate goes up, so a broken one is reported without asking the
 * user to unlock for nothing. The `when` is exhaustive over [PendingLink], so a new kind of link
 * cannot be registered without saying how it is checked.
 */
@Factory
class DeepLinkChecker(
    private val isReadableTotpUri: IsReadableTotpUriUseCase,
) {

    fun isReadable(link: DeepLink): Boolean = when (link.pending) {
        PendingLink.TotpImport -> (link.destination as? SelectItemForTotpRoute)
            ?.let { isReadableTotpUri(it.totpUri) } == true
    }
}
