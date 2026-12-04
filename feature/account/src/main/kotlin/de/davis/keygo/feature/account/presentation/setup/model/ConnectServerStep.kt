package de.davis.keygo.feature.account.presentation.setup.model

internal enum class ConnectServerStep {
    EnterDomain,

    //ConfirmServer,
    SignInOrOut,
    TrustServer,
    ChooseUsername,
    ConfirmPassword,
    SignIn,
}

private val signInSteps = listOf(
    ConnectServerStep.EnterDomain,
    ConnectServerStep.SignInOrOut,
    ConnectServerStep.SignIn,
)

private val createAccountSteps = listOf(
    ConnectServerStep.EnterDomain,
    ConnectServerStep.SignInOrOut,
    ConnectServerStep.ChooseUsername,
    ConnectServerStep.ConfirmPassword,
)

private val createAccountWithInviteSteps = listOf(
    ConnectServerStep.EnterDomain,
    ConnectServerStep.TrustServer,
    ConnectServerStep.ChooseUsername,
    ConnectServerStep.ConfirmPassword,
)

internal fun stepsFor(
    choice: AccountChoice?,
    fromInvite: Boolean = false,
): List<ConnectServerStep> = when {
    fromInvite -> createAccountWithInviteSteps
    choice == AccountChoice.SignIn -> signInSteps
    else -> createAccountSteps
}
