package de.davis.keygo.feature.account.presentation

import androidx.core.net.toUri
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.rust.FakeInviteLinkParser
import de.davis.keygo.rust.invite.InviteLinkError
import de.davisalessandro.keygo.rust.InviteLink
import de.davisalessandro.keygo.rust.InviteLinkException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// Robolectric would otherwise install Conscrypt for the whole JVM and break the real-JCE fakes
// other tests in this module run on.
@ConscryptMode(ConscryptMode.Mode.OFF)
class ServerInviteLinkMatcherTest {

    private val parser = FakeInviteLinkParser().apply {
        links = mapOf(
            INVITE_LINK to InviteLink(
                serverUrl = "https://vault.example.org",
                code = "7KQ2M9XD4HPA",
            ),
        )
    }
    private val matcher = ServerInviteLinkMatcher(parser)

    private fun match(uri: String) = matcher.match(DeepLinkRequest(uri.toUri()))

    @Test
    fun a_readable_invite_leads_through_account_to_connect_server() {
        val match = assertNotNull(match(INVITE_LINK))

        assertTrue(match.isReadable)
        assertEquals(PendingLink.ServerInvite, match.kind)
        assertEquals(ConnectServerRoute(invite = INVITE_LINK), match.key)
        assertEquals(
            listOf(AccountRoute, ConnectServerRoute(invite = INVITE_LINK)),
            match.backStack,
        )
    }

    @Test
    fun a_malformed_invite_still_matches_but_is_unreadable() {
        val match = assertNotNull(match("keygo://invite?s=nope"))

        assertFalse(match.isReadable)
        assertEquals(InvalidInviteLink(InviteLinkError.NotAnInvite), match.rejection)
    }

    @Test
    fun an_unreadable_invite_says_which_part_is_wrong() {
        parser.errors = mapOf(BAD_CODE_LINK to InviteLinkException.InvalidCode())

        assertEquals(InvalidInviteLink(InviteLinkError.InvalidCode), assertNotNull(match(BAD_CODE_LINK)).rejection)
    }

    @Test
    fun a_readable_invite_has_no_rejection() {
        assertNull(assertNotNull(match(INVITE_LINK)).rejection)
    }

    @Test
    fun the_host_and_scheme_are_matched_without_regard_to_case() {
        assertNotNull(match("KEYGO://INVITE?s=x"))
    }

    @Test
    fun other_links_do_not_match() {
        assertNull(match("keygo://item/1"))
        assertNull(match("otpauth://totp/x?secret=A"))
        assertNull(match("https://invite.example.org/?c=1"))
    }

    private companion object {
        const val INVITE_LINK =
            "keygo://invite?s=https%3A%2F%2Fvault.example.org&c=7KQ2-M9XD-4HPA"
        const val BAD_CODE_LINK = "keygo://invite?s=https%3A%2F%2Fvault.example.org&c=BAD"
    }
}
