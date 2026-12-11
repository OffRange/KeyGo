package de.davis.keygo.feature.auth.presentation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey

fun EntryProviderScope<NavKey>.authEntries(
    metadata: Map<String, Any> = emptyMap(),
    onSuccess: () -> Unit,
) {
    entry<AuthRoute>(
        metadata = metadata,
        clazzContentKey = { it.contentKey() },
    ) { route ->
        AuthScreen(route = route, onSuccess = onSuccess)
    }
}
