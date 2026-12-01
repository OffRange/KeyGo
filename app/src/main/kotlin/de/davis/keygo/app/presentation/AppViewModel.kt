package de.davis.keygo.app.presentation

import de.davis.keygo.app.presentation.navigation.DeepLink
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.identity.domain.repository.AccountRepository
import de.davis.keygo.core.security.domain.Session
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
) : ViewModel() {

    private val _isReturningUser = MutableStateFlow<Boolean?>(null)
    val isReturningUser = _isReturningUser.asStateFlow()

    /**
     * The session's raw state, which [MainActivity] gates on: no ARK means the user has to
     * authenticate again, whether the session just ended or a restored process never had one.
     */
    val isSessionActive: StateFlow<Boolean> = session.isActive

    val needsAttentionCount: StateFlow<Int> = passwordHealthAttention.needsAttention

    private val _requestedTopLevelRoute = MutableStateFlow<NavKey?>(null)
    val requestedTopLevelRoute = _requestedTopLevelRoute.asStateFlow()

    private val _incomingDeepLink = MutableStateFlow<DeepLink?>(null)

    /** A link that arrived while the app was running, until the navigation has taken it. */
    val incomingDeepLink = _incomingDeepLink.asStateFlow()

    init {
        viewModelScope.launch {
            _isReturningUser.update { accountRepository.getOrNull() != null || hasV1Password() }
        }
    }

    fun onIntentAction(action: String?) {
        AppDestinations.fromIntentAction(action)
            ?.let { dest -> _requestedTopLevelRoute.update { dest.route } }
    }

    fun onTopLevelRouteRequestHandled() {
        _requestedTopLevelRoute.value = null
    }

    fun onDeepLink(link: DeepLink?) {
        if (link != null) _incomingDeepLink.value = link
    }

    fun onDeepLinkHandled() {
        _incomingDeepLink.value = null
    }
}
