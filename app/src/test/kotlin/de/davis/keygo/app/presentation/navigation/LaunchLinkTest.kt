package de.davis.keygo.app.presentation.navigation

import android.app.Application
import android.content.Intent
import androidx.core.net.toUri
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LaunchLinkTest {

    private fun link() = Intent(Intent.ACTION_VIEW, "keygo://invite?s=x&c=y".toUri())

    @Test
    fun a_link_the_activity_was_started_with_is_followed() {
        assertNotNull(link().toLaunchLinkRequest())
    }

    @Test
    fun a_link_brought_back_by_recents_is_not_followed_again() {
        val fromRecents = link().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

        assertNull(fromRecents.toLaunchLinkRequest())
    }
}
