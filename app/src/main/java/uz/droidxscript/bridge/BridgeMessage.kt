package uz.droidxscript.bridge

import org.json.JSONException
import org.json.JSONObject

/**
 * Error codes returned over the JSON-RPC bridge.
 */
enum class BridgeErrorCode {
    INVALID_MESSAGE,
    METHOD_NOT_FOUND,
    INVALID_ARGS,
    QUOTA_EXCEEDED,
    STORAGE_ERROR,
    ACCESS_DENIED,
    PERMISSION_DENIED,
    CLASS_NOT_FOUND,
    HANDLE_NOT_FOUND,
    INVOCATION_ERROR,
    RESOURCE_LIMIT_EXCEEDED,
    TIMEOUT,
    NETWORK_ERROR,
    IO_ERROR,
    UNSUPPORTED,
    CANCELLED,
    INTERNAL_ERROR,
}

/**
 * Validated message sent from JavaScript to the Kotlin host over MessagePort.
 */
sealed class InboundBridgeMessage {
    data class Request(
        val id: String,
        val method: String,
        val args: JSONObject,
    ) : InboundBridgeMessage()

    data class ConsoleEvent(
        val level: String,
        val message: String,
    ) : InboundBridgeMessage()
}

/**
 * Outcome of parsing and validating a raw inbound bridge JSON string.
 */
sealed class ParseResult {
    data class Valid(val message: InboundBridgeMessage) : ParseResult()

    data class Invalid(
        val requestId: String?,
        val code: BridgeErrorCode,
        val reason: String,
    ) : ParseResult()
}

/**
 * JSON-RPC and event protocol validator/serializer for the Kotlin <-> JavaScript bridge.
 */
object BridgeProtocol {
    const val MAX_MESSAGE_BYTES = 1_048_576
    const val MAX_ID_LENGTH = 128
    const val MAX_METHOD_LENGTH = 128

    private val VALID_CONSOLE_LEVELS = setOf("log", "info", "warn", "error", "clear")

    internal fun exceedsMessageLimit(text: String): Boolean {
        // UTF-8 uses 1..3 bytes per UTF-16 code unit. A supplementary character
        // uses four bytes for a pair. Keep the platform encoder for ambiguous sizes.
        if (text.length <= MAX_MESSAGE_BYTES / 3) return false
        if (text.length > MAX_MESSAGE_BYTES) return true
        return text.toByteArray(Charsets.UTF_8).size > MAX_MESSAGE_BYTES
    }

    fun parseInbound(raw: String): ParseResult {
        if (exceedsMessageLimit(raw)) {
            return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Bridge message exceeds maximum allowed size ($MAX_MESSAGE_BYTES bytes)",
            )
        }

        val json = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Malformed JSON bridge message",
            )
        }

        val optId = (json.opt("id") as? String)?.takeIf {
            it.isNotBlank() && it.length <= MAX_ID_LENGTH
        }

        val type = json.opt("type") as? String
            ?: return ParseResult.Invalid(
                requestId = optId,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Missing or invalid 'type' field",
            )

        return when (type) {
            "request" -> parseRequest(json)
            "event" -> parseEvent(json)
            else -> ParseResult.Invalid(
                requestId = optId,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Unsupported bridge message type: $type",
            )
        }
    }

    private fun parseRequest(json: JSONObject): ParseResult {
        val id = json.opt("id") as? String
        if (id.isNullOrBlank() || id.length > MAX_ID_LENGTH) {
            return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Request missing valid string 'id'",
            )
        }

        val method = json.opt("method") as? String
        if (method.isNullOrBlank() || method.length > MAX_METHOD_LENGTH) {
            return ParseResult.Invalid(
                requestId = id,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Request missing valid string 'method'",
            )
        }

        val args = when (val rawArgs = json.opt("args")) {
            null, JSONObject.NULL -> JSONObject()
            is JSONObject -> rawArgs
            else -> return ParseResult.Invalid(
                requestId = id,
                code = BridgeErrorCode.INVALID_ARGS,
                reason = "Request 'args' must be a JSON object",
            )
        }

        return ParseResult.Valid(
            InboundBridgeMessage.Request(
                id = id,
                method = method,
                args = args,
            )
        )
    }

    private fun parseEvent(json: JSONObject): ParseResult {
        val eventName = json.opt("event") as? String
        if (eventName != "console") {
            return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Unsupported bridge event: $eventName",
            )
        }

        val payload = json.opt("payload") as? JSONObject
            ?: return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Console event missing 'payload' object",
            )

        val level = payload.opt("level") as? String
        if (level == null || level !in VALID_CONSOLE_LEVELS) {
            return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Invalid console event level: $level",
            )
        }

        val message = payload.opt("message") as? String
            ?: return ParseResult.Invalid(
                requestId = null,
                code = BridgeErrorCode.INVALID_MESSAGE,
                reason = "Console event missing string 'message'",
            )

        return ParseResult.Valid(
            InboundBridgeMessage.ConsoleEvent(
                level = level,
                message = message,
            )
        )
    }

    fun buildSuccessResponse(id: String, result: JSONObject): String {
        return JSONObject()
            .put("id", id)
            .put("type", "response")
            .put("success", true)
            .put("result", result)
            .toString()
    }

    fun buildErrorResponse(id: String, code: BridgeErrorCode, message: String): String {
        val errorObj = JSONObject()
            .put("code", code.name)
            .put("message", message)

        return JSONObject()
            .put("id", id)
            .put("type", "response")
            .put("success", false)
            .put("error", errorObj)
            .toString()
    }

    fun buildEvent(event: String, payload: JSONObject): String {
        return JSONObject()
            .put("type", "event")
            .put("event", event)
            .put("payload", payload)
            .toString()
    }
}
