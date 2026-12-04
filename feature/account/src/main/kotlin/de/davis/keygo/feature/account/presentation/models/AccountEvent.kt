package de.davis.keygo.feature.account.presentation.models

internal sealed interface AccountEvent {

    data object NavigateToChangePassword : AccountEvent
    data class NavigateToConnectServer(val scanInvite: Boolean = false) : AccountEvent
    data object NavigateToDevices : AccountEvent
    data object NavigateBack : AccountEvent
}