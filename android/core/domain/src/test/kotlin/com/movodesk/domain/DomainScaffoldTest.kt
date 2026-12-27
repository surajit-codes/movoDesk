package com.movodesk.domain

import org.junit.Assert.assertTrue
import org.junit.Test

class DomainScaffoldTest {
    @Test
    fun sessionState_containsAuthenticatedAndClosed() {
        assertTrue(SessionState.entries.contains(SessionState.AUTHENTICATED))
        assertTrue(SessionState.entries.contains(SessionState.CLOSED))
    }
}
