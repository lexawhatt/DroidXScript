package uz.droidxscript.server

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class ActiveServerInfo(
    val serverId: String,
    val sessionId: String,
    val ownerId: String,
    val host: String,
    val port: Int,
    val url: String,
    val lanUrls: List<String>,
    val requestCount: Int,
    val startedAtMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("serverId", serverId)
        .put("host", host)
        .put("port", port)
        .put("url", url)
        .put("lanUrls", JSONArray(lanUrls))
        .put("requestCount", requestCount)
        .put("startedAtMs", startedAtMs)
}

data class InboundHttpRequest(
    val requestId: String,
    val serverId: String,
    val sessionId: String,
    val method: String,
    val path: String,
    val rawUrl: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val bodyText: String,
    val bodyBase64: String,
    val remoteAddress: String,
    val queryAll: Map<String, List<String>> = query.mapValues { listOf(it.value) },
) {
    fun toJson(): JSONObject {
        val queryObj = JSONObject()
        for ((k, v) in query) {
            queryObj.put(k, v)
        }
        val queryAllObj = JSONObject()
        for ((k, list) in queryAll) {
            queryAllObj.put(k, JSONArray(list))
        }
        val headersObj = JSONObject()
        for ((k, v) in headers) {
            headersObj.put(k, v)
        }
        return JSONObject()
            .put("requestId", requestId)
            .put("serverId", serverId)
            .put("method", method)
            .put("path", path)
            .put("url", rawUrl)
            .put("query", queryObj)
            .put("queryAll", queryAllObj)
            .put("headers", headersObj)
            .put("body", bodyText)
            .put("bodyBase64", bodyBase64)
            .put("remoteAddress", remoteAddress)
    }
}

data class OutboundHttpResponse(
    val status: Int = 200,
    val statusText: String = "",
    val headers: Map<String, String> = emptyMap(),
    val bodyBytes: ByteArray = ByteArray(0),
)

/**
 * Pure Kotlin `ServerSocket`-based HTTP/1.1 local and LAN server manager scoped by isolate session,
 * supporting ephemeral or fixed ports, query/header/chunked body parsing, bounded concurrency,
 * response timeouts, and deterministic socket cleanup when an isolate stops or resets.
 */
class LocalHttpServerManager(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    val maxServersPerSession: Int = MAX_SERVERS_PER_SESSION,
    val maxTotalServers: Int = MAX_TOTAL_SERVERS,
    val maxBodyBytes: Int = MAX_BODY_BYTES,
    val requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS,
) {
    private class ManagedServer(
        val serverId: String,
        val sessionId: String,
        val ownerId: String,
        val host: String,
        val port: Int,
        val url: String,
        val lanUrls: List<String>,
        val socket: ServerSocket,
        val semaphore: Semaphore,
        val onRequest: (InboundHttpRequest) -> Unit,
        val startedAtMs: Long,
        val requestCounter: AtomicInteger = AtomicInteger(0),
        @Volatile var acceptJob: Job? = null,
    ) {
        fun toInfo(): ActiveServerInfo = ActiveServerInfo(
            serverId = serverId,
            sessionId = sessionId,
            ownerId = ownerId,
            host = host,
            port = port,
            url = url,
            lanUrls = lanUrls,
            requestCount = requestCounter.get(),
            startedAtMs = startedAtMs,
        )
    }

    private data class PendingRequest(
        val sessionId: String,
        val serverId: String,
        val deferred: CompletableDeferred<OutboundHttpResponse>,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val serversLock = Any()
    private val servers = LinkedHashMap<String, ManagedServer>()
    private val pendingRequests = ConcurrentHashMap<String, PendingRequest>()
    private val nextServerSeq = AtomicLong(0L)
    private val nextRequestSeq = AtomicLong(0L)
    private val lastRequestPublishMs = AtomicLong(0L)

    private val _activeServers = MutableStateFlow<List<ActiveServerInfo>>(emptyList())
    val activeServers: StateFlow<List<ActiveServerInfo>> = _activeServers.asStateFlow()

    suspend fun startServer(
        sessionId: String,
        ownerId: String,
        host: String = "127.0.0.1",
        port: Int = 0,
        onRequest: (InboundHttpRequest) -> Unit,
    ): ActiveServerInfo = withContext(ioDispatcher) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val normalizedHost = normalizeBindHost(host)
        require(port == 0 || port in MIN_USER_PORT..MAX_PORT) {
            "Port must be 0 (ephemeral) or between $MIN_USER_PORT and $MAX_PORT"
        }

        synchronized(serversLock) {
            require(servers.size < maxTotalServers) {
                "Global local HTTP server limit ($maxTotalServers) reached"
            }
            val sessionCount = servers.values.count { it.sessionId == sessionId }
            require(sessionCount < maxServersPerSession) {
                "Per-session HTTP server limit ($maxServersPerSession) reached"
            }
        }

        val serverSocket = ServerSocket()
        try {
            serverSocket.reuseAddress = true
            serverSocket.bind(InetSocketAddress(InetAddress.getByName(normalizedHost), port))
        } catch (t: Throwable) {
            runCatching { serverSocket.close() }
            throw t
        }

        val actualPort = serverSocket.localPort
        val serverId = "srv-${nextServerSeq.incrementAndGet()}"
        val lanUrls = if (normalizedHost == "0.0.0.0") {
            discoverLanUrls(actualPort)
        } else {
            emptyList()
        }
        val primaryUrl = "http://127.0.0.1:$actualPort"

        val managed = ManagedServer(
            serverId = serverId,
            sessionId = sessionId,
            ownerId = ownerId,
            host = normalizedHost,
            port = actualPort,
            url = primaryUrl,
            lanUrls = lanUrls,
            socket = serverSocket,
            semaphore = Semaphore(MAX_CONCURRENT_CONNECTIONS),
            onRequest = onRequest,
            startedAtMs = System.currentTimeMillis(),
        )

        synchronized(serversLock) {
            if (servers.size >= maxTotalServers ||
                servers.values.count { it.sessionId == sessionId } >= maxServersPerSession
            ) {
                runCatching { serverSocket.close() }
                throw IllegalStateException("HTTP server limit exceeded")
            }
            servers[serverId] = managed
            publishActiveServersLocked()
        }

        managed.acceptJob = scope.launch {
            runAcceptLoop(managed)
        }
        managed.toInfo()
    }

    fun completeRequest(
        sessionId: String,
        requestId: String,
        response: OutboundHttpResponse,
    ): Boolean {
        val pending = pendingRequests.remove(requestId) ?: return false
        if (pending.sessionId != sessionId) {
            // Do not allow another session to hijack a pending response
            pendingRequests.putIfAbsent(requestId, pending)
            return false
        }
        return pending.deferred.complete(response)
    }

    fun listServersForSession(sessionId: String? = null): List<ActiveServerInfo> {
        synchronized(serversLock) {
            return servers.values
                .filter { sessionId == null || it.sessionId == sessionId }
                .map { it.toInfo() }
        }
    }

    fun stopServer(sessionId: String?, serverId: String): Boolean {
        val removed = synchronized(serversLock) {
            val target = servers[serverId] ?: return@synchronized null
            if (sessionId != null && target.sessionId != sessionId) {
                return@synchronized null
            }
            servers.remove(serverId)
            publishActiveServersLocked()
            target
        } ?: return false

        closeManagedServer(removed)
        return true
    }

    fun releaseSession(sessionId: String): Int {
        val removed = synchronized(serversLock) {
            val targets = servers.values.filter { it.sessionId == sessionId }
            for (srv in targets) {
                servers.remove(srv.serverId)
            }
            if (targets.isNotEmpty()) {
                publishActiveServersLocked()
            }
            targets
        }
        for (srv in removed) {
            closeManagedServer(srv)
        }
        return removed.size
    }

    fun shutdown() {
        val all = synchronized(serversLock) {
            val copy = servers.values.toList()
            servers.clear()
            publishActiveServersLocked()
            copy
        }
        for (srv in all) {
            closeManagedServer(srv)
        }
        scope.cancel()
    }

    private fun closeManagedServer(managed: ManagedServer) {
        managed.acceptJob?.cancel()
        runCatching { managed.socket.close() }
        val iterator = pendingRequests.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.serverId == managed.serverId) {
                iterator.remove()
                entry.value.deferred.complete(
                    OutboundHttpResponse(
                        status = 503,
                        statusText = "Service Unavailable",
                        bodyBytes = "Server stopped".toByteArray(Charsets.UTF_8),
                    )
                )
            }
        }
    }

    private suspend fun runAcceptLoop(managed: ManagedServer) {
        while (!managed.socket.isClosed) {
            val client = try {
                managed.socket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                if (managed.socket.isClosed) break
                continue
            }
            scope.launch {
                managed.semaphore.withPermit {
                    handleClientConnection(managed, client)
                }
            }
        }
    }

    private suspend fun handleClientConnection(managed: ManagedServer, socket: Socket) {
        try {
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream(), 8192)
            val output = socket.getOutputStream()

            val parsed = try {
                parseHttpRequest(input, socket, managed)
            } catch (tooLarge: PayloadTooLargeException) {
                writeHttpResponse(
                    output = output,
                    method = "",
                    response = OutboundHttpResponse(
                        status = 413,
                        statusText = "Payload Too Large",
                        headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
                        bodyBytes = (tooLarge.message ?: "Payload Too Large").toByteArray(Charsets.UTF_8),
                    ),
                )
                return
            } catch (badReq: BadHttpRequestException) {
                writeHttpResponse(
                    output = output,
                    method = "",
                    response = OutboundHttpResponse(
                        status = 400,
                        statusText = "Bad Request",
                        headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
                        bodyBytes = (badReq.message ?: "Bad Request").toByteArray(Charsets.UTF_8),
                    ),
                )
                return
            } catch (_: SocketTimeoutException) {
                writeHttpResponse(
                    output = output,
                    method = "",
                    response = OutboundHttpResponse(
                        status = 408,
                        statusText = "Request Timeout",
                        bodyBytes = "Request timeout".toByteArray(Charsets.UTF_8),
                    ),
                )
                return
            } ?: return

            managed.requestCounter.incrementAndGet()
            val nowMs = System.currentTimeMillis()
            val prevPublish = lastRequestPublishMs.get()
            if (nowMs - prevPublish >= REQUEST_PUBLISH_THROTTLE_MS &&
                lastRequestPublishMs.compareAndSet(prevPublish, nowMs)
            ) {
                publishActiveServersSnapshot()
            }

            val deferred = CompletableDeferred<OutboundHttpResponse>()
            pendingRequests[parsed.requestId] = PendingRequest(
                sessionId = managed.sessionId,
                serverId = managed.serverId,
                deferred = deferred,
            )

            try {
                managed.onRequest(parsed)
                val response = withTimeoutOrNull(requestTimeoutMs) {
                    deferred.await()
                } ?: OutboundHttpResponse(
                    status = 504,
                    statusText = "Gateway Timeout",
                    headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
                    bodyBytes = "Script handler timed out".toByteArray(Charsets.UTF_8),
                )
                writeHttpResponse(output = output, method = parsed.method, response = response)
            } finally {
                pendingRequests.remove(parsed.requestId)
            }
        } catch (_: Throwable) {
            // Connection closed / client disconnected
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun parseHttpRequest(
        input: BufferedInputStream,
        socket: Socket,
        managed: ManagedServer,
    ): InboundHttpRequest? {
        val requestLine = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return null
        if (requestLine.isEmpty()) return null

        val parts = requestLine.split(' ', limit = 3)
        if (parts.size < 2) {
            throw BadHttpRequestException("Malformed HTTP request line")
        }
        val method = parts[0].trim().uppercase()
        val rawUrl = parts[1].trim()
        if (method.isEmpty() || rawUrl.isEmpty()) {
            throw BadHttpRequestException("Malformed HTTP request target")
        }

        val qIdx = rawUrl.indexOf('?')
        val rawPath = if (qIdx >= 0) rawUrl.substring(0, qIdx) else rawUrl
        val rawQuery = if (qIdx >= 0) rawUrl.substring(qIdx + 1) else ""
        val decodedPath = percentDecodePath(rawPath).ifEmpty { "/" }
        val (queryMap, queryAllMap) = parseQueryStringAll(rawQuery)

        val headers = LinkedHashMap<String, String>()
        var headerBytes = requestLine.length + 2
        while (true) {
            val line = readAsciiLine(input, MAX_HEADER_LINE_BYTES)
                ?: throw BadHttpRequestException("Unexpected EOF in HTTP headers")
            headerBytes += line.length + 2
            if (headerBytes > MAX_TOTAL_HEADER_BYTES) {
                throw BadHttpRequestException("HTTP headers exceed $MAX_TOTAL_HEADER_BYTES bytes")
            }
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            val existing = headers[key]
            headers[key] = if (existing == null) value else "$existing, $value"
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase()
        val contentLengthHeader = headers["content-length"]
        val bodyBytes = when {
            transferEncoding != null && "chunked" in transferEncoding -> readChunkedBody(input, maxBodyBytes)
            contentLengthHeader != null -> {
                val len = contentLengthHeader.trim().toLongOrNull()
                    ?: throw BadHttpRequestException("Invalid Content-Length header")
                if (len < 0L) throw BadHttpRequestException("Negative Content-Length header")
                if (len > maxBodyBytes) {
                    throw PayloadTooLargeException("Request body ($len bytes) exceeds $maxBodyBytes byte limit")
                }
                readExactBytes(input, len.toInt())
            }
            else -> ByteArray(0)
        }

        val remote = socket.inetAddress?.hostAddress ?: "127.0.0.1"
        val requestId = "srvreq-${nextRequestSeq.incrementAndGet()}"
        return InboundHttpRequest(
            requestId = requestId,
            serverId = managed.serverId,
            sessionId = managed.sessionId,
            method = method,
            path = decodedPath,
            rawUrl = rawUrl,
            query = queryMap,
            headers = headers,
            bodyText = bodyBytes.toString(Charsets.UTF_8),
            bodyBase64 = if (bodyBytes.isEmpty()) "" else Base64.getEncoder().encodeToString(bodyBytes),
            remoteAddress = remote,
            queryAll = queryAllMap,
        )
    }

    private fun readChunkedBody(input: BufferedInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input, MAX_HEADER_LINE_BYTES)
                ?: throw BadHttpRequestException("Unexpected EOF in chunked body")
            val hexLen = sizeLine.substringBefore(';').trim()
            val chunkSize = hexLen.toIntOrNull(16)
                ?: throw BadHttpRequestException("Invalid chunk size '$hexLen'")
            if (chunkSize < 0) throw BadHttpRequestException("Negative chunk size")
            if (chunkSize == 0) {
                var trailerBytes = 0
                while (true) {
                    val trailer = readAsciiLine(input, MAX_HEADER_LINE_BYTES)
                        ?: throw BadHttpRequestException("Unexpected EOF in chunked trailers")
                    trailerBytes += trailer.length + 2
                    if (trailerBytes > MAX_TOTAL_HEADER_BYTES) {
                        throw BadHttpRequestException("HTTP trailers exceed $MAX_TOTAL_HEADER_BYTES bytes")
                    }
                    if (trailer.isEmpty()) break
                }
                break
            }
            // Compare against the remaining budget before allocating the chunk. Adding an
            // untrusted chunk size to out.size() can overflow Int and bypass the limit.
            if (chunkSize > maxBytes - out.size()) {
                throw PayloadTooLargeException("Chunked request body exceeds $maxBytes byte limit")
            }
            val chunk = readExactBytes(input, chunkSize)
            out.write(chunk)
            if (readAsciiLine(input, MAX_HEADER_LINE_BYTES) != "") {
                throw BadHttpRequestException("Missing chunk terminator")
            }
        }
        return out.toByteArray()
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        if (count == 0) return ByteArray(0)
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) {
                throw BadHttpRequestException("Unexpected EOF while reading request body")
            }
            offset += read
        }
        return buffer
    }

    private fun readAsciiLine(input: BufferedInputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            when (b) {
                -1 -> {
                    if (out.size() == 0) return null
                    throw BadHttpRequestException("Unexpected EOF in HTTP line")
                }
                '\n'.code -> break
                '\r'.code -> {
                    if (input.read() != '\n'.code) {
                        throw BadHttpRequestException("Invalid HTTP line ending")
                    }
                    break
                }
                else -> {
                    if (out.size() >= maxBytes) {
                        throw BadHttpRequestException("HTTP header line exceeds $maxBytes bytes")
                    }
                    out.write(b)
                }
            }
        }
        return out.toString(Charsets.US_ASCII.name())
    }

    private fun writeHttpResponse(
        output: OutputStream,
        method: String,
        response: OutboundHttpResponse,
    ) {
        val status = response.status.coerceIn(100, 599)
        val reason = response.statusText.ifBlank { defaultReasonPhrase(status) }
            .replace("\r", "")
            .replace("\n", "")
        val hasNoBody = method == "HEAD" || status == 204 || status == 304
        val body = if (hasNoBody) ByteArray(0) else response.bodyBytes

        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        var hasContentType = false
        for ((k, v) in response.headers) {
            val cleanKey = k.trim().replace("\r", "").replace("\n", "")
            val cleanVal = v.replace("\r", "").replace("\n", "")
            if (cleanKey.isEmpty()) continue
            val lower = cleanKey.lowercase()
            if (lower == "content-length" || lower == "connection" || lower == "transfer-encoding") {
                continue
            }
            if (lower == "content-type") hasContentType = true
            sb.append(cleanKey).append(": ").append(cleanVal).append("\r\n")
        }
        if (!hasContentType && body.isNotEmpty()) {
            sb.append("Content-Type: text/plain; charset=utf-8\r\n")
        }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")

        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun normalizeBindHost(rawHost: String): String {
        val trimmed = rawHost.trim().lowercase()
        return when (trimmed) {
            "", "127.0.0.1", "localhost" -> "127.0.0.1"
            "0.0.0.0" -> "0.0.0.0"
            else -> throw IllegalArgumentException("Host must be '127.0.0.1' (localhost) or '0.0.0.0' (LAN)")
        }
    }

    private fun parseQueryStringAll(rawQuery: String): Pair<Map<String, String>, Map<String, List<String>>> {
        if (rawQuery.isEmpty()) return emptyMap<String, String>() to emptyMap()
        val flat = LinkedHashMap<String, String>()
        val multi = LinkedHashMap<String, MutableList<String>>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val k = safeUrlDecode(if (eq >= 0) pair.substring(0, eq) else pair)
            val v = if (eq >= 0) safeUrlDecode(pair.substring(eq + 1)) else ""
            if (k.isNotEmpty()) {
                flat[k] = v
                multi.getOrPut(k) { ArrayList(2) }.add(v)
            }
        }
        return flat to multi
    }

    private fun percentDecodePath(rawPath: String): String {
        if ('%' !in rawPath) return rawPath
        val out = ByteArrayOutputStream(rawPath.length)
        var i = 0
        while (i < rawPath.length) {
            val ch = rawPath[i]
            if (ch == '%' && i + 2 < rawPath.length) {
                val hi = Character.digit(rawPath[i + 1], 16)
                val lo = Character.digit(rawPath[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(utf8)
            i++
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun safeUrlDecode(raw: String): String {
        return try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Throwable) {
            raw
        }
    }

    private fun discoverLanUrls(port: Int): List<String> {
        val urls = ArrayList<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return urls
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val hostAddr = addr.hostAddress
                        if (!hostAddr.isNullOrBlank()) {
                            urls.add("http://$hostAddr:$port")
                        }
                    }
                }
            }
        }
        return urls.distinct()
    }

    private fun publishActiveServersSnapshot() {
        synchronized(serversLock) {
            publishActiveServersLocked()
        }
    }

    private fun publishActiveServersLocked() {
        _activeServers.value = servers.values.map { it.toInfo() }
    }

    private fun defaultReasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        408 -> "Request Timeout"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "Status $status"
    }

    private class BadHttpRequestException(message: String) : IllegalArgumentException(message)
    private class PayloadTooLargeException(message: String) : IllegalArgumentException(message)

    companion object {
        const val MAX_SERVERS_PER_SESSION = 4
        const val MAX_TOTAL_SERVERS = 16
        const val MAX_CONCURRENT_CONNECTIONS = 16
        const val MAX_BODY_BYTES = 384 * 1024
        const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
        private const val SOCKET_READ_TIMEOUT_MS = 10_000
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_TOTAL_HEADER_BYTES = 32 * 1024
        private const val MIN_USER_PORT = 1024
        private const val MAX_PORT = 65_535
        private const val REQUEST_PUBLISH_THROTTLE_MS = 250L
    }
}
