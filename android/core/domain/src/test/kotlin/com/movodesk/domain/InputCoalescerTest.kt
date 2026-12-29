package com.movodesk.domain

import com.movodesk.protocol.BinaryFrame
import com.movodesk.protocol.BinaryFrameCodec
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputCoalescerTest {
    @Test
    fun pointerCoalescer_preservesSubPixelRemainderAndSetsCoalescedFlag() {
        val coalescer = PointerDeltaCoalescer()

        coalescer.add(0.4f, 0.2f, sensitivity = 1.0f)
        assertNull(coalescer.drain())

        coalescer.add(0.4f, 0.6f, sensitivity = 1.0f)
        val drained = coalescer.drain()
        assertNotNull(drained)
        assertEquals(1.toShort(), drained!!.dx)
        assertEquals(1.toShort(), drained.dy)
        assertTrue(drained.coalesced)
    }

    @Test
    fun pointerCoalescer_singleSampleSetsCoalescedFalse_andClampsExtremes() {
        val coalescer = PointerDeltaCoalescer()
        coalescer.add(50_000f, -50_000f, sensitivity = 1.0f)
        val drained = coalescer.drain()
        assertNotNull(drained)
        assertEquals(Short.MAX_VALUE, drained!!.dx)
        assertEquals(Short.MIN_VALUE, drained.dy)
        assertFalse(drained.coalesced)
    }

    @Test
    fun scrollCoalescer_accumulatesAndDrains() {
        val scroll = ScrollDeltaCoalescer()
        scroll.add(0.1f, 0.1f, scale = 1.0f)
        assertNull(scroll.drain())

        scroll.add(0.0f, 10.0f, scale = 2.0f)
        val drained = scroll.drain()
        assertNotNull(drained)
        assertEquals(0.toShort(), drained!!.first)
        // Scaled by 0.45 gentle factor: (0.1 + 20.0) * 0.45 = 9.045 -> 9
        assertEquals(9.toShort(), drained.second)
    }

    @Test
    fun sharedFastPathSeq_wrapsCleanlyAcrossOpcodes() {
        var seq: UShort = 65535u
        fun nextSeq(): UShort = seq.also { seq = (seq + 1u).toUShort() }

        val p = BinaryFrameCodec.decode(
            BinaryFrameCodec.encode(BinaryFrame.PointerDelta(nextSeq(), 5, -3, false, true))
        )
        val s = BinaryFrameCodec.decode(
            BinaryFrameCodec.encode(BinaryFrame.ScrollDelta(nextSeq(), 0, -120))
        )
        val b = BinaryFrameCodec.decode(
            BinaryFrameCodec.encode(BinaryFrame.ButtonEvent(nextSeq(), MouseButtonCode.LEFT, MouseButtonAction.CLICK))
        )

        assertEquals(65535u.toUShort(), p.sequence)
        assertEquals(0u.toUShort(), s.sequence)
        assertEquals(1u.toUShort(), b.sequence)
    }
}
