package com.rrr.app.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStateMachineTest {
    @Test
    fun followsPairingAndReconnectTransitions() {
        val machine = ConnectionStateMachine()

        assertTrue(machine.transitionTo(ConnectionState.Connecting))
        assertTrue(machine.transitionTo(ConnectionState.Pairing))
        assertTrue(machine.transitionTo(ConnectionState.Connected))
        assertTrue(machine.transitionTo(ConnectionState.Reconnecting))
        assertTrue(machine.transitionTo(ConnectionState.Connected))
        assertEquals(ConnectionState.Connected, machine.state.value)
    }

    @Test
    fun rejectsIllegalTransitionsWithoutChangingState() {
        val machine = ConnectionStateMachine()

        assertFalse(machine.transitionTo(ConnectionState.Connected))
        assertEquals(ConnectionState.Disconnected, machine.state.value)
    }

    @Test
    fun errorCanRetryOrReturnToDisconnected() {
        val machine = ConnectionStateMachine()
        val error = ConnectionState.Error(RrrError(RrrErrorCode.TIMEOUT, retryable = true))

        assertTrue(machine.transitionTo(ConnectionState.Connecting))
        assertTrue(machine.transitionTo(error))
        assertTrue(machine.transitionTo(ConnectionState.Connecting))
        assertTrue(machine.transitionTo(ConnectionState.Disconnected))
    }
}
