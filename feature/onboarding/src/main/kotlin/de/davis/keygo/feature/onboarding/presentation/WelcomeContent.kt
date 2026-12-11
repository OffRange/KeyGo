package de.davis.keygo.feature.onboarding.presentation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.feature.onboarding.R
import de.davis.keygo.feature.onboarding.presentation.component.LargeIconContainer
import de.davis.keygo.feature.onboarding.presentation.component.OnboardingScaffold
import de.davis.keygo.feature.onboarding.presentation.model.OnboardingUiState
import de.davis.keygo.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WelcomeContent(state: OnboardingUiState.Welcome) {
    val (title, description) = welcomeText(state.pendingLink)
    OnboardingScaffold(
        iconContainer = {
            LargeIconContainer(
                shape = MaterialShapes.Arrow.toShape()
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_launcher_monochrome),
                    contentDescription = null
                )
            }
        },
        title = stringResource(title),
        description = stringResource(description),
        contentHorizontalAlignment = Alignment.CenterHorizontally
    ) {
        // No content for Welcome
    }
}

/** The welcome's title and description, worded after the link waiting under first run. */
private fun welcomeText(pendingLink: PendingLink?): Pair<Int, Int> = when (pendingLink) {
    PendingLink.TotpImport -> R.string.welcome_totp_import_title to R.string.welcome_totp_import_subtitle
    PendingLink.ServerInvite -> R.string.welcome_server_invite_title to R.string.welcome_server_invite_subtitle
    null -> R.string.welcome_title to R.string.welcome_subtitle
}

@Preview
@Composable
private fun WelcomeContentPreview() {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            SharedTransitionLayout {
                AnimatedVisibility(visible = true) {
                    WelcomeContent(
                        state = OnboardingUiState.Welcome()
                    )
                }
            }
        }
    }
}