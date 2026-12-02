package de.davis.keygo.rust.invite

import de.davis.keygo.core.util.Result
import de.davisalessandro.keygo.rust.InviteLink
import de.davisalessandro.keygo.rust.InviteLinkException
import de.davisalessandro.keygo.rust.InviteLinkParserInterface

typealias InviteLinkParser = InviteLinkParserInterface

enum class InviteLinkError {
    NotAnInvite,
    InvalidServer,
    InvalidCode,
}

fun InviteLinkParserInterface.parseWithResult(
    link: String,
): Result<InviteLink, InviteLinkError> = try {
    Result.Success(parse(link))
} catch (e: InviteLinkException) {
    Result.Failure(e.toInviteLinkError())
}

private fun InviteLinkException.toInviteLinkError(): InviteLinkError = when (this) {
    is InviteLinkException.NotAnInvite -> InviteLinkError.NotAnInvite
    is InviteLinkException.InvalidServer -> InviteLinkError.InvalidServer
    is InviteLinkException.InvalidCode -> InviteLinkError.InvalidCode
}
