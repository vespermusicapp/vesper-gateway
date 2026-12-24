import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class BrowserPairingTest {
    private val key = "a".repeat(64)
    private val keys = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private fun b64(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    private val id = b64(MessageDigest.getInstance("SHA-256").digest(keys.public.encoded))
    private fun proof(challenge: String) = JSONObject().put("challenge", challenge)
        .put("installationId", id).put("publicKey", b64(keys.public.encoded))
        .put("signature", b64(Signature.getInstance("SHA256withECDSA").apply {
            initSign(keys.private)
            update(signingPayload(challenge,id))
        }.sign()))

    @Test fun singleUseProofAndBrowserCapability() {
        val state = PairingTickets()
        val ticket = state.issue()!!
        val body = proof(ticket.challenge)
        assertTrue(state.valid(ticket.challenge))
        assertNull(state.status(ticket.challenge, ticket.challenge))
        assertEquals("pending", state.status(ticket.challenge,ticket.pollToken)!!.getString("state"))
        assertFalse(state.complete(ticket.challenge, "B".repeat(43), body.getString("publicKey"),body.getString("signature")))
        assertTrue(state.complete(ticket.challenge,id,body.getString("publicKey"),body.getString("signature")))
        assertEquals(id,state.status(ticket.challenge,ticket.pollToken)!!.getString("installationId"))
        assertFalse(state.valid(ticket.challenge))
        assertFalse(state.complete(ticket.challenge,id,body.getString("publicKey"),body.getString("signature")))
        val next = state.issue()!!
        assertFalse(state.complete(next.challenge,id,body.getString("publicKey"),body.getString("signature")))
        val fresh = proof(next.challenge)
        assertTrue(state.complete(next.challenge,id,fresh.getString("publicKey"),fresh.getString("signature")))
        assertEquals(id,state.status(next.challenge,next.pollToken)!!.getString("installationId"))
    }

    @Test fun expiredAndBoundedTickets() {
        var clock = 0L
        val state = PairingTickets({clock},1000,1)
        val ticket = state.issue()!!
        assertNull(state.issue())
        clock = 1000
        assertFalse(state.valid(ticket.challenge))
        assertNull(state.status(ticket.challenge,ticket.pollToken))
        assertNotNull(state.issue())
    }

    @Test fun adminSessionExpiresAndRotates() {
        var clock = 0L
        val session = BrowserAdminSession({clock},1000)
        val first = session.issue()
        assertTrue(session.valid(first))
        val second = session.issue()
        assertFalse(session.valid(first))
        assertTrue(session.valid(second))
        session.logout(first)
        assertTrue(session.valid(second))
        clock = 1000
        assertFalse(session.valid(second))
    }

    @Test fun httpRoutesNeverGiveBrowserAdminAccess() {
        val app = gateway(key).start("127.0.0.1",0)
        try {
            val base = "http://127.0.0.1:${app.port()}"
            val client = HttpClient.newHttpClient()
            fun post(path: String, body: JSONObject, origin: String? = null, auth: String? = null, cookie: String? = null): HttpResponse<String> {
                val request = HttpRequest.newBuilder(URI(base+path)).header("Content-Type","application/json")
                if (origin != null) request.header("Origin",origin)
                if (auth != null) request.header("Authorization","Bearer $auth")
                if (cookie != null) request.header("Cookie", cookie)
                return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                    HttpResponse.BodyHandlers.ofString())
            }
            assertEquals(403,post("/connect/challenge",JSONObject(),"https://evil.example").statusCode())
            assertEquals(401,post("/connect/challenge",JSONObject(),PAIRING_ORIGIN).statusCode())
            val fullCode = "vesper-v1.admin." + b64(PAIRING_ORIGIN.toByteArray()) + "." + key
            val credentials = JSONObject().put("code", fullCode)
            assertEquals(403,post("/connect/login",credentials,"https://evil.example").statusCode())
            assertEquals(401,post("/connect/login",JSONObject().put("code", "vesper-v1.client."+b64(PAIRING_ORIGIN.toByteArray())+"."+key),PAIRING_ORIGIN).statusCode())
            assertEquals(401,post("/connect/login",JSONObject().put("code", "b".repeat(64)),PAIRING_ORIGIN).statusCode())
            val login = post("/connect/login",credentials,PAIRING_ORIGIN)
            assertEquals(200,login.statusCode())
            assertFalse(login.body().contains(key))
            val cookieHeader = login.headers().firstValue("Set-Cookie").get()
            assertTrue(cookieHeader.contains("Secure"))
            assertTrue(cookieHeader.contains("HttpOnly"))
            assertTrue(cookieHeader.contains("SameSite=Strict"))
            assertFalse(cookieHeader.contains(key))
            val cookie = cookieHeader.substringBefore(';')
            val response = post("/connect/challenge",JSONObject(),PAIRING_ORIGIN,cookie=cookie)
            assertEquals(200,response.statusCode())
            val ticket = JSONObject(response.body())
            assertFalse(response.body().contains(key))
            val challenge = ticket.getString("challenge")
            val pollToken = ticket.getString("pollToken")
            val status = JSONObject().put("challenge",challenge).put("pollToken",pollToken)
            assertEquals(204,post("/connect/validate",JSONObject().put("challenge",challenge)).statusCode())
            assertEquals(403,post("/connect/complete",proof(challenge)).statusCode())
            assertEquals(403,post("/connect/complete",proof(challenge), PAIRING_ORIGIN,key).statusCode())
            assertEquals(204,post("/connect/complete",proof(challenge),auth=key).statusCode())
            assertEquals(401,post("/connect/status",status,PAIRING_ORIGIN).statusCode())
            val result = post("/connect/status",status,PAIRING_ORIGIN,cookie=cookie)
            assertEquals(200,result.statusCode())
            assertEquals(id,JSONObject(result.body()).getString("installationId"))
            assertFalse(result.body().contains(key))
            assertEquals(409,post("/connect/complete",proof(challenge),auth=key).statusCode())
            val outstanding = JSONObject(post("/connect/challenge",JSONObject(),PAIRING_ORIGIN,cookie=cookie).body()).getString("challenge")
            val login2 = post("/connect/login",credentials,PAIRING_ORIGIN)
            assertEquals(200,login2.statusCode())
            val cookie2 = login2.headers().firstValue("Set-Cookie").get().substringBefore(';')
            assertNotEquals(cookie,cookie2)
            assertEquals(401,post("/connect/challenge",JSONObject(),PAIRING_ORIGIN,cookie=cookie).statusCode())
            assertEquals(404,post("/connect/validate",JSONObject().put("challenge",outstanding)).statusCode())
            assertEquals(200,post("/connect/logout",JSONObject(),PAIRING_ORIGIN,cookie=cookie2).statusCode())
            assertEquals(401,post("/connect/challenge",JSONObject(),PAIRING_ORIGIN,cookie=cookie2).statusCode())
        } finally { app.stop() }
    }
}

