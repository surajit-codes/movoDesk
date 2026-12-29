package com.movodesk.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class GoldenVectorTest {
    private fun loadVectors() = Json.parseToJsonElement(
        File("../../../protocol/test-vectors/v1-vectors.json").also {
            assertTrue("Golden vectors file not found at ${it.absolutePath}", it.exists())
        }.readText()
    ).jsonObject

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.isEmpty()) return ByteArray(0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun controlEnvelopes_matchGoldenVectors() {
        val vectors = loadVectors()["controlEnvelopes"]!!.jsonArray
        for (elem in vectors) {
            val obj = elem.jsonObject
            val rawJson = obj["json"]!!.jsonPrimitive.content
            val env = ControlEnvelopeCodec.decode(rawJson)

            assertEquals(obj["expectedV"]!!.jsonPrimitive.int, env.version)
            assertEquals(obj["expectedType"]!!.jsonPrimitive.content, env.type)
            val expectedId = obj["expectedId"]!!.jsonPrimitive
            if (expectedId.isString) {
                assertEquals(expectedId.content, env.id)
            } else {
                assertNull(env.id)
            }
            assertEquals(obj["expectedSeq"]!!.jsonPrimitive.long.toUInt(), env.sequence)
            assertEquals(obj["expectedTs"]!!.jsonPrimitive.long, env.timestampMs)

            val roundTrip = ControlEnvelopeCodec.decode(ControlEnvelopeCodec.encode(env))
            assertEquals(env.type, roundTrip.type)
            assertEquals(env.sequence, roundTrip.sequence)
        }
    }

    @Test
    fun controlEnvelope_rejectsOversizedAndZeroSeq() {
        val huge = "a".repeat(ProtocolConstants.MAX_JSON_FRAME_BYTES + 1)
        try {
            ControlEnvelopeCodec.decode(huge)
            fail("Expected oversized JSON rejection")
        } catch (_: IllegalArgumentException) {
            // Expected
        }

        val zeroSeq = """{"v":1,"type":"session.ping","id":null,"seq":0,"ts":1,"payload":{}}"""
        try {
            ControlEnvelopeCodec.decode(zeroSeq)
            fail("Expected seq=0 rejection")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    @Test
    fun binaryFrames_matchGoldenVectors() {
        val vectors = loadVectors()["binaryFrames"]!!.jsonArray
        for (elem in vectors) {
            val obj = elem.jsonObject
            val expectedBytes = hexToBytes(obj["hex"]!!.jsonPrimitive.content)
            val decoded = BinaryFrameCodec.decode(expectedBytes)
            assertArrayEquals(expectedBytes, BinaryFrameCodec.encode(decoded))
            assertEquals(obj["seq"]!!.jsonPrimitive.int.toUShort(), decoded.sequence)

            when (decoded) {
                is BinaryFrame.PointerDelta -> {
                    assertEquals(obj["dx"]!!.jsonPrimitive.int.toShort(), decoded.dx)
                    assertEquals(obj["dy"]!!.jsonPrimitive.int.toShort(), decoded.dy)
                    assertEquals(obj["isAirMouse"]!!.jsonPrimitive.boolean, decoded.isAirMouse)
                    assertEquals(obj["coalesced"]!!.jsonPrimitive.boolean, decoded.coalesced)
                }
                is BinaryFrame.ScrollDelta -> {
                    assertEquals(obj["scrollX"]!!.jsonPrimitive.int.toShort(), decoded.scrollX)
                    assertEquals(obj["scrollY"]!!.jsonPrimitive.int.toShort(), decoded.scrollY)
                }
                is BinaryFrame.ButtonEvent -> {
                    assertEquals(
                        MouseButtonCode.fromWire(obj["button"]!!.jsonPrimitive.int.toUByte()),
                        decoded.button
                    )
                    assertEquals(
                        MouseButtonAction.fromWire(obj["action"]!!.jsonPrimitive.int.toUByte()),
                        decoded.action
                    )
                }
                is BinaryFrame.GamepadState -> {
                    assertEquals(obj["buttons"]!!.jsonPrimitive.int.toUShort(), decoded.buttons)
                    assertEquals(obj["lx"]!!.jsonPrimitive.int.toShort(), decoded.leftStickX)
                    assertEquals(obj["ly"]!!.jsonPrimitive.int.toShort(), decoded.leftStickY)
                    assertEquals(obj["rx"]!!.jsonPrimitive.int.toShort(), decoded.rightStickX)
                    assertEquals(obj["ry"]!!.jsonPrimitive.int.toShort(), decoded.rightStickY)
                    assertEquals(obj["lt"]!!.jsonPrimitive.int.toUByte(), decoded.leftTrigger)
                    assertEquals(obj["rt"]!!.jsonPrimitive.int.toUByte(), decoded.rightTrigger)
                }
            }
        }
    }

    @Test
    fun malformedBinaryFrames_areRejected() {
        val vectors = loadVectors()["malformedBinaryFrames"]!!.jsonArray
        for (elem in vectors) {
            val bytes = hexToBytes(elem.jsonObject["hex"]!!.jsonPrimitive.content)
            try {
                BinaryFrameCodec.decode(bytes)
                fail("Expected rejection for ${elem.jsonObject["name"]}")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test
    fun replayWindow_matchesGoldenWraparoundSequence() {
        val vectors = loadVectors()["replayWindowCases"]!!.jsonArray
        val window = ReplayWindow()
        for (elem in vectors) {
            val obj = elem.jsonObject
            val seq = obj["seq"]!!.jsonPrimitive.int.toUShort()
            val expected = ReplayCheckResult.valueOf(obj["expected"]!!.jsonPrimitive.content)
            assertEquals(expected, window.checkAndRecord(seq))
        }
        window.reset()
        assertEquals(ReplayCheckResult.Accept, window.checkAndRecord(0u))
    }

    @Test
    fun ecdsaP1363DerConversion_matchesGoldenVectors() {
        val vectors = loadVectors()["ecdsaP1363DerVectors"]!!.jsonArray
        for (elem in vectors) {
            val obj = elem.jsonObject
            val p1363 = hexToBytes(obj["p1363Hex"]!!.jsonPrimitive.content)
            val expectedDer = hexToBytes(obj["derHex"]!!.jsonPrimitive.content)
            assertArrayEquals(expectedDer, EcdsaSignatureFormat.p1363ToDer(p1363))
            assertArrayEquals(p1363, EcdsaSignatureFormat.derToP1363(expectedDer))
        }
    }

    @Test
    fun transcriptBuilder_usesBigEndianLengthPrefixing() {
        val bytes = TranscriptBuilder()
            .appendUtf8("MovoDesk-Auth-v1")
            .appendBytes(byteArrayOf(0x0A, 0x0B))
            .build()

        assertEquals(22, bytes.size)
        assertEquals(0x00.toByte(), bytes[0])
        assertEquals(16.toByte(), bytes[1])
        assertEquals(0x00.toByte(), bytes[18])
        assertEquals(0x02.toByte(), bytes[19])
        assertEquals(0x0A.toByte(), bytes[20])
        assertEquals(0x0B.toByte(), bytes[21])
    }
}
