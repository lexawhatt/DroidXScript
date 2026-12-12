package uz.droidxscript.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

class LocalHttpServerManagerTest {

    @Test
    fun localHttpServer_acceptsChunkedBodyAtLimitWithTrailers() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            val response = sendChunkedRequest(
                port,
                "3;extension=value\r\nabc\r\n5\r\ndefgh\r\n0\r\nX-Checksum: example\r\n\r\n",
            )
            assertTrue(response.startsWith("HTTP/1.1 200 "))
            assertEquals("abcdefgh", response.substringAfter("\r\n\r\n"))
            assertEquals(1, dispatched.get())
        }
    }

    @Test
    fun localHttpServer_rejectsCumulativeChunkedBodyAboveLimit() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            val response = sendChunkedRequest(port, "4\r\nabcd\r\n5\r\nefghi\r\n0\r\n\r\n")
            assertTrue(response.startsWith("HTTP/1.1 413 "))
            assertEquals(0, dispatched.get())
        }
    }

    @Test
    fun localHttpServer_rejectsChunkSizeThatWouldOverflowAccumulatedLength() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            // Only a size declaration is sent: the server must reject it without allocating
            // or waiting for a huge body. 1 + Int.MAX_VALUE overflows the old limit check.
            val response = sendChunkedRequest(port, "1\r\na\r\n7fffffff\r\n")
            assertTrue(response.startsWith("HTTP/1.1 413 "))
            assertEquals(0, dispatched.get())
        }
    }

    @Test
    fun localHttpServer_rejectsOversizedChunkedTrailers() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            // Each line fits the 8 KiB per-line limit, but together they exceed 32 KiB.
            val trailers = ("X-Pad: " + "a".repeat(1024) + "\r\n").repeat(33)
            val response = sendChunkedRequest(port, "0\r\n${trailers}\r\n")
            assertTrue(response.startsWith("HTTP/1.1 400 "))
            assertEquals(0, dispatched.get())
        }
    }

    @Test
    fun localHttpServer_rejectsTruncatedChunkedTrailers() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            val response = sendChunkedRequest(port, "0\r\nX-Checksum: example\r\n")
            assertTrue(response.startsWith("HTTP/1.1 400 "))
            assertEquals(0, dispatched.get())
        }
    }

    @Test
    fun localHttpServer_rejectsMalformedChunkDelimiters() = runBlocking {
        withChunkedServer(maxBodyBytes = 8) { port, dispatched ->
            for (body in listOf("1\r\naextra\r\n0\r\n\r\n", "0\r\n\r", "0\r\nX: a\rb\r\n\r\n")) {
                assertTrue(sendChunkedRequest(port, body).startsWith("HTTP/1.1 400 "))
            }
            assertEquals(0, dispatched.get())
        }
    }

    private suspend fun withChunkedServer(
        maxBodyBytes: Int,
        block: (port: Int, dispatched: AtomicInteger) -> Unit,
    ) {
        val manager = LocalHttpServerManager(maxBodyBytes = maxBodyBytes, requestTimeoutMs = 1_500L)
        val dispatched = AtomicInteger()
        try {
            val started = manager.startServer("sess-chunked", "proj-chunked") { req ->
                dispatched.incrementAndGet()
                manager.completeRequest(
                    "sess-chunked",
                    req.requestId,
                    OutboundHttpResponse(bodyBytes = req.bodyText.toByteArray(Charsets.UTF_8)),
                )
            }
            block(started.port, dispatched)
        } finally {
            manager.shutdown()
        }
    }

    private fun sendChunkedRequest(port: Int, body: String): String =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val request = "POST /echo HTTP/1.1\r\nHost: localhost\r\n" +
                "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n" + body
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.US_ASCII))
                flush()
            }
            socket.shutdownOutput()
            socket.getInputStream().bufferedReader(Charsets.US_ASCII).readText()
        }

    @Test
    fun localHttpServer_handlesGetPostQueryAndReleasesOnSessionClose() = runBlocking {
        val manager = LocalHttpServerManager(requestTimeoutMs = 1_500L)
        val helperScope = CoroutineScope(Dispatchers.Default)
        try {
            val started = manager.startServer(
                sessionId = "sess-1",
                ownerId = "proj-1",
                host = "127.0.0.1",
                port = 0,
            ) { req ->
                helperScope.launch {
                    val reply = when (req.path) {
                        "/echo" -> OutboundHttpResponse(
                            status = 201,
                            headers = mapOf("X-Method" to req.method, "Content-Type" to "text/plain; charset=utf-8"),
                            bodyBytes = "${req.method}:${req.query["q"]}:${req.bodyText}".toByteArray(Charsets.UTF_8),
                        )
                        "/timeout" -> return@launch
                        else -> OutboundHttpResponse(status = 200, bodyBytes = "ok".toByteArray(Charsets.UTF_8))
                    }
                    manager.completeRequest("sess-1", req.requestId, reply)
                }
            }

            assertTrue(started.port in 1024..65535)
            assertEquals("http://127.0.0.1:${started.port}", started.url)

            // POST request with query and body
            val conn = (URL("${started.url}/echo?q=droid").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "text/plain")
                outputStream.use { it.write("payload".toByteArray(Charsets.UTF_8)) }
            }
            assertEquals(201, conn.responseCode)
            assertEquals("POST", conn.getHeaderField("X-Method"))
            val body = conn.inputStream.bufferedReader().readText()
            assertEquals("POST:droid:payload", body)
            conn.disconnect()

            // Handler timeout returns 504
            val timeoutConn = (URL("${started.url}/timeout").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
            }
            assertEquals(504, timeoutConn.responseCode)
            timeoutConn.disconnect()

            // Request counter incremented and session release stops socket
            assertEquals(2, manager.listServersForSession("sess-1").first().requestCount)
            assertEquals(1, manager.releaseSession("sess-1"))
            assertTrue(manager.listServersForSession("sess-1").isEmpty())
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun localHttpServer_preservesPlusInPathDecodesPercentAndCollectsQueryAll() = runBlocking {
        val manager = LocalHttpServerManager(requestTimeoutMs = 1_500L)
        val helperScope = CoroutineScope(Dispatchers.Default)
        try {
            val started = manager.startServer(
                sessionId = "sess-path",
                ownerId = "proj-path",
                host = "127.0.0.1",
                port = 0,
            ) { req ->
                helperScope.launch {
                    val body = JSONObject()
                        .put("path", req.path)
                        .put("tags", req.queryAll["tag"] ?: emptyList<String>())
                        .toString()
                    manager.completeRequest(
                        "sess-path",
                        req.requestId,
                        OutboundHttpResponse(status = 200, bodyBytes = body.toByteArray(Charsets.UTF_8)),
                    )
                }
            }

            val conn = (URL("${started.url}/files/c++%20guide.js?tag=a&tag=b").openConnection() as HttpURLConnection)
            assertEquals(200, conn.responseCode)
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            conn.disconnect()

            assertEquals("/files/c++ guide.js", json.getString("path"))
            val tags = json.getJSONArray("tags")
            assertEquals(2, tags.length())
            assertEquals("a", tags.getString(0))
            assertEquals("b", tags.getString(1))
        } finally {
            manager.shutdown()
        }
    }
}
