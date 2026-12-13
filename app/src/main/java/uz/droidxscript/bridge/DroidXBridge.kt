package uz.droidxscript.bridge

import android.util.Log
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.Message
import androidx.javascriptengine.MessagePort
import androidx.javascriptengine.MessagePortClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the bidirectional AndroidX MessagePort channel for a single JavaScriptIsolate.
 */
class DroidXBridge(
    private val scriptId: String,
    private val dispatcher: BridgeDispatcher,
    private val onConsoleEvent: (level: String, message: String) -> Unit,
    private val onBridgeWarning: (String) -> Unit,
    val sessionId: String = "$scriptId#${UUID.randomUUID()}",
    private val onSessionClosed: (String) -> Unit = {},
    capabilityChecker: (namespace: String) -> Boolean = { true },
) : Closeable {

    private val closed = AtomicBoolean(false)
    private val postLock = Any()
    private val bridgeContext = BridgeContext(
        scriptId = scriptId,
        sessionId = sessionId,
        isCancelled = { closed.get() },
        postEvent = ::postEvent,
        capabilityChecker = capabilityChecker,
    )
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DroidXBridge").apply { isDaemon = true }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var messagePort: MessagePort? = null

    /**
     * Attaches a MessagePort channel named [BRIDGE_PORT_NAME] to [isolate].
     * Caller must verify [JavaScriptSandbox.JS_FEATURE_MESSAGE_PORTS] is supported.
     */
    fun attach(sandbox: JavaScriptSandbox, isolate: JavaScriptIsolate) {
        check(!closed.get()) { "DroidXBridge is already closed" }
        check(messagePort == null) { "DroidXBridge is already attached" }
        check(sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_MESSAGE_PORTS)) {
            "JS_FEATURE_MESSAGE_PORTS is not supported on this device"
        }

        val client = MessagePortClient { message ->
            if (closed.get()) return@MessagePortClient
            handleInboundMessage(message)
        }
        messagePort = isolate.createMessageChannel(BRIDGE_PORT_NAME, executor, client)
    }

    private fun handleInboundMessage(message: Message) {
        when (message.type) {
            Message.TYPE_STRING -> handleStringPayload(message.string)
            Message.TYPE_ARRAY_BUFFER -> {
                onBridgeWarning("Ignored unexpected ArrayBuffer message on bridge")
            }
            else -> {
                onBridgeWarning("Ignored unsupported Message type: ${message.type}")
            }
        }
    }

    private fun handleStringPayload(raw: String) {
        when (val parsed = BridgeProtocol.parseInbound(raw)) {
            is ParseResult.Invalid -> {
                parsed.requestId?.let { reqId ->
                    postString(
                        BridgeProtocol.buildErrorResponse(
                            id = reqId,
                            code = parsed.code,
                            message = parsed.reason,
                        )
                    )
                }
                onBridgeWarning("Invalid bridge message: ${parsed.reason}")
            }

            is ParseResult.Valid -> when (val msg = parsed.message) {
                is InboundBridgeMessage.ConsoleEvent -> {
                    onConsoleEvent(msg.level, msg.message)
                }

                is InboundBridgeMessage.Request -> {
                    scope.launch {
                        if (closed.get()) return@launch
                        val rawResponse = dispatcher.dispatch(msg, bridgeContext)
                        if (!closed.get()) {
                            val responseJson = if (BridgeProtocol.exceedsMessageLimit(rawResponse)) {
                                BridgeProtocol.buildErrorResponse(
                                    id = msg.id,
                                    code = BridgeErrorCode.RESOURCE_LIMIT_EXCEEDED,
                                    message = "Bridge response exceeds maximum allowed size (${BridgeProtocol.MAX_MESSAGE_BYTES} bytes)",
                                )
                            } else {
                                rawResponse
                            }
                            postString(responseJson)
                        }
                    }
                }
            }
        }
    }

    fun postEvent(event: String, payload: JSONObject) {
        if (closed.get()) return
        val eventJson = BridgeProtocol.buildEvent(event, payload)
        if (BridgeProtocol.exceedsMessageLimit(eventJson)) {
            onBridgeWarning("Dropped oversized bridge event '$event'")
            return
        }
        postString(eventJson)
    }

    private fun postString(payload: String) {
        synchronized(postLock) {
            val port = messagePort ?: return
            if (closed.get()) return
            try {
                port.postMessage(Message.createStringMessage(payload))
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to post bridge response", t)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        try {
            messagePort?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "Error closing MessagePort", t)
        } finally {
            messagePort = null
            executor.shutdownNow()
            try {
                onSessionClosed(sessionId)
            } catch (t: Throwable) {
                Log.w(TAG, "Error releasing session on bridge close", t)
            }
        }
    }

    companion object {
        private const val TAG = "DroidXBridge"
        const val BRIDGE_PORT_NAME = "droidx_bridge"
    }
}
