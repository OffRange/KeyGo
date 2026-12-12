package de.davis.keygo.feature.account.presentation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class ConnectServerRouteTest {

    private val inviteA = "keygo://invite?s=x&c=7KQ2-M9XD-4HPA"
    private val inviteB = "keygo://invite?s=x&c=ZZZZ-M9XD-4HPA"

    @Test
    fun the_invite_never_appears_in_the_route_description() {
        assertFalse("7KQ2" in ConnectServerRoute(invite = inviteA).toString())
    }

    @Test
    fun different_invites_get_different_content_keys() {
        assertNotEquals(
            ConnectServerRoute(invite = inviteA).contentKey(),
            ConnectServerRoute(invite = inviteB).contentKey(),
        )
    }

    @Test
    fun equal_routes_get_equal_content_keys() {
        assertEquals(
            ConnectServerRoute(invite = inviteA).contentKey(),
            ConnectServerRoute(invite = inviteA).contentKey(),
        )
    }

    @Test
    fun scan_and_no_invite_routes_are_told_apart() {
        assertNotEquals(
            ConnectServerRoute(scanInvite = true).contentKey(),
            ConnectServerRoute().contentKey(),
        )
    }

    @Test
    fun the_content_key_does_not_contain_the_invite() {
        val key = ConnectServerRoute(invite = inviteA).contentKey().toString()
        assertFalse("7KQ2" in key)
        assertFalse(inviteA in key)
    }
}
