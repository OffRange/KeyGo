package de.davis.keygo.feature.auth.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import de.davis.keygo.core.ui.navigation.PendingLink

fun EntryProviderScope<NavKey>.authEntries(
    metadata: Map<String, Any> = emptyMap(),
    pendingLink: () -> PendingLink? = { null },
    onSuccess: () -> Unit,
) {
    entry<AuthRoute>(
        metadata = metadata,
        clazzContentKey = { it.contentKey() },
    ) { route ->
        AuthScreen(route = route, pendingLink = pendingLink(), onSuccess = onSuccess)
    }
}
