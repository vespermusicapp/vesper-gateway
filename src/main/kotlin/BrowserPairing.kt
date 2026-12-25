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
    private val capacity: Int = 128,
    private val ownerActive: (String) -> Boolean = { true }
) {
    internal data class Issued(val challenge: String, val pollToken: String, val expiresInMs: Long)
    private data class Ticket(val pollToken: String, val expires: Long, val owner: String, var installationId: String? = null, var enrolledId: String? = null)
    private val tickets = mutableMapOf<String, Ticket>()
    private fun prune() { tickets.entries.removeIf { it.value.expires <= now() || !ownerActive(it.value.owner) } }

    @Synchronized fun issue(owner: String = ""): Issued? {
        prune()
        if (!ownerActive(owner) || tickets.size >= capacity) return null
        val challenge = token()
        val pollToken = token()
        tickets[challenge] = Ticket(pollToken, now() + lifetime, owner)
        return Issued(challenge, pollToken, lifetime)
    }

    @Synchronized fun valid(challenge: String): Boolean {
        prune()
        val ticket = tickets[challenge] ?: return false
        return ticket.installationId == null
    }

    @Synchronized fun status(challenge: String, pollToken: String, owner: String = ""): JSONObject? {
        prune()
        val ticket = tickets[challenge]?.takeIf { same(it.pollToken, pollToken) && same(it.owner, owner) } ?: return null
        return JSONObject().put("state", if (ticket.installationId == null) "pending" else "complete")
            .apply { ticket.installationId?.let { put("installationId", it) } }
    }

    @Synchronized fun enroll(challenge: String, id: String, publicKey: String, signature: String): Boolean {
        prune()
        val ticket = tickets[challenge]?.takeIf { it.installationId == null } ?: return false
        if (ticket.enrolledId != null && !same(ticket.enrolledId!!, id)) return false
        if (!verifyProof(challenge, id, publicKey, signature)) return false
        ticket.enrolledId = id
        return true
    }

    @Synchronized fun complete(challenge: String, id: String, publicKey: String, signature: String): Boolean {
        prune()
        val ticket = tickets[challenge]?.takeIf { it.installationId == null } ?: return false
        if (ticket.enrolledId != null && !same(ticket.enrolledId!!, id)) return false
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

private const val ADMIN_COOKIE = "__Host-vesper-admin"
private const val ADMIN_SESSION_SECONDS = 28800L
private fun adminCodeMatches(code: String, secret: String): Boolean {
    val value = code.trim()
    val candidate = if (value.matches(Regex("[0-9a-f]{64}"))) value else {
        val parts = value.split('.')
        if (parts.size != 4 || parts[0] != "vesper-v1" || parts[1] != "admin") return false
        val origin = runCatching { String(Base64.getUrlDecoder().decode(parts[2]), Charsets.UTF_8) }.getOrNull()
        if (origin != PAIRING_ORIGIN || !parts[3].matches(Regex("[0-9a-f]{64}"))) return false
        parts[3]
    }
    return same(candidate, secret)
}

/** A single rotating, short-lived browser admin session, independent of the MCP client grants. */
internal class BrowserAdminSession(
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val lifetime: Long = ADMIN_SESSION_SECONDS * 1000
) {
    private var active: String? = null
    private var expires = 0L
    @Synchronized fun issue(): String = token().also { active = it; expires = now() + lifetime }
    @Synchronized fun valid(value: String): Boolean =
        tokenPattern.matches(value) && now() < expires && active?.let { same(it, value) } == true
    @Synchronized fun logout(value: String) {
        if (valid(value)) { active = null; expires = 0L }
    }
}

/** Only an admin-authorized pairing can issue the single device host credential.
 * Credentials are independently random, never equal to the Admin secret, and survive
 * a socket reconnect but not a gateway process restart. */
internal class DeviceEnrollment(private val identityFile: java.nio.file.Path? = null) {
    private var id: String? = null
    private var credential: String? = null
    init {
        identityFile?.let { file ->
            if (java.nio.file.Files.exists(file)) {
                val saved = java.nio.file.Files.readString(file).trim()
                require(tokenPattern.matches(saved))
                id = saved
            }
        }
    }
    @Synchronized fun authenticate(installationId: String): String? =
        if (id == installationId) issue(installationId) else null
    @Synchronized fun issue(installationId: String): String {
        require(tokenPattern.matches(installationId))
        if (id == installationId && credential != null) return credential!!
        identityFile?.let { file ->
            val parent = file.toAbsolutePath().parent
            java.nio.file.Files.createDirectories(parent)
            val tmp = java.nio.file.Files.createTempFile(parent, "enrollment-", ".tmp")
            try {
                java.nio.file.Files.writeString(tmp, installationId)
                java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally { java.nio.file.Files.deleteIfExists(tmp) }
        }
        id = installationId
        return ("vesper-device-v1." + token()).also { credential = it }
    }
    @Synchronized fun authorized(header: String?, installationId: String? = null): Boolean =
        (installationId == null || id == installationId) &&
            credential?.let { same("Bearer $it", header.orEmpty()) } == true
}

internal fun installBrowserPairingRoutes(app: Javalin, secret: String, enrollment: DeviceEnrollment, gatewayPassword: String? = null) {
    val admin = BrowserAdminSession()
    val loginAttempts = java.util.ArrayDeque<Long>()
    fun allowLogin(): Boolean = synchronized(loginAttempts) {
        val now = System.nanoTime()
        while (loginAttempts.isNotEmpty() && now - loginAttempts.first > TimeUnit.MINUTES.toNanos(1)) loginAttempts.removeFirst()
        if (loginAttempts.size >= 10) false else { loginAttempts.addLast(now); true }
    }
    val tickets = PairingTickets(ownerActive = admin::valid)
    val deviceChallenges = object {
        private val entries = mutableMapOf<String, Long>()
        @Synchronized fun issue(): String? {
            val now = System.nanoTime()
            entries.entries.removeIf { it.value <= now }
            if (entries.size >= 256) return null
            return token().also { entries[it] = now + TimeUnit.SECONDS.toNanos(60) }
        }
        @Synchronized fun consume(value: String): Boolean =
            (entries.remove(value) ?: Long.MIN_VALUE) > System.nanoTime()
    }
    val expected = "Bearer $secret"
    fun Context.browserOrigin() = header("Origin") == PAIRING_ORIGIN
    fun Context.adminSession(): String? = cookie(ADMIN_COOKIE)?.takeIf(admin::valid)
    fun Context.adminCookie(value: String, maxAge: Long) = header("Set-Cookie",
        "$ADMIN_COOKIE=$value; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=$maxAge")
    fun Context.adminResult(authenticated: Boolean) = contentType("application/json")
        .result(JSONObject().put("authenticated", authenticated).toString())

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
        val fingerprints = (System.getenv("VESPER_ANDROID_CERT_SHA256")?.takeIf { it.isNotBlank() }
            ?: "B3:52:DE:3D:6B:D5:03:37:38:34:7E:35:B4:BB:54:CA:CE:82:E3:A4:46:5F:E2:69:50:36:EC:E1:49:F9:29:C9").split(',')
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
    app.post("/connect/session") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        ctx.adminResult(ctx.adminSession() != null)
    }
    app.post("/connect/login") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        val body = ctx.fields("code") ?: run { ctx.status(400); return@post }
        if (!allowLogin()) { ctx.status(429); ctx.header("Retry-After", "60"); return@post }
        if (!(gatewayPassword?.let { same(body.getString("code"), it) } ?: adminCodeMatches(body.getString("code"), secret))) { ctx.status(401); return@post }
        ctx.adminCookie(admin.issue(), ADMIN_SESSION_SECONDS)
        ctx.adminResult(true)
    }
    app.post("/connect/logout") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        ctx.adminSession()?.let(admin::logout)
        ctx.adminCookie("", 0)
        ctx.adminResult(false)
    }
    app.post("/connect/challenge") { ctx ->
        ctx.pairingHeaders()
        if (!ctx.browserOrigin()) { ctx.status(403); return@post }
        val owner = ctx.adminSession() ?: run { ctx.status(401); return@post }
        val ticket = tickets.issue(owner) ?: run { ctx.status(429); return@post }
        ctx.contentType("application/json").result(JSONObject().put("challenge", ticket.challenge)
            .put("pollToken", ticket.pollToken).put("expiresInMs", ticket.expiresInMs)
            .put("code", browserCode(ticket.challenge)).toString())
    }
    app.post("/connect/device/challenge") { ctx ->
        ctx.pairingHeaders()
        if (ctx.header("Origin") != null) { ctx.status(403); return@post }
        if (ctx.fields() == null) { ctx.status(400); return@post }
        val challenge = deviceChallenges.issue() ?: run { ctx.status(429); return@post }
        ctx.contentType("application/json").result(JSONObject().put("challenge", challenge).toString())
    }
    app.post("/connect/device/authenticate") { ctx ->
        ctx.pairingHeaders()
        if (ctx.header("Origin") != null) { ctx.status(403); return@post }
        val body = ctx.fields("challenge", "installationId", "publicKey", "signature")
            ?: run { ctx.status(400); return@post }
        val challenge = body.getString("challenge")
        val id = body.getString("installationId")
        if (!deviceChallenges.consume(challenge) || !verifyProof(challenge, id, body.getString("publicKey"), body.getString("signature"))) {
            ctx.status(401); return@post
        }
        val credential = enrollment.authenticate(id) ?: run { ctx.status(403); return@post }
        ctx.contentType("application/json").result(JSONObject().put("credential", credential).toString())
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
        val owner = ctx.adminSession() ?: run { ctx.status(401); return@post }
        val body = ctx.fields("challenge", "pollToken") ?: run { ctx.status(400); return@post }
        val challenge = body.getString("challenge")
        val pollToken = body.getString("pollToken")
        if (!tokenPattern.matches(challenge) || !tokenPattern.matches(pollToken)) { ctx.status(404); return@post }
        val status = tickets.status(challenge, pollToken, owner)
        if (status == null) ctx.status(404)
        else ctx.contentType("application/json").result(status.toString())
    }
    app.post("/connect/enroll") { ctx ->
        ctx.pairingHeaders()
        // The browser never receives the device credential. A native client must
        // present a proof for the short-lived challenge issued to the admin browser.
        if (ctx.header("Origin") != null) { ctx.status(403); return@post }
        val body = ctx.fields("challenge", "installationId", "publicKey", "signature")
            ?: run { ctx.status(400); return@post }
        val id = body.getString("installationId")
        if (!tickets.enroll(body.getString("challenge"), id, body.getString("publicKey"), body.getString("signature"))) {
            ctx.status(409); return@post
        }
        ctx.contentType("application/json").result(JSONObject()
            .put("credential", enrollment.issue(id)).toString())
    }
    app.post("/connect/complete") { ctx ->
        ctx.pairingHeaders()
        // Only a phone already authorized to host this gateway can complete a browser challenge.
        // The gateway never returns the shared Admin credential to the browser.
        if (ctx.header("Origin") != null) { ctx.status(403); return@post }
        val body = ctx.fields("challenge", "installationId", "publicKey", "signature")
            ?: run { ctx.status(400); return@post }
        if (!same(expected, ctx.header("Authorization").orEmpty()) &&
            !enrollment.authorized(ctx.header("Authorization"), body.getString("installationId"))) {
            ctx.status(403); return@post
        }
        ctx.status(if (tickets.complete(body.getString("challenge"), body.getString("installationId"),
                body.getString("publicKey"), body.getString("signature"))) 204 else 409)
    }
}

