package com.amaphud.bridge

import com.amaphud.bridge.net.NavLinkClient
import com.amaphud.bridge.net.NavLinkServer
import org.junit.Assert.assertEquals
import org.junit.Test

class NavLinkLimitTest {

    @Test
    fun reconnectRetryLimitIsEight() {
        assertEquals(8, NavLinkClient.MAX_RETRIES)
        assertEquals(8899, NavLinkServer.DEFAULT_PORT)
    }
}
