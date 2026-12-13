package de.davis.keygo.core.sync.presentation

import de.davis.keygo.core.sync.R
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.util.presentation.UIText
import de.davis.keygo.core.util.presentation.UIText.Companion.PluralsString
import de.davis.keygo.core.util.presentation.UIText.Companion.ResourceString
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit

val SyncError.message: UIText
    get() = when (this) {
        is SyncError.Network -> ResourceString(kind.messageRes)
        is SyncError.InvalidResponse -> ResourceString(R.string.sync_error_not_keygo)
        is SyncError.UnexpectedStatus -> ResourceString(statusMessageRes(status))
        is SyncError.Server -> ResourceString(R.string.sync_error_server)
        is SyncError.InvalidUrl -> ResourceString(R.string.sync_error_invalid_address)
        is SyncError.RateLimited -> rateLimitedMessage(retryAfter)
        SyncError.UsernameTaken -> ResourceString(R.string.sync_error_username_taken)
        SyncError.InvalidUsername -> ResourceString(R.string.sync_error_username_rejected)
        SyncError.InviteInvalid -> ResourceString(R.string.sync_error_invite_invalid)
        SyncError.InviteRequired -> ResourceString(R.string.sync_error_invite_required)
        SyncError.InvalidCredentials -> ResourceString(R.string.sync_error_invalid_credentials)
        is SyncError.SignedOut -> ResourceString(R.string.sync_error_signed_out)
        SyncError.FreshAuthRequired,
        SyncError.StepUpCancelled,
            -> ResourceString(R.string.sync_error_fresh_auth_required)

        SyncError.AccountMismatch -> ResourceString(R.string.sync_error_account_mismatch)
        SyncError.VaultLocked -> ResourceString(R.string.sync_error_vault_locked)
        // A broken keystore must not read as a typo in the address.
        is SyncError.Internal -> ResourceString(R.string.sync_error_unknown)
    }

private fun rateLimitedMessage(retryAfter: Duration?): UIText {
    if (retryAfter == null) return ResourceString(R.string.sync_error_rate_limited)

    if (retryAfter < 1.minutes) {
        val seconds = retryAfter.inWholeSeconds.toInt()
        return PluralsString(R.plurals.sync_error_rate_limited_seconds, seconds, seconds)
    }

    // Rounded up: trying again a minute early would only be refused again.
    val minutes = ceil(retryAfter.toDouble(DurationUnit.MINUTES)).toInt()
    return PluralsString(R.plurals.sync_error_rate_limited_minutes, minutes, minutes)
}

private val NetworkFailure.messageRes: Int
    get() = when (this) {
        NetworkFailure.UnknownHost -> R.string.sync_error_unknown_host
        NetworkFailure.Timeout -> R.string.sync_error_timeout
        NetworkFailure.Refused -> R.string.sync_error_refused
        NetworkFailure.Unreachable, NetworkFailure.Other -> R.string.sync_error_unreachable
        NetworkFailure.CleartextBlocked -> R.string.sync_error_insecure
        NetworkFailure.UntrustedCertificate -> R.string.sync_error_untrusted_certificate
        NetworkFailure.Tls -> R.string.sync_error_tls_failed
    }

private fun statusMessageRes(status: Int): Int = when (status) {
    in 300..399 -> R.string.sync_error_redirected
    // What a reverse proxy answers while the KeyGo container behind it is down.
    502, 503, 504 -> R.string.sync_error_unavailable
    in 500..599 -> R.string.sync_error_server
    else -> R.string.sync_error_not_keygo
}
