package de.davis.keygo.rust.invite

import de.davis.keygo.core.util.Result
import de.davis.keygo.rust.FakeInviteLinkParser
import de.davisalessandro.keygo.rust.InviteLink
import de.davisalessandro.keygo.rust.InviteLinkException
import kotlin.test.Test
import kotlin.test.assertEquals

class ParseWithResultTest {

    private val parser = FakeInviteLinkParser()

    @Test
    fun returns_the_invite() {
        val invite = InviteLink(serverUrl = "https://vault.example.org", code = "7KQ2M9XD4HPA")
        parser.links = mapOf("link" to invite)

        assertEquals(Result.Success(invite), parser.parseWithResult("link"))
    }

    @Test
    fun maps_every_exception_to_its_error() {
        val cases = mapOf(
            InviteLinkException.NotAnInvite() to InviteLinkError.NotAnInvite,
            InviteLinkException.InvalidServer() to InviteLinkError.InvalidServer,
            InviteLinkException.InvalidCode() to InviteLinkError.InvalidCode,
        )

        for ((exception, error) in cases) {
            parser.errors = mapOf("x" to exception)
            assertEquals(Result.Failure(error), parser.parseWithResult("x"))
        }
    }
}
