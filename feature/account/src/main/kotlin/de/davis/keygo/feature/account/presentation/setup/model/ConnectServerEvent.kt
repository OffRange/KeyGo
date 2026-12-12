package de.davis.keygo.feature.account.presentation.setup.model

internal sealed interface ConnectServerEvent {
    data object AccountCreated : ConnectServerEvent
    data object SignedIn : ConnectServerEvent
    data object LeaveAlreadyConnected : ConnectServerEvent
}
