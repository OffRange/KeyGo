package de.davis.keygo.core.sync.presentation

import de.davis.keygo.core.sync.R
import de.davis.keygo.core.sync.domain.model.NetworkFailure
import de.davis.keygo.core.sync.domain.model.SyncError
import de.davis.keygo.core.util.presentation.UIText.Companion.PluralsString
import de.davis.keygo.core.util.presentation.UIText.Companion.ResourceString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SyncErrorMessageTest {

    @Test
    fun network_failures_keep_their_cause() {
        val cases = mapOf(
            NetworkFailure.UnknownHost to R.string.sync_error_unknown_host,
            NetworkFailure.Timeout to R.string.sync_error_timeout,
            NetworkFailure.Refused to R.string.sync_error_refused,
            NetworkFailure.Unreachable to R.string.sync_error_unreachable,
            NetworkFailure.CleartextBlocked to R.string.sync_error_insecure,
            NetworkFailure.UntrustedCertificate to R.string.sync_error_untrusted_certificate,
            NetworkFailure.Tls to R.string.sync_error_tls_failed,
            NetworkFailure.Other to R.string.sync_error_unreachable,
        )

        cases.forEach { (kind, expected) ->
            assertEquals(ResourceString(expected), SyncError.Network(kind).message, "for $kind")
        }
    }

    @Test
    fun server_responses_tell_a_foreign_server_from_a_broken_one() {
        val cases = mapOf(
            404 to R.string.sync_error_not_keygo,
            301 to R.string.sync_error_redirected,
            502 to R.string.sync_error_unavailable,
            503 to R.string.sync_error_unavailable,
            500 to R.string.sync_error_server,
        )

        cases.forEach { (status, expected) ->
            assertEquals(
                ResourceString(expected),
                SyncError.UnexpectedStatus(status, "<html>").message,
                "for $status",
            )
        }
        assertEquals(
            ResourceString(R.string.sync_error_not_keygo),
            SyncError.InvalidResponse("not json").message,
        )
        assertEquals(
            ResourceString(R.string.sync_error_server),
            SyncError.Server("internal", "detail").message,
        )
    }

    @Test
    fun a_broken_keystore_does_not_read_as_a_bad_address() {
        assertEquals(
            ResourceString(R.string.sync_error_unknown),
            SyncError.Internal("keystore locked").message,
        )
    }

    @Test
    fun a_dismissed_step_up_reads_like_the_step_up_it_skipped() {
        assertEquals(
            ResourceString(R.string.sync_error_fresh_auth_required),
            SyncError.StepUpCancelled.message,
        )
    }

    @Test
    fun a_rate_limit_says_when_to_try_again() {
        val inSeconds = R.plurals.sync_error_rate_limited_seconds
        val inMinutes = R.plurals.sync_error_rate_limited_minutes
        val cases = mapOf(
            1.seconds to PluralsString(inSeconds, 1, 1),
            59.seconds to PluralsString(inSeconds, 59, 59),
            1.minutes to PluralsString(inMinutes, 1, 1),
            61.seconds to PluralsString(inMinutes, 2, 2),
            90.seconds to PluralsString(inMinutes, 2, 2),
            72.minutes to PluralsString(inMinutes, 72, 72),
        )

        cases.forEach { (wait, expected) ->
            assertEquals(expected, SyncError.RateLimited(wait).message, "for $wait")
        }
    }

    @Test
    fun a_rate_limit_without_a_wait_names_none() {
        assertEquals(
            ResourceString(R.string.sync_error_rate_limited),
            SyncError.RateLimited(retryAfter = null).message,
        )
    }
}
