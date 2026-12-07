package de.davis.keygo.feature.totp.domain.usecase

import de.davis.keygo.core.util.isSuccess
import de.davis.keygo.rust.totp.TotpService
import de.davis.keygo.rust.totp.getInfoFromUriWithResult
import org.koin.core.annotation.Single

/**
 * Whether an `otpauth://` uri parses into something the import can work with. Checked before the
 * unlock gate goes up, so a broken QR code is reported without asking the user to unlock for it.
 */
@Single
class IsReadableTotpUriUseCase(
    private val totpService: TotpService,
) {

    operator fun invoke(uri: String): Boolean =
        totpService.getInfoFromUriWithResult(uri).isSuccess()
}
