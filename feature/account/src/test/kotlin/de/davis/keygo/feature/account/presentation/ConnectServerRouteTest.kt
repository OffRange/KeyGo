package de.davis.keygo.feature.account.presentation

import kotlin.test.Test
import kotlin.test.assertFalse

class ConnectServerRouteTest {

    @Test
    fun the_invite_never_appears_in_the_route_description() {
        assertFalse("7KQ2" in ConnectServerRoute(invite = "keygo://invite?s=x&c=7KQ2-M9XD-4HPA").toString())
    }
}
