package de.davis.keygo.feature.account.presentation

import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import de.davis.keygo.core.ui.navigation.LinkMatch
import de.davis.keygo.core.ui.navigation.LinkMatcher
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.core.util.isSuccess
import de.davis.keygo.rust.invite.InviteLinkParser
import de.davis.keygo.rust.invite.parseWithResult
import org.koin.core.annotation.Single

@Single(binds = [LinkMatcher::class])
class ServerInviteLinkMatcher(
    private val inviteLinkParser: InviteLinkParser,
) : LinkMatcher() {

    override fun matchRequest(request: DeepLinkRequest): LinkMatch? {
        val uri = request.uri ?: return null
        if (!uri.scheme.equals(SCHEME, ignoreCase = true)) return null
        if (!uri.host.equals(HOST, ignoreCase = true)) return null

        // Handed on exactly as received: the parser reads the encoded form itself.
        val invite = uri.toString()
        val key = ConnectServerRoute(invite = invite)

        return LinkMatch(
            key = key,
            kind = PendingLink.ServerInvite,
            isReadable = inviteLinkParser.parseWithResult(invite).isSuccess(),
            backStack = listOf(AccountRoute, key),
        )
    }

    companion object {
        const val SCHEME = "keygo"
        const val HOST = "invite"
    }
}
