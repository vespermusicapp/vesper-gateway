import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import vesper.mcp.*

class DeviceTest {
    private var time = 0L
    private var consent: Consent? = null
    private val calls = mutableListOf<String>()
    private val server = DeviceServer("https://example.org", { consent = it }, { time }) {
        calls.add(it)
        "ok"
    }
    private val client = "client_id=vesper-chatgpt&redirect_uri=https://chatgpt.com/connector_platform_oauth_redirect"
    private val query = "$client&response_type=code&state=a%26b&code_challenge_method=S256" +
        "&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    private fun begin(scope: String = "playback.read"): Request {
        val page = server.handle(Request("GET", "/authorize", "$query&scope=$scope"))
        val ticket = page.body.substringAfter("ticket=").substringBefore('"')
        assertEquals(consent!!.number, ticket.take(8))
        return Request("GET", "/decision", "ticket=$ticket")
    }
    private fun code(scope: String = "playback.read"): String {
        val poll = begin(scope)
        assertEquals(200, server.handle(poll).status)
        server.decide(true)
        val redirect = server.handle(poll).headers.getValue("Location")
        assertTrue(redirect.endsWith("&state=a%26b"))
        assertEquals(410, server.handle(poll).status)
        return redirect.substringAfter("code=").substringBefore('&')
    }
    private fun exchange(code: String, verifier: String = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") =
        server.handle(Request("POST", "/token", type = "application/x-www-form-urlencoded",
            body = "$client&grant_type=authorization_code&code=$code&code_verifier=$verifier"))
    private fun call(token: String, name: String) = server.handle(Request("POST", "/mcp",
        type = "application/json", auth = "Bearer $token", body = json("jsonrpc" to "2.0",
            "id" to 1, "method" to "tools/call", "params" to json("name" to name)).toString()))

    @Test fun scopeAndRevocation() {
        val code = code()
        val token = JSONObject(exchange(code).body).getString("access_token")
        assertEquals(400, exchange(code).status)
        assertTrue(call(token, "pause").body.contains("error"))
        assertEquals(200, call(token, "now_playing").status)
        server.revoke()
        assertEquals(401, call(token, "now_playing").status)
        assertEquals(listOf("now_playing"), calls)
    }

    @Test fun denyAndExpire() {
        val poll = begin()
        server.decide(false)
        val denial = server.handle(poll).headers.getValue("Location")
        assertTrue(denial.contains("access_denied"))
        assertTrue(denial.contains("iss=https%3A%2F%2Fexample.org"))
        val expired = begin()
        time += 120001
        assertEquals(410, server.handle(expired).status)
        assertNull(consent)
        val code = code()
        time += 60001
        assertEquals(400, exchange(code).status)
    }

    @Test fun binding() {
        assertEquals(400, server.handle(Request("GET", "/authorize", query.replace("chatgpt.com","example.com"))).status)
        assertEquals(400, server.handle(Request("GET", "/authorize", "$query&state=duplicate")).status)
        assertEquals(400, exchange(code(), "x".repeat(43)).status)
        val token = JSONObject(exchange(code("playback.control")).body).getString("access_token")
        call(token, "pause")
        call(token, "now_playing")
        time += 3600000
        assertEquals(401, call(token, "pause").status)
        assertEquals(listOf("pause"), calls)
    }

    @Test fun queueRequiresSeparateConsent() {
        fun token(scope: String) = JSONObject(exchange(code(scope)).body).getString("access_token")
        val basic = token("playback.read%20playback.control")
        assertTrue(call(basic, "up_next").body.contains("error"))
        val queue = token("queue.read")
        call(queue, "pause")
        call(queue, "now_playing")
        call(queue, "up_next")
        assertEquals(listOf("up_next"), calls)
        val request = Request("POST", "/mcp", type = "application/json", auth = "Bearer $queue",
            body = json("jsonrpc" to "2.0", "id" to 1, "method" to "tools/list").toString())
        val visible = JSONObject(server.handle(request).body).getJSONObject("result").getJSONArray("tools")
        assertEquals(1, visible.length())
        assertEquals("up_next", visible.getJSONObject(0).getString("name"))
        assertTrue(visible.getJSONObject(0).getJSONObject("annotations").getBoolean("readOnlyHint"))
    }

    @Test fun registrationSurvivesNewSession() {
        val saved = mutableMapOf<String, Set<String>>()
        val first = DeviceServer("https://example.org", {}, saveRegistration = { id, redirects ->
            saved[id] = redirects
        }) { error("No tool call expected") }
        val callback = "https://chatgpt.com/connector/oauth/test"
        val response = first.handle(Request("POST", "/register", type = "application/json",
            body = """{"redirect_uris":["$callback"],"token_endpoint_auth_method":"none"}"""))
        assertEquals(201, response.status)
        val id = JSONObject(response.body).getString("client_id")
        val second = DeviceServer("https://example.org", { consent = it }, registrations = saved) { "ok" }
        val authorize = Request("GET", "/authorize", query.replace(client, "client_id=$id&redirect_uri=$callback"))
        assertEquals(200, second.handle(authorize).status)
        assertEquals(id, consent?.client)
    }

    @Test fun clientCodeIsReadOnlyAndRevocable() {
        val exported = checkNotNull(server.clientCode())
        val access = checkNotNull(AccessCode.parse(exported))
        assertEquals(AccessCode.Role.CLIENT, access.role)
        assertEquals("https://example.org", access.origin)
        assertNull(AccessCode.parse(exported.replace(".client.", ".admin.")))
        assertEquals(200, call(access.credential, "now_playing").status)
        assertEquals(200, call(access.credential, "up_next").status)
        assertTrue(call(access.credential, "pause").body.contains("error"))
        assertEquals(listOf("now_playing", "up_next"), calls)
        val grant = server.authorizedClients().single()
        assertNotNull(grant.lastUsed)
        server.revokeClient(grant.id)
        assertEquals(401, call(access.credential, "now_playing").status)
        assertTrue(server.authorizedClients().isEmpty())
        val expiring = checkNotNull(AccessCode.parse(checkNotNull(server.clientCode())))
        time += 3600000
        assertEquals(401, call(expiring.credential, "now_playing").status)
    }

    @Test fun discoveryAndToolListing() {
        val meta = server.handle(Request("GET", "/.well-known/oauth-protected-resource/mcp"))
        assertEquals("https://example.org/mcp", JSONObject(meta.body).getString("resource"))
        val registration = Request("POST", "/register", type = "application/json",
            body = """{"redirect_uris":["https://chatgpt.com/connector_platform_oauth_redirect"]}""")
        assertEquals(201, server.handle(registration).status)
        assertEquals(400, server.handle(registration.copy(body = registration.body.replace("chatgpt.com", "example.com"))).status)
        val token = JSONObject(exchange(code()).body).getString("access_token")
        fun send(method: String) = server.handle(Request("POST", "/mcp", type = "application/json",
            auth = "Bearer $token", body = json("jsonrpc" to "2.0", "id" to 7, "method" to method).toString()))
        assertTrue(send("initialize").body.contains("protocolVersion"))
        val result = JSONObject(send("tools/list").body).getJSONObject("result")
        val tools = result.getJSONArray("tools")
        assertEquals(1, tools.length())
        assertEquals("now_playing", tools.getJSONObject(0).getString("name"))
    }
}
