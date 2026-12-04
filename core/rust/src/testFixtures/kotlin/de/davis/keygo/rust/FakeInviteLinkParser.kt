package de.davis.keygo.rust

import de.davisalessandro.keygo.rust.InviteLink
import de.davisalessandro.keygo.rust.InviteLinkException
import de.davisalessandro.keygo.rust.InviteLinkParserInterface

class FakeInviteLinkParser : InviteLinkParserInterface {

    var links: Map<String, InviteLink> = emptyMap()
    var errors: Map<String, InviteLinkException> = emptyMap()

    override fun parse(link: String): InviteLink {
        errors[link]?.let { throw it }
        return links[link] ?: throw InviteLinkException.NotAnInvite()
    }
}
