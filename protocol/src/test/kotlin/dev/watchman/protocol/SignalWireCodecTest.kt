package dev.watchman.protocol

import dev.watchman.core.ChargeSource
import dev.watchman.core.SignalPayload
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalTags
import dev.watchman.core.SignalType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.Instant

class SignalWireCodecTest {

    @Test
    fun `round-trips battery signal with tags and metadata`() {
        val sample = SignalSample(
            id = "evt-001",
            sourceNodeId = "galaxy-watch-7",
            type = SignalType.BATTERY,
            observedAt = Instant.ofEpochMilli(1797692400123L),
            payload = SignalPayload.Battery(
                percent = 19,
                isCharging = false,
                isPowerSave = true,
                temperatureCelsius = 31.5,
                health = "GOOD",
                chargeSource = ChargeSource.NONE,
            ),
            tags = setOf(SignalTags.MANUAL, SignalTags.SYNTHETIC),
        )

        val encoded = SignalWireCodec.encode(sample)
        val decoded = SignalWireCodec.decode(encoded).getOrThrow()

        assertEquals(sample, decoded)
    }

    @Test
    fun `round-trips custom intent with escaped strings`() {
        val sample = SignalSample(
            id = "evt-002",
            sourceNodeId = "galaxy-watch-7",
            type = SignalType.CUSTOM_INTENT,
            observedAt = Instant.ofEpochMilli(1797692405000L),
            payload = SignalPayload.CustomIntent(
                action = "com.example.WATCH_STATE",
                extras = mapOf("note" to "line1\n\"quoted\"\\end"),
            ),
            tags = emptySet(),
        )

        val decoded = SignalWireCodec.decode(SignalWireCodec.encode(sample)).getOrThrow()
        assertEquals(sample, decoded)
    }

    @Test
    fun `ignores unknown future top-level json fields`() {
        val json = """
            {
              "schemaVersion": 1,
              "id": "evt-003",
              "sourceNodeId": "watch-7",
              "signalType": "CONNECTIVITY",
              "observedAtEpochMs": 1797692410000,
              "futureField": {"nested": [1, 2, true, null]},
              "tags": ["reconnect_sync"],
              "fields": {"isConnected": "true", "transport": "BLUETOOTH"}
            }
        """.trimIndent()

        val decoded = SignalWireCodec.decode(json.toByteArray(StandardCharsets.UTF_8)).getOrThrow()
        assertEquals("evt-003", decoded.id)
        assertEquals(SignalType.CONNECTIVITY, decoded.type)
        assertEquals(SignalPayload.Connectivity(true, "BLUETOOTH"), decoded.payload)
        assertEquals(setOf(SignalTags.RECONNECT_SYNC), decoded.tags)
    }

    @Test
    fun `rejects unsupported schema version`() {
        val json = """
            {
              "schemaVersion": 99,
              "id": "evt-004",
              "sourceNodeId": "watch-7",
              "signalType": "BATTERY",
              "observedAtEpochMs": 1797692410000,
              "tags": [],
              "fields": {"percent": "50", "isCharging": "false"}
            }
        """.trimIndent()

        val result = SignalWireCodec.decode(json.toByteArray(StandardCharsets.UTF_8))
        assertTrue(result.isFailure)
    }
}
