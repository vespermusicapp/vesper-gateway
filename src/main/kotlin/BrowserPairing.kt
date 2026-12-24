import io.javalin.Javalin
import io.javalin.http.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

internal const val PAIRING_ORIGIN = "https://vesper-mcp.onrender.com"
private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
private val random = SecureRandom()
private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
private fun token() = b64(ByteArray(32).also(random::nextBytes))
private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
internal fun browserCode(challenge: String) =
    sha(challenge.toByteArray(Charsets.UTF_8)).take(4).joinToString("") { "%02X".format(it.toInt() and 255) }
internal fun signingPayload(challenge: String, id: String) =
    "vesper-pairing-v1\n$PAIRING_ORIGIN\n$challenge\n$id".toByteArray(Charsets.UTF_8)

/** One-time browser pairing capability. The poll secret never goes to the local port. */
internal class PairingTickets(
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val lifetime: Long = 120_000L,
    private val capacity: Int = 128
) {
    internal data class Issued(val challenge: String, val pollToken: String, val expiresInMs: Long)
    private data class Ticket(val pollToken: String, val expires: Long, var installationId: String? = null)
    private val tickets = mutableMapOf<String, Ticket>()
    private fun prune() { tickets.entries.removeIf { it.value.expires <= now() } }

    @Synchronized fun issue(): Issued? {
        prune()
        if (tickets.size >= capacity) return null
        val challenge = token()
        val pollToken = token()
        tickets[challenge] = Ticket(pollToken, now() + lifetime)
        return Issued(challenge, pollToken, lifetime)
    }

    @Synchronized fun valid(challenge: String): Boolean {
        prune()
        val ticket = tickets[challenge] ?: return false
        return ticket.installationId == null
    }

    @Synchronized fun status(challenge: String, pollToken: String): JSONObject? {
        prune()
        val ticket = tickets[challenge]?.takeIf { same(it.pollToken, pollToken) } ?: return null
        return JSONObject().put("state", if (ticket.installationId == null) "pending" else "complete")
            .apply { ticket.installationId?.let { put("installationId", it) } }
    }

    @Synchronized fun complete(challenge: String, id: String, publicKey: String, signature: String): Boolean {
        prune()
        val ticket = tickets[challenge]?.takeIf { it.installationId == null } ?: return false
        if (!verifyProof(challenge, id, publicKey, signature)) return false
        ticket.installationId = id
        return true
    }
}

internal fun verifyProof(challenge: String, id: String, publicKey: String, signature: String): Boolean {
    if (!tokenPattern.matches(challenge) || !tokenPattern.matches(id) ||
        !publicKey.matches(Regex("[A-Za-z0-9_-]{80,200}")) ||
        !signature.matches(Regex("[A-Za-z0-9_-]{8,160}"))) return false
    return runCatching {
        val encoded = Base64.getUrlDecoder().decode(publicKey)
        if (!same(b64(sha(encoded)), id)) return false
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded)) as ECPublicKey
        // Android creates a P-256 signing key. Reject other curves and noncanonical encodings.
        if (key.params.curve.field.fieldSize != 256 ||
            key.params.order.toString(16) != "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551" ||
            !MessageDigest.isEqual(key.encoded, encoded)) return false
        Signature.getInstance("SHA256withECDSA").apply {
            initVerify(key)
            update(signingPayload(challenge, id))
        }.verify(Base64.getUrlDecoder().decode(signature))
    }.getOrDefault(false)
}

private fun Context.pairingHeaders() {
    header("Cache-Control", "no-store")
    header("Referrer-Policy", "no-referrer")
    header("X-Content-Type-Options", "nosniff")
    header("X-Frame-Options", "DENY")
    header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
}
private fun Context.fields(vararg names: String): JSONObject? = runCatching {
    val raw = body()
    require(raw.length in 2..2048 && contentType()?.substringBefore(';') == "application/json")
    val result = JSONObject(raw)
    require(result.keys().asSequence().toSet() == names.toSet())
    require(names.all { result.opt(it) is String })
    result
}.getOrNull()

internal fun installBrowserPairingRoutes(app: Javalin, secret: String) {
    val tickets = PairingTickets()
    val expected = "Bearer $secret"
    fun Context.browserOrigin() = header("Origin") == PAIRING_ORIGIN

    app.get("/connect") { ctx ->
        ctx.pairingHeaders()
        ctx.header("Content-Security-Policy",
            "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self' http://127.0.0.1:8763; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
        ctx.html(pairingPage)
    }
    app.get("/connect/page.js") { ctx ->
        ctx.pairingHeaders()
        ctx.contentType("application/javascript; charset=utf-8").result(pairingScript)
    }
    app.get("/connect/page.css") { ctx ->
        ctx.pairingHeaders()
        ctx.contentType("text/css; charset=utf-8").result(pairingStyles)
    }
    app.get("/connect/app") { ctx ->
        ctx.pairingHeaders()
        ctx.html("<!doctype html><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Open Vesper</title><h1>Open Vesper on this phone</h1><p>Return to the connection page after reviewing the request. If Vesper did not open, switch to the app manually and retry the local connection.</p>")
    }
    app.get("/.well-known/assetlinks.json") { ctx ->
        ctx.pairingHeaders()
        val fingerprints = System.getenv("VESPER_ANDROID_CERT_SHA256").orEmpty().split(',')
            .map { it.replace(":", "").trim().uppercase() }
            .filter { it.matches(Regex("[A-F0-9]{64}")) }
            .map { it.chunked(2).joinToString(":") }.distinct()
        if (fingerprints.isEmpty()) ctx.status(404)
        else ctx.contentType("application/json").result(JSONArray().put(JSONObject()
            .put("relation", JSONArray().put("delegate_permission/common.handle_all_urls"))
            .put("target", JSONObject().put("namespace", "android_app")
                .put("package_name", "in.nishantapps.vesper")
                .put("sha256_cert_fingerprints", JSONArray(fingerprints)))).toString())
    }
    app.post("/connect/challenge") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        val ticket = tickets.issue() ?: run { ctx.status(429); return@post }
        ctx.contentType("application/json").result(JSONObject().put("challenge", ticket.challenge)
            .put("pollToken", ticket.pollToken).put("expiresInMs", ticket.expiresInMs)
            .put("code", browserCode(ticket.challenge)).toString())
    }
    app.post("/connect/validate") { ctx ->
        ctx.pairingHeaders()
        val body = ctx.fields("challenge") ?: run { ctx.status(400); return@post }
        val challenge = body.getString("challenge")
        ctx.status(if (tokenPattern.matches(challenge) && tickets.valid(challenge)) 204 else 404)
    }
    app.post("/connect/status") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        val body = ctx.fields("challenge", "pollToken") ?: run { ctx.status(400); return@post }
        val challenge = body.getString("challenge")
        val pollToken = body.getString("pollToken")
        if (!tokenPattern.matches(challenge) || !tokenPattern.matches(pollToken)) { ctx.status(404); return@post }
        val status = tickets.status(challenge, pollToken)
        if (status == null) ctx.status(404)
        else ctx.contentType("application/json").result(status.toString())
    }
    app.post("/connect/complete") { ctx ->
        ctx.pairingHeaders()
        // Only a phone already authorized to host this gateway can complete a browser challenge.
        // Browser visitors never receive the shared Admin credential.
        if (ctx.header("Origin") != null || !same(expected, ctx.header("Authorization").orEmpty())) {
            ctx.status(403); return@post
        }
        val body = ctx.fields("challenge", "installationId", "publicKey", "signature")
            ?: run { ctx.status(400); return@post }
        ctx.status(if (tickets.complete(body.getString("challenge"), body.getString("installationId"),
                body.getString("publicKey"), body.getString("signature"))) 204 else 409)
    }
}
