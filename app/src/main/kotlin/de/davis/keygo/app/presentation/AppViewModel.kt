package de.davis.keygo.app.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.deeplink.DeepLinkRequest
import de.davis.keygo.app.presentation.navigation.DeepLink
import de.davis.keygo.app.presentation.navigation.match
import de.davis.keygo.core.identity.domain.repository.AccountRepository
import de.davis.keygo.core.security.domain.Session
import de.davis.keygo.core.ui.navigation.LinkMatcher
import de.davis.keygo.core.ui.navigation.LinkRejection
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.password_health.domain.PasswordHealthAttention
import de.davis.keygo.legacy_migration.domain.usecase.HasMainPasswordUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.annotation.KoinViewModel

@KoinViewModel
internal class AppViewModel(
    private val accountRepository: AccountRepository,
    private val hasV1Password: HasMainPasswordUseCase,
    session: Session,
    passwordHealthAttention: PasswordHealthAttention,
    private val linkMatchers: List<LinkMatcher>,
) : ViewModel() {

    private val _isReturningUser = MutableStateFlow<Boolean?>(null)
    val isReturningUser = _isReturningUser.asStateFlow()

    /**
     * The session's raw state, which [MainActivity] gates on: no ARK means the user has to
     * authenticate again, whether the session just ended or a restored process never had one.
     */
    val isSessionActive: StateFlow<Boolean> = session.isActive

    val needsAttentionCount: StateFlow<Int> = passwordHealthAttention.needsAttention

    private val _requestedTab = MutableStateFlow<NavKey?>(null)
    val requestedTab = _requestedTab.asStateFlow()

    private val _incomingDeepLink = MutableStateFlow<DeepLink?>(null)

    /** A link that arrived while the app was running, until the navigation has taken it. */
    val incomingDeepLink = _incomingDeepLink.asStateFlow()

    /**
     * The readable link this Activity was started with, which its launch navigation opens. Set
     * before the first composition and read once, so it is not observable.
     */
    var launchLink: DeepLink? = null
        private set
    private var isLaunchLinkChecked = false

    private val _rejectedLink = MutableStateFlow<RejectedLink?>(null)

    /** A link that could not be read, until the user has dismissed the report. */
    val rejectedLink = _rejectedLink.asStateFlow()

    init {
        viewModelScope.launch {
            _isReturningUser.update { accountRepository.getOrNull() != null || hasV1Password() }
        }
    }

    fun onIntentAction(action: String?) {
        AppDestinations.fromIntentAction(action)
            ?.let { dest -> _requestedTab.update { dest.route } }
    }

    fun onTabRequestHandled() {
        _requestedTab.value = null
    }

    /**
     * Checks the link the Activity was started with. Only the first call counts: a recreated
     * Activity hands in the same intent, and its navigation is restored rather than relaunched.
     */
    fun onLaunchLink(request: DeepLinkRequest?) {
        if (isLaunchLinkChecked) return
        isLaunchLinkChecked = true

        matchLink(request, closesApp = true) { launchLink = it }
    }

    fun onDeepLink(request: DeepLinkRequest?) {
        matchLink(request, closesApp = false) { _incomingDeepLink.value = it }
    }

    /**
     * Hands a link the app accepts to [onAccepted] if it could be read, and reports it otherwise.
     * A request no feature recognises is not a link at all and is ignored.
     */
    private inline fun matchLink(
        request: DeepLinkRequest?,
        closesApp: Boolean,
        onAccepted: (DeepLink) -> Unit,
    ) {
        val match = request?.let(linkMatchers::match) ?: return
        if (match.isReadable) onAccepted(DeepLink(match.backStack, match.kind))
        else _rejectedLink.value = RejectedLink(match.kind, closesApp, match.rejection)
    }

    fun onRejectedLinkDismissed() {
        _rejectedLink.value = null
    }

    fun onDeepLinkHandled() {
        _incomingDeepLink.value = null
    }
}

/**
 * A link that could not be read. [closesApp] when the Activity was started only to take it: there
 * is nothing else to show, so dismissing the report hands back to the app that sent it.
 */
internal data class RejectedLink(
    val pending: PendingLink,
    val closesApp: Boolean,
    val rejection: LinkRejection?,
)
