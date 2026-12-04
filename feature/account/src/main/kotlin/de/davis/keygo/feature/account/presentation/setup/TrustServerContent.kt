package de.davis.keygo.feature.account.presentation.setup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalGridApi
import androidx.compose.foundation.layout.Grid
import androidx.compose.foundation.layout.GridTrackSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import de.davis.keygo.core.ui.components.IconBadge
import de.davis.keygo.feature.account.R
import de.davis.keygo.feature.account.presentation.setup.components.AccountSetupScaffold
import de.davis.keygo.feature.account.presentation.setup.model.TrustServerState

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TrustServerContent(state: TrustServerState) {
    AccountSetupScaffold(
        title = stringResource(R.string.trust_server_title),
        icon = Icons.Default.GppMaybe,
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            ServerHeader(serverHost = state.serverHost)
        }

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = stringResource(R.string.trust_server_description),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(24.dp))

        val signupsOpen = state.signupsOpen
        val serverVersion = state.serverVersion
        if (signupsOpen == null || serverVersion == null) LoadingIndicator(
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        else ServerDetails(
            serverUrl = state.serverUrl,
            signupsOpen = signupsOpen,
            serverVersion = serverVersion,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun ServerHeader(serverHost: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconBadge(
            icon = Icons.Default.Dns,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        )

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.trust_server_account_on),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = serverHost,
            style = MaterialTheme.typography.titleLargeEmphasized,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalGridApi::class)
@Composable
private fun ServerDetails(
    serverUrl: String,
    signupsOpen: Boolean,
    serverVersion: String,
    modifier: Modifier = Modifier,
) {
    val details = listOf(
        ServerDetail(
            label = stringResource(R.string.trust_server_address),
            value = serverUrl,
            monospace = true,
        ),
        ServerDetail(
            label = stringResource(R.string.trust_server_new_accounts),
            value = stringResource(
                if (signupsOpen) R.string.connect_server_open_signups
                else R.string.connect_server_invite_only,
            ),
        ),
        ServerDetail(
            label = stringResource(R.string.trust_server_version),
            value = serverVersion,
        ),
    )

    Grid(
        config = {
            column(GridTrackSize.MaxContent)
            column(1.fr)
            rowGap(8.dp)
            columnGap(16.dp)
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        details.forEach { detail ->
            Text(
                text = detail.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = detail.value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (detail.monospace) FontFamily.Monospace else null,
            )
        }
    }
}

private data class ServerDetail(
    val label: String,
    val value: String,
    val monospace: Boolean = false,
)

private class TrustServerStateProvider : PreviewParameterProvider<TrustServerState> {
    override val values = sequenceOf(
        TrustServerState(
            serverHost = "vault.example.org",
            serverUrl = "https://vault.example.org",
            serverVersion = "0.4.0",
            signupsOpen = false,
        ),
        // Still checking the server: the details show a loading indicator.
        TrustServerState(
            serverHost = "a-rather-long-subdomain.vault.example.org",
            serverUrl = "https://a-rather-long-subdomain.vault.example.org",
        ),
    )
}

@Preview
@Composable
private fun TrustServerContentPreview(
    @PreviewParameter(TrustServerStateProvider::class) state: TrustServerState,
) {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            TrustServerContent(state = state)
        }
    }
}
