import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vesper.mcp.*
import java.net.URI
import java.net.http.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class TunnelTest {
    @Test fun roundTrip() {
        val key = "a".repeat(64)
        val app = gateway(key).start("127.0.0.1", 0)
        try {
            val host = "127.0.0.1:${app.port()}"
            val http = HttpClient.newHttpClient()
            fun post() = http.send(HttpRequest.newBuilder(URI("http://$host/mcp"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(503, post().statusCode())
            val ready = CompletableFuture<String>()
            val device = DeviceServer("https://$host", {}) { error("Unauthorized") }
            val socket = http.newWebSocketBuilder().header("Authorization", "Bearer $key")
                .buildAsync(URI("ws://$host/device"), object : WebSocket.Listener {
                    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletableFuture<*>? {
                        if (data.toString() == "ready") ready.complete("ready")
                        else {
                            val msg = JSONObject(data.toString())
                            val reply = device.handle(Request.decode(msg))
                            ws.sendText(reply.encode(msg.getString("id")), true)
                        }
                        ws.request(1)
                        return null
                    }
                }).join()
            assertEquals("ready", ready.get(5, TimeUnit.SECONDS))
            val response = post()
            assertEquals(401, response.statusCode())
            assertTrue(response.headers().firstValue("WWW-Authenticate").get().contains("oauth-protected-resource/mcp"))
            socket.abort()
        } finally {
            app.stop()
        }
    }
}
