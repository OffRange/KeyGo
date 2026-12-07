package de.davis.keygo.feature.totp.presentation

import androidx.core.net.toUri
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.totp.domain.usecase.IsReadableTotpUriUseCase
import de.davis.keygo.rust.FakeTotpService
import de.davisalessandro.keygo.rust.Algorithm
import de.davisalessandro.keygo.rust.TotpInfo
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An `otpauth://` link has to reach the import picker whole: label and query parameters intact. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TotpImportDeepLinkMatcherTest {

    private val totpService = FakeTotpService()
    private val matcher = TotpImportDeepLinkMatcher(IsReadableTotpUriUseCase(totpService))

    private fun match(uri: String): SelectItemForTotpRoute? =
        matcher.match(DeepLinkRequest(uri.toUri()))?.key as SelectItemForTotpRoute?

    @Test
    fun `a single query parameter round trips`() {
        val key = assertNotNull(match("otpauth://totp/Example:me@example.com?secret=ABC"))

        assertEquals("otpauth://totp/Example:me@example.com?secret=ABC", key.totpUri)
    }

    @Test
    fun `every query parameter survives, not just the ones we know about`() {
        val key = assertNotNull(match(DEEP_LINK_URI))

        assertEquals(DEEP_LINK_URI, key.totpUri)
    }

    /**
     * The label is carried exactly as it arrived, because the parser this is handed to decodes
     * each half of it once itself. Decoding here as well would decode it twice.
     */
    @Test
    fun `a percent encoded label is passed on still encoded`() {
        val key = assertNotNull(match("otpauth://totp/GitHub%3Ame%40github.com?secret=ABC"))

        assertEquals("otpauth://totp/GitHub%3Ame%40github.com?secret=ABC", key.totpUri)
    }

    /**
     * Pins the bug: reading the decoded label put a real "#" back into the uri, which cut the
     * query off as a fragment and left the import with no secret at all.
     */
    @Test
    fun `an escaped delimiter stays escaped instead of becoming a real one`() {
        val key = assertNotNull(match("otpauth://totp/Acme%23EU:me@acme.com?secret=ABC"))

        assertEquals("otpauth://totp/Acme%23EU:me@acme.com?secret=ABC", key.totpUri)
    }

    @Test
    fun `an escaped ampersand in a query value does not split the query`() {
        val key = assertNotNull(match("otpauth://totp/Example?secret=ABC&issuer=A%26B"))

        assertEquals("otpauth://totp/Example?secret=ABC&issuer=A%26B", key.totpUri)
    }

    /** A bare "+" is a space to the parser, so one that arrived escaped has to stay escaped. */
    @Test
    fun `an escaped plus in a query value does not become a space`() {
        val key = assertNotNull(match("otpauth://totp/Example?secret=ABC&issuer=A%2BB"))

        assertEquals("otpauth://totp/Example?secret=ABC&issuer=A%2BB", key.totpUri)
    }

    /**
     * An incomplete link still matches, carrying the link as it arrived, so the app's check reports
     * it instead of the app opening as if nothing was sent.
     */
    @Test
    fun `a link with no query is passed on as it arrived, to be rejected`() {
        val key = assertNotNull(match("otpauth://totp/Example:me@example.com"))

        assertEquals("otpauth://totp/Example:me@example.com", key.totpUri)
    }

    @Test
    fun `a link with no label is passed on as it arrived, to be rejected`() {
        val key = assertNotNull(match("otpauth://totp?secret=ABC"))

        assertEquals("otpauth://totp?secret=ABC", key.totpUri)
    }

    @Test
    fun `the scheme and host are matched without regard to case`() {
        val key = assertNotNull(match("OTPAUTH://TOTP/Example?secret=ABC"))

        assertEquals("otpauth://totp/Example?secret=ABC", key.totpUri)
    }

    @Test
    fun `links that are not ours do not match`() {
        assertNull(match("https://example.com/totp/Example?secret=ABC"))
        assertNull(match("otpauth://hotp/Example?secret=ABC&counter=1"))
    }

    @Test
    fun `a link the parser reads is matched as a readable import`() {
        totpService.infoFromUriResult = TOTP_INFO

        val match = assertNotNull(matcher.match(DeepLinkRequest(DEEP_LINK_URI.toUri())))

        assertTrue(match.isReadable)
        assertEquals(PendingLink.TotpImport, match.kind)
    }

    /** Still a match, so the app reports it as a broken import rather than opening as normal. */
    @Test
    fun `a link the parser rejects is matched as unreadable`() {
        totpService.infoFromUriResult = null

        val match = assertNotNull(matcher.match(DeepLinkRequest(DEEP_LINK_URI.toUri())))

        assertFalse(match.isReadable)
        assertEquals(PendingLink.TotpImport, match.kind)
    }

    @Test
    fun `the manifest's intent filter and the parser agree`() {
        assertEquals("otpauth", TotpImportDeepLinkMatcher.SCHEME)
        assertEquals("totp", TotpImportDeepLinkMatcher.HOST)
    }

    private companion object {
        const val DEEP_LINK_URI =
            "otpauth://totp/GitHub:me@github.com?secret=JBSWY3DPEHPK3PXP&issuer=github.com"

        val TOTP_INFO = TotpInfo(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "github.com",
            accountName = "me@github.com",
            algorithm = Algorithm.SHA1,
            digits = 6,
            period = 30,
        )
    }
}
