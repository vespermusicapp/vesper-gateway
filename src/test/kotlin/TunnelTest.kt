import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vesper.mcp.Reply
import vesper.mcp.Request
import vesper.mcp.oauthPageCss
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class TunnelTest {
    @Test fun forwardsRequestsAndPreservesResponses() {
        val key = "a".repeat(64)
        val app = gateway(key).start("127.0.0.1", 0)
        try {
            val host = "127.0.0.1:${app.port()}"
            val http = HttpClient.newHttpClient()
            fun request(path: String) = HttpRequest.newBuilder(URI("http://$host$path"))
            fun send(builder: HttpRequest.Builder) =
                http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            val call = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
            fun post() = request("/mcp")
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer test-token")
                .header("Origin", "https://assistant.example")
                .POST(HttpRequest.BodyPublishers.ofString(call))

            assertEquals(200, send(request("/health")).statusCode())
            assertEquals(503, send(post()).statusCode())
            assertEquals(405, send(request("/mcp")).statusCode())

            val ready = CompletableFuture<String>()
            val heartbeat = CompletableFuture<String>()
            val forwarded = LinkedBlockingQueue<Request>()
            val socket = http.newWebSocketBuilder().header("Authorization", "Bearer $key")
                .header("X-Vesper-Heartbeat", "1")
                .buildAsync(URI("ws://$host/device"), object : WebSocket.Listener {
                    private val chunks = StringBuilder()

                    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletableFuture<*>? {
                        chunks.append(data)
                        if (last) {
                            val text = chunks.toString()
                            chunks.clear()
                            when (text) {
                                "ready" -> ready.complete(text)
                                "ping" -> heartbeat.complete(text)
                                else -> {
                                    val frame = JSONObject(text)
                                    val incoming = Request.decode(frame)
                                    forwarded.add(incoming)
                                    val reply = when (incoming.path) {
                                        "/authorize" -> Reply(200, "<style>$oauthPageCss</style>",
                                            mapOf("Content-Type" to "text/html; charset=utf-8"))
                                        "/decision" -> Reply(302, headers = mapOf(
                                            "Location" to "https://assistant.example/callback?code=fixture"))
                                        "/mcp" -> Reply(200, """{"result":{"tools":[]}}""")
                                        else -> Reply(401, headers = mapOf(
                                            "WWW-Authenticate" to "Bearer resource_metadata=\"https://gateway.example/metadata\""))
                                    }
                                    ws.sendText(reply.encode(frame.getString("id")), true)
                                }
                            }
                        }
                        ws.request(1)
                        return null
                    }
                }).join()

            assertEquals("ready", ready.get(5, TimeUnit.SECONDS))
            val listed = send(post())
            assertEquals(200, listed.statusCode())
            assertEquals("""{"result":{"tools":[]}}""", listed.body())
            assertEquals(Request("POST", "/mcp", body = call, auth = "Bearer test-token",
                type = "application/json", origin = "https://assistant.example"), forwarded.poll())

            val page = send(request("/authorize?state=a%26b"))
            assertEquals(200, page.statusCode())
            assertEquals("state=a%26b", forwarded.poll().query)
            assertEquals("<style>$oauthPageCss</style>", page.body())
            assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("style-src 'sha256-"))

            val redirect = send(request("/decision?ticket=fixture"))
            assertEquals(302, redirect.statusCode())
            assertEquals("https://assistant.example/callback?code=fixture",
                redirect.headers().firstValue("Location").orElseThrow())

            val challenge = send(request("/.well-known/oauth-protected-resource/mcp"))
            assertEquals(401, challenge.statusCode())
            assertTrue(challenge.headers().firstValue("WWW-Authenticate").orElseThrow().contains("resource_metadata"))
            assertEquals("ping", heartbeat.get(35, TimeUnit.SECONDS))
            socket.abort()
        } finally {
            app.stop()
        }
    }
}

