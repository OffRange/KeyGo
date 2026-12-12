package de.davis.keygo.feature.auth.presentation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonShapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import de.davis.keygo.core.ui.components.VisibilityButton
import de.davis.keygo.core.ui.model.error
import de.davis.keygo.core.ui.navigation.PendingLink
import de.davis.keygo.core.ui.theme.KeyGoTheme
import de.davis.keygo.feature.auth.R
import de.davis.keygo.feature.auth.presentation.model.AuthState
import de.davis.keygo.feature.auth.presentation.model.AuthUIEvent
import de.davis.keygo.core.item.R as CoreItemR

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AuthContent(
    state: AuthState,
    onEvent: (AuthUIEvent) -> Unit,
    pendingLink: PendingLink? = null,
) {
    when (state) {
        is AuthState.Loading -> {
            Surface(modifier = Modifier.fillMaxSize()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize()
                ) {
                    ContainedLoadingIndicator()
                }
            }
        }

        is AuthState.ImportingLegacyData -> {
            Surface(modifier = Modifier.fillMaxSize()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                ) {
                    ContainedLoadingIndicator()

                    Text(
                        text = stringResource(R.string.importing_legacy_data),
                        style = MaterialTheme.typography.titleMedium,
                    )

                    Text(
                        text = stringResource(R.string.importing_legacy_data_description),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        is AuthState.MigrationSummary -> {
            Surface(modifier = Modifier.fillMaxSize()) {
                AlertDialog(
                    onDismissRequest = {},
                    icon = {
                        Icon(imageVector = Icons.Default.AutoFixHigh, contentDescription = null)
                    },
                    title = { Text(text = stringResource(R.string.migration_summary_title)) },
                    text = {
                        Text(
                            text = pluralStringResource(
                                R.plurals.migration_summary_description,
                                state.skippedItems,
                                state.skippedItems,
                            ),
                        )
                    },
                    confirmButton = {
                        Button(onClick = { onEvent(AuthUIEvent.ContinueAfterMigration) }) {
                            Text(text = stringResource(R.string.continue_anyway))
                        }
                    },
                )
            }
        }

        is AuthState.MigrationFailed -> {
            Surface(modifier = Modifier.fillMaxSize()) {
                AlertDialog(
                    onDismissRequest = {},
                    icon = {
                        Icon(imageVector = Icons.Default.AutoFixHigh, contentDescription = null)
                    },
                    title = { Text(text = stringResource(R.string.migration_failed_title)) },
                    text = { Text(text = stringResource(R.string.migration_failed_description)) },
                    confirmButton = {
                        Button(onClick = { onEvent(AuthUIEvent.RetryMigration) }) {
                            Text(text = stringResource(R.string.retry))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { onEvent(AuthUIEvent.ContinueAfterMigration) }) {
                            Text(text = stringResource(R.string.continue_anyway))
                        }
                    },
                )
            }
        }

        is AuthState.Interactable -> InteractableAuthContent(
            state = state,
            onEvent = onEvent,
            pendingLink = pendingLink,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun InteractableAuthContent(
    state: AuthState.Interactable,
    onEvent: (AuthUIEvent) -> Unit,
    pendingLink: PendingLink?,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
        ) {
            ElevatedCard(modifier = Modifier.widthIn(max = 500.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val (titleStart, titleEnd) = state.title
                        .split(TitleHighlightPlaceholder, limit = 2)
                        .let { it.first() to it.getOrElse(1) { "" } }
                    Text(
                        text = buildAnnotatedString {
                            append(titleStart)

                            withStyle(
                                SpanStyle(
                                    fontWeight = FontWeight.Bold,
                                    fontSynthesis = FontSynthesis.All,
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            MaterialTheme.colorScheme.primary,
                                            MaterialTheme.colorScheme.secondary,
                                            MaterialTheme.colorScheme.tertiary,
                                        )
                                    )
                                )
                            ) {
                                append(stringResource(R.string.auth_title_highlight))
                            }

                            append(titleEnd)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )

                    if (pendingLink != null)
                        Text(
                            text = stringResource(pendingLink.subtitle()),
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                        )

                    with(state) {
                        var passwordHidden by rememberSaveable { mutableStateOf(true) }
                        OutlinedSecureTextField(
                            state = passwordTextFieldState,
                            modifier = Modifier.fillMaxWidth(),
                            label = {
                                Text(text = stringResource(CoreItemR.string.password))
                            },
                            isError = passwordError != null,
                            supportingText = passwordError?.let {
                                { Text(it.error) }
                            },
                            textObfuscationMode = when {
                                passwordHidden -> TextObfuscationMode.RevealLastTyped
                                else -> TextObfuscationMode.Visible
                            },
                            trailingIcon = {
                                VisibilityButton(
                                    isHidden = passwordHidden,
                                    onClick = { passwordHidden = !passwordHidden },
                                )
                            },
                        )

                        if (state is AuthState.Migrating && state.biometricsAvailable)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(text = stringResource(R.string.use_biometrics))

                                Switch(
                                    checked = state.useBiometrics,
                                    onCheckedChange = {
                                        onEvent(AuthUIEvent.ToggleUseBiometrics(it))
                                    }
                                )
                            }
                    }

                    val showBiometricButton =
                        state is AuthState.Login && state.biometricAuthenticationAvailable

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        FilledTonalButton(
                            onClick = { onEvent(AuthUIEvent.Submit) },
                            shapes = ButtonDefaults.shapes(
                                shape = when {
                                    showBiometricButton -> ButtonGroupDefaults.connectedLeadingButtonShape
                                    else -> null
                                },
                                pressedShape = when {
                                    showBiometricButton -> ButtonGroupDefaults.connectedLeadingButtonPressShape
                                    else -> null
                                },
                            ),
                            modifier = Modifier.weight(1f),
                            enabled = !state.loading
                        ) {
                            Text(text = state.buttonText)
                        }

                        if (showBiometricButton)
                            SplitButtonDefaults.TrailingButton(
                                onClick = {
                                    onEvent(AuthUIEvent.RequestBiometricAuthentication)
                                },
                                enabled = !state.loading,
                                shapes = SplitButtonShapes(
                                    shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape,
                                    checkedShape = null,
                                ),
                                colors = ButtonDefaults.filledTonalButtonColors(),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Fingerprint,
                                    contentDescription = stringResource(R.string.request_biometric_authentication_content_description)
                                )
                            }
                    }
                }
            }

            if (state.loading) {
                BasicAlertDialog(
                    onDismissRequest = { },
                ) {
                    Box(
                        modifier = Modifier.sizeIn(
                            minWidth = DialogMinWidth,
                            maxWidth = DialogMaxWidth
                        ),
                        propagateMinConstraints = true
                    ) {
                        LoadingIndicator()
                    }
                }
            }

            if (state is AuthState.Migrating && state.showMigrationDialog)
                MigrationDialog(onClick = { onEvent(AuthUIEvent.CloseMigrationDialog) })

            if (state is AuthState.Login && state.showBiometricResetNotice)
                BiometricResetDialog(
                    onClick = { onEvent(AuthUIEvent.DismissBiometricResetNotice) },
                )
        }
    }
}

@Composable
fun BiometricResetDialog(onClick: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClick,
        icon = {
            Icon(
                imageVector = Icons.Default.Fingerprint,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(R.string.biometric_reset_title))
        },
        text = {
            Text(text = stringResource(R.string.biometric_reset_description))
        },
        confirmButton = {
            Button(
                onClick = onClick
            ) {
                Text(text = stringResource(R.string.got_it))
            }
        }
    )
}

@Composable
fun MigrationDialog(onClick: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        icon = {
            Icon(
                imageVector = Icons.Default.AutoFixHigh,
                contentDescription = null
            )
        },
        title = {
            Text(text = stringResource(R.string.migrating))
        },
        text = {
            Text(text = stringResource(R.string.migrate_to_access_description))
        },
        confirmButton = {
            Button(
                onClick = onClick
            ) {
                Text(text = stringResource(R.string.migrate))
            }
        }
    )
}

internal val DialogMinWidth = 280.dp
internal val DialogMaxWidth = 560.dp

private const val TitleHighlightPlaceholder = "%1\$s"

private val AuthState.Interactable.title: String
    @Composable
    get() = when (this) {
        is AuthState.Login -> stringResource(R.string.auth_title_unlock)
        is AuthState.Migrating -> stringResource(R.string.auth_title_migrate)
    }

private val AuthState.Interactable.buttonText: String
    @Composable
    get() = when (this) {
        is AuthState.Login -> stringResource(R.string.authenticate)
        is AuthState.Migrating -> stringResource(R.string.migrate)
    }


private class AuthStateProvider : PreviewParameterProvider<AuthState> {
    override val values = sequenceOf(
        AuthState.Migrating(
            passwordTextFieldState = TextFieldState(),
            biometricsAvailable = true
        ),
        AuthState.MigrationSummary(
            skippedItems = 5
        ),
        AuthState.ImportingLegacyData,
        AuthState.MigrationFailed,
        AuthState.Loading,
        AuthState.Login(
            passwordTextFieldState = TextFieldState(),
            biometricAuthenticationAvailable = true
        ),
        AuthState.Login(
            passwordTextFieldState = TextFieldState(),
            biometricAuthenticationAvailable = false
        ),
    )

    override fun getDisplayName(index: Int): String? = values.elementAt(index).javaClass.simpleName
}

@Composable
@Preview
private fun AuthContentPreview(@PreviewParameter(AuthStateProvider::class) state: AuthState) {
    KeyGoTheme {
        AuthContent(
            state = state,
            onEvent = {}
        )
    }
}

/** What the gate adds under its title while a deep link waits under it. */
@StringRes
private fun PendingLink.subtitle(): Int = when (this) {
    PendingLink.TotpImport -> R.string.pending_totp_import_subtitle
    PendingLink.ServerInvite -> R.string.pending_server_invite_subtitle
}
