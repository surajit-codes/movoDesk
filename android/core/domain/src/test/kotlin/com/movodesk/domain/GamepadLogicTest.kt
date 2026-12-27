package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadLogicTest {
    @Test
    fun computeAxisState_respectsDeadZoneAndEdgeSprint() {
        val rest = GamepadLogic.computeAxisState(0.10f, -0.10f, deadZone = 0.22f)
        assertFalse(rest.up)
        assertFalse(rest.sprint)

        val walk = GamepadLogic.computeAxisState(0.0f, -0.60f, deadZone = 0.22f)
        assertTrue(walk.up)
        assertFalse(walk.sprint)
        assertEquals(setOf("W"), walk.toKeySet())

        val sprint = GamepadLogic.computeAxisState(0.0f, -0.95f, deadZone = 0.22f)
        assertTrue(sprint.up)
        assertTrue(sprint.sprint)
        assertEquals(setOf("W", "LeftShift"), sprint.toKeySet(edgeSprintEnabled = true))
        assertEquals(setOf("W"), sprint.toKeySet(edgeSprintEnabled = false))
    }

    @Test
    fun diffHeldKeys_emitsCleanDownAndUpTransitions() {
        val (downs, ups) = GamepadLogic.diffHeldKeys(
            previous = setOf("W", "LeftShift"),
            next = setOf("W", "D")
        )
        assertEquals(listOf("D"), downs)
        assertEquals(listOf("LeftShift"), ups)
    }

    @Test
    fun canonicalToHidMapping_coversFpsKeysAndModifiers() {
        assertEquals(0x1A, GamepadLogic.canonicalToHidUsage("W"))
        assertEquals(0x04, GamepadLogic.canonicalToHidUsage("A"))
        assertEquals(0x16, GamepadLogic.canonicalToHidUsage("S"))
        assertEquals(0x07, GamepadLogic.canonicalToHidUsage("D"))
        assertEquals(0x2C, GamepadLogic.canonicalToHidUsage("Space"))
        assertEquals(0x1E, GamepadLogic.canonicalToHidUsage("D1"))
        assertEquals(0x02, GamepadLogic.canonicalToHidModifierBit("LeftShift"))
        assertEquals(0x01, GamepadLogic.canonicalToHidModifierBit("LeftCtrl"))
    }
}
