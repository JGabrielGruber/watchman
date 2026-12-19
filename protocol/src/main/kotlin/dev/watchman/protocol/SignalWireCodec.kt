package dev.watchman.protocol

import dev.watchman.core.ChargeSource
import dev.watchman.core.SignalPayload
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalType
import java.nio.charset.StandardCharsets
import java.time.Instant

data class ProtocolEnvelope(
    val schemaVersion: Int = WatchmanPaths.PROTOCOL_VERSION,
    val id: String,
    val sourceNodeId: String,
    val signalType: String,
    val observedAtEpochMs: Long,
    val tags: List<String> = emptyList(),
    val fields: Map<String, String> = emptyMap(),
)

/**
 * Dependency-free, forward-compatible JSON codec for Wearable Data Layer payloads.
 * Unknown top-level fields are ignored during decode so watch/phone versions can evolve safely.
 */
object SignalWireCodec {

    fun toEnvelope(sample: SignalSample): ProtocolEnvelope {
        val fields = when (val payload = sample.payload) {
            is SignalPayload.Battery -> buildMap {
                put("percent", payload.percent.toString())
                put("isCharging", payload.isCharging.toString())
                put("isPowerSave", payload.isPowerSave.toString())
                payload.temperatureCelsius?.let { put("temperatureCelsius", it.toString()) }
                payload.health?.let { put("health", it) }
                put("chargeSource", payload.chargeSource.name)
            }
            is SignalPayload.Connectivity -> buildMap {
                put("isConnected", payload.isConnected.toString())
                payload.transport?.let { put("transport", it) }
            }
            is SignalPayload.CustomIntent -> buildMap {
                put("action", payload.action)
                payload.extras.forEach { (k, v) -> put("extra.$k", v) }
            }
        }
        return ProtocolEnvelope(
            schemaVersion = WatchmanPaths.PROTOCOL_VERSION,
            id = sample.id,
            sourceNodeId = sample.sourceNodeId,
            signalType = sample.type.name,
            observedAtEpochMs = sample.observedAt.toEpochMilli(),
            tags = sample.tags.sorted(),
            fields = fields,
        )
    }

    fun fromEnvelope(envelope: ProtocolEnvelope): Result<SignalSample> = runCatching {
        require(envelope.schemaVersion == WatchmanPaths.PROTOCOL_VERSION) {
            "Unsupported schemaVersion=${envelope.schemaVersion}, expected=${WatchmanPaths.PROTOCOL_VERSION}"
        }
        val type = SignalType.valueOf(envelope.signalType)
        val payload = when (type) {
            SignalType.BATTERY -> SignalPayload.Battery(
                percent = envelope.fields["percent"]?.toInt()
                    ?: error("Missing battery percent"),
                isCharging = envelope.fields["isCharging"]?.toBooleanStrict()
                    ?: error("Missing battery isCharging"),
                isPowerSave = envelope.fields["isPowerSave"]?.toBooleanStrictOrNull() ?: false,
                temperatureCelsius = envelope.fields["temperatureCelsius"]?.toDoubleOrNull(),
                health = envelope.fields["health"],
                chargeSource = envelope.fields["chargeSource"]
                    ?.let { runCatching { ChargeSource.valueOf(it) }.getOrNull() }
                    ?: ChargeSource.NONE,
            )
            SignalType.CONNECTIVITY -> SignalPayload.Connectivity(
                isConnected = envelope.fields["isConnected"]?.toBooleanStrict()
                    ?: error("Missing connectivity isConnected"),
                transport = envelope.fields["transport"],
            )
            SignalType.CUSTOM_INTENT -> SignalPayload.CustomIntent(
                action = envelope.fields["action"] ?: error("Missing custom intent action"),
                extras = envelope.fields
                    .filterKeys { it.startsWith("extra.") }
                    .mapKeys { (k, _) -> k.removePrefix("extra.") },
            )
        }
        SignalSample(
            id = envelope.id,
            sourceNodeId = envelope.sourceNodeId,
            type = type,
            observedAt = Instant.ofEpochMilli(envelope.observedAtEpochMs),
            payload = payload,
            tags = envelope.tags.toSet(),
        )
    }

    fun encode(sample: SignalSample): ByteArray =
        encodeJson(toEnvelope(sample)).toByteArray(StandardCharsets.UTF_8)

    fun decode(bytes: ByteArray): Result<SignalSample> = runCatching {
        val text = String(bytes, StandardCharsets.UTF_8)
        val env = decodeJson(text).getOrThrow()
        fromEnvelope(env).getOrThrow()
    }

    internal fun encodeJson(envelope: ProtocolEnvelope): String = buildString {
        append('{')
        append("\"schemaVersion\":").append(envelope.schemaVersion).append(',')
        append("\"id\":").append(quote(envelope.id)).append(',')
        append("\"sourceNodeId\":").append(quote(envelope.sourceNodeId)).append(',')
        append("\"signalType\":").append(quote(envelope.signalType)).append(',')
        append("\"observedAtEpochMs\":").append(envelope.observedAtEpochMs).append(',')
        append("\"tags\":[")
        envelope.tags.forEachIndexed { idx, tag ->
            if (idx > 0) append(',')
            append(quote(tag))
        }
        append("],")
        append("\"fields\":{")
        var first = true
        for ((k, v) in envelope.fields) {
            if (!first) append(',')
            first = false
            append(quote(k)).append(':').append(quote(v))
        }
        append("}}")
    }

    internal fun decodeJson(json: String): Result<ProtocolEnvelope> = runCatching {
        val root = MiniJsonParser(json).parseObject()
        val schemaVersion = (root["schemaVersion"] as? Number)?.toInt()
            ?: error("Missing schemaVersion")
        val id = root["id"] as? String ?: error("Missing id")
        val sourceNodeId = root["sourceNodeId"] as? String ?: error("Missing sourceNodeId")
        val signalType = root["signalType"] as? String ?: error("Missing signalType")
        val observedAtEpochMs = (root["observedAtEpochMs"] as? Number)?.toLong()
            ?: error("Missing observedAtEpochMs")

        @Suppress("UNCHECKED_CAST")
        val tags = (root["tags"] as? List<Any?>)?.map { it.toString() } ?: emptyList()

        @Suppress("UNCHECKED_CAST")
        val fields = (root["fields"] as? Map<String, Any?>)
            ?.mapValues { (_, v) -> v?.toString().orEmpty() }
            ?: emptyMap()

        ProtocolEnvelope(
            schemaVersion = schemaVersion,
            id = id,
            sourceNodeId = sourceNodeId,
            signalType = signalType,
            observedAtEpochMs = observedAtEpochMs,
            tags = tags,
            fields = fields,
        )
    }

    private fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }
}

private class MiniJsonParser(private val src: String) {
    private var i = 0

    fun parseObject(): Map<String, Any?> {
        skipWs()
        expect('{')
        val map = linkedMapOf<String, Any?>()
        skipWs()
        if (peek() == '}') {
            i++
            return map
        }
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            expect(':')
            skipWs()
            map[key] = parseValue()
            skipWs()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    return map
                }
                else -> error("Expected ',' or '}' at index $i")
            }
        }
    }

    private fun parseValue(): Any? {
        skipWs()
        return when (val ch = peek()) {
            '"' -> parseString()
            '{' -> parseObject()
            '[' -> parseArray()
            't' -> {
                expectLiteral("true"); true
            }
            'f' -> {
                expectLiteral("false"); false
            }
            'n' -> {
                expectLiteral("null"); null
            }
            '-', in '0'..'9' -> parseNumber()
            else -> error("Unexpected char '$ch' at index $i")
        }
    }

    private fun parseArray(): List<Any?> {
        expect('[')
        val list = mutableListOf<Any?>()
        skipWs()
        if (peek() == ']') {
            i++
            return list
        }
        while (true) {
            skipWs()
            list += parseValue()
            skipWs()
            when (peek()) {
                ',' -> i++
                ']' -> {
                    i++
                    return list
                }
                else -> error("Expected ',' or ']' at index $i")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (i < src.length) {
            val ch = src[i++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= src.length) error("Unterminated escape")
                    when (val esc = src[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            require(i + 4 <= src.length) { "Incomplete unicode escape" }
                            val code = src.substring(i, i + 4).toInt(16)
                            sb.append(code.toChar())
                            i += 4
                        }
                        else -> error("Invalid escape '\\$esc'")
                    }
                }
                else -> sb.append(ch)
            }
        }
        error("Unterminated string")
    }

    private fun parseNumber(): Number {
        val start = i
        if (peek() == '-') i++
        while (i < src.length && src[i].isDigit()) i++
        var isFloat = false
        if (i < src.length && src[i] == '.') {
            isFloat = true
            i++
            while (i < src.length && src[i].isDigit()) i++
        }
        if (i < src.length && (src[i] == 'e' || src[i] == 'E')) {
            isFloat = true
            i++
            if (i < src.length && (src[i] == '+' || src[i] == '-')) i++
            while (i < src.length && src[i].isDigit()) i++
        }
        val token = src.substring(start, i)
        return if (isFloat) token.toDouble() else token.toLong()
    }

    private fun expect(ch: Char) {
        if (peek() != ch) error("Expected '$ch' at index $i")
        i++
    }

    private fun expectLiteral(literal: String) {
        require(src.startsWith(literal, i)) { "Expected '$literal' at index $i" }
        i += literal.length
    }

    private fun skipWs() {
        while (i < src.length && src[i].isWhitespace()) i++
    }

    private fun peek(): Char = if (i < src.length) src[i] else '\u0000'
}
