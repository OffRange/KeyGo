package de.davis.keygo.app.presentation.navigation

import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.totp.domain.usecase.IsReadableTotpUriUseCase
import de.davis.keygo.feature.totp.presentation.SelectItemForTotpRoute
import de.davis.keygo.rust.FakeTotpService
import de.davisalessandro.keygo.rust.Algorithm
import de.davisalessandro.keygo.rust.TotpInfo
import kotlin.test.Test
import kotlin.test.assertEquals

/** A link is read before the gate goes up, so a broken one never asks the user to unlock. */
class DeepLinkCheckerTest {

    private val totpService = FakeTotpService()
    private val checker = DeepLinkChecker(IsReadableTotpUriUseCase(totpService))

    private val totpLink =
        DeepLink(SelectItemForTotpRoute("otpauth://totp/Example?secret=ABC"), PendingLink.TotpImport)

    @Test
    fun `a readable otpauth link is accepted as it is`() {
        totpService.infoFromUriResult = TotpInfo(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "Example",
            accountName = "me@example.com",
            algorithm = Algorithm.SHA1,
            digits = 6,
            period = 30,
        )

        assertEquals(CheckedLink.Accepted(totpLink), checker.check(totpLink))
    }

    @Test
    fun `an unreadable otpauth link is rejected under its own kind`() {
        totpService.infoFromUriResult = null

        assertEquals(CheckedLink.Rejected(PendingLink.TotpImport), checker.check(totpLink))
    }
}
