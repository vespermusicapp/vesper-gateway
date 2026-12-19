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
            fun get(path: String) = http.send(HttpRequest.newBuilder(URI("http://$host$path")).build(),
                HttpResponse.BodyHandlers.ofString())
            fun send(path: String, type: String, body: String, token: String? = null): HttpResponse<String> {
                val request = HttpRequest.newBuilder(URI("http://$host$path")).header("Content-Type", type)
                token?.let { request.header("Authorization", "Bearer $it") }
                return http.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString())
            }
            fun post() = http.send(HttpRequest.newBuilder(URI("http://$host/mcp"))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString())
            assertEquals(503, post().statusCode())
            val ready = CompletableFuture<String>()
            val heartbeat = CompletableFuture<String>()
            val device = DeviceServer("https://$host", {}) { "Now playing a test track" }
            val socket = http.newWebSocketBuilder().header("Authorization", "Bearer $key")
                .header("X-Vesper-Heartbeat", "1")
                .buildAsync(URI("ws://$host/device"), object : WebSocket.Listener {
                    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletableFuture<*>? {
                        if (data.toString() == "ready") ready.complete("ready")
                        else if (data.toString() == "ping") heartbeat.complete("ping")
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
            val metadata = JSONObject(get("/.well-known/oauth-authorization-server").body())
            val issuer = metadata.getString("issuer")
            assertTrue(metadata.getBoolean("authorization_response_iss_parameter_supported"))
            val resource = JSONObject(get("/.well-known/oauth-protected-resource/mcp").body())
            assertEquals(issuer, resource.getJSONArray("authorization_servers").getString(0))

            val stable = "https://chatgpt.com/connector_platform_oauth_redirect"
            val callback = "https://chatgpt.com/connector/oauth/test_callback-1"
            fun register(vararg redirects: String) = send("/register", "application/json",
                json("redirect_uris" to org.json.JSONArray(redirects.toList()),
                    "token_endpoint_auth_method" to "none").toString())
            for (bad in listOf("https://chatgpt.com.example.org/connector/oauth/test",
                "$callback?next=example.org", "$callback%2Fother", "$callback/other")) {
                val rejected = register(stable, bad)
                assertEquals(400, rejected.statusCode())
                assertEquals("invalid_redirect_uri", JSONObject(rejected.body()).getString("error"))
            }
            val registration = register(stable, callback)
            assertEquals(201, registration.statusCode())
            val client = JSONObject(registration.body()).getString("client_id")
            val challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
            val authorize = "/authorize?client_id=$client&redirect_uri=$callback&response_type=code" +
                "&state=test&code_challenge_method=S256&code_challenge=$challenge"
            assertEquals(400, get(authorize.replace(callback, "$callback-unknown")).statusCode())
            val page = get(authorize)
            assertEquals(200, page.statusCode())
            val poll = "/decision?ticket=" + page.body().substringAfter("ticket=").substringBefore('"')
            device.decide(true)
            val redirect = get(poll).headers().firstValue("Location").orElseThrow()
            assertEquals(callback, redirect.substringBefore('?'))
            assertTrue(redirect.contains("iss=" + java.net.URLEncoder.encode(issuer, "UTF-8")))
            val code = redirect.substringAfter("code=").substringBefore('&')
            val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
            fun exchange(uri: String) = send("/token", "application/x-www-form-urlencoded",
                "grant_type=authorization_code&client_id=$client&code=$code&code_verifier=$verifier&redirect_uri=$uri")
            assertEquals(400, exchange(stable).statusCode())
            val reply = exchange(callback)
            assertEquals(200, reply.statusCode())
            assertEquals(400, exchange(callback).statusCode())
            val token = JSONObject(reply.body()).getString("access_token")
            val tool = send("/mcp", "application/json",
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"now_playing"}}""", token)
            assertEquals(200, tool.statusCode())
            assertTrue(tool.body().contains("Now playing a test track"))
            assertEquals("ping", heartbeat.get(35, TimeUnit.SECONDS))
            assertEquals(200, get("/.well-known/oauth-authorization-server").statusCode())
            socket.abort()
        } finally {
            app.stop()
        }
    }
}
