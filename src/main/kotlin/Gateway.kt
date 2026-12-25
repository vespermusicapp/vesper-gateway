import io.javalin.Javalin
import io.javalin.websocket.WsContext
import org.json.JSONObject
import vesper.mcp.*
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

private val mcpLog = Logger.getLogger("VesperMcpGateway")

// All routing state belongs to this single socket generation.
private class Tunnel {
    private var phone: WsContext? = null
    private val waiting = mutableMapOf<String, CompletableFuture<JSONObject>>()

    @Synchronized fun attach(socket: WsContext) {
        val previous = phone
        phone = socket
        waiting.values.forEach { it.cancel(false) }
        waiting.clear()
        previous?.session?.close(1001, "Replaced")
        socket.send("ready")
        mcpLog.info("tunnel_attached replaced=${previous != null}")
    }

    @Synchronized fun ping() {
        runCatching { phone?.takeIf { it.header("X-Vesper-Heartbeat") == "1" }?.send("ping") }
            .onFailure { mcpLog.warning("heartbeat_failed error=${it.javaClass.simpleName}") }
    }

    @Synchronized fun detach(socket: WsContext) {
        if (phone?.session !== socket.session) return
        phone = null
        mcpLog.info("tunnel_detached pending=${waiting.size}")
        waiting.values.forEach { it.cancel(false) }
        waiting.clear()
    }

    @Synchronized fun receive(socket: WsContext, data: String) {
        if (phone?.session !== socket.session) return
        val reply = try {
            JSONObject(data).also {
                check(it.opt("id") is String && it.opt("status") is Number &&
                    it.optJSONObject("headers") != null && it.opt("body") is String)
            }
        } catch (failure: Exception) {
            mcpLog.warning("relay_reply_invalid error=${failure.javaClass.simpleName}")
            detach(socket)
            socket.session.close(1011, "Invalid relay reply")
            return
        }
        waiting.remove(reply.getString("id"))?.complete(reply)
    }

    fun forward(request: Request): JSONObject? {
        val id = UUID.randomUUID().toString()
        val startedAt = System.nanoTime()
        val future = CompletableFuture<JSONObject>()
        var status = 503
        var detail = "none"
        return try {
            synchronized(this) {
                val device = phone
                if (device == null) {
                    detail = "phone_offline"
                    return null
                }
                if (waiting.size >= 16) {
                    detail = "relay_capacity"
                    return null
                }
                waiting[id] = future
                device.send(request.encode(id))
            }
            future.get(10, TimeUnit.SECONDS).also { status = it.getInt("status") }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            detail = "relay_interrupted"
            null
        } catch (failure: Exception) {
            detail = failure.javaClass.simpleName
            null
        } finally {
            synchronized(this) { waiting.remove(id) }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            val line = "request id=$id method=${request.method} route=${request.path}" +
                " status=$status elapsedMs=$elapsedMs detail=$detail"
            if (status >= 400 && status != 401) mcpLog.warning(line) else mcpLog.info(line)
        }
    }
}

fun gateway(secret: String, gatewayPassword: String? = null): Javalin {
    require(gatewayPassword == null || (gatewayPassword.length in 16..512 && gatewayPassword.isNotBlank() && gatewayPassword != secret)) { "GATEWAY_PASSWORD must be distinct and 16–512 characters" }
    require(secret.matches(Regex("[0-9a-f]{64}")))
    val expected = "Bearer $secret".toByteArray()
    val tunnel = Tunnel()
    val heartbeat = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mcp-heartbeat").apply { isDaemon = true }
    }
    heartbeat.scheduleAtFixedRate({ tunnel.ping() }, 25, 25, TimeUnit.SECONDS)
    val styleHash = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(oauthPageCss.toByteArray(Charsets.UTF_8))
    )
    val app = Javalin.create { it.http.maxRequestSize = 32768L }
    app.events { it.serverStopping { heartbeat.shutdownNow() } }
    app.get("/health") { it.result("ok") }
    val enrollment = DeviceEnrollment(System.getenv("VESPER_ENROLLMENT_FILE")?.takeIf { it.isNotBlank() }?.let { java.nio.file.Path.of(it) })
    installBrowserPairingRoutes(app, secret, enrollment, gatewayPassword)
    app.ws("/device") { ws ->
        ws.onConnect { socket ->
            if (MessageDigest.isEqual(expected, socket.header("Authorization").orEmpty().toByteArray()) ||
                enrollment.authorized(socket.header("Authorization"))) {
                if (socket.header("X-Vesper-Heartbeat") == "1") socket.session.idleTimeout = Duration.ZERO
                tunnel.attach(socket)
            } else {
                mcpLog.warning("tunnel_rejected")
                socket.session.close(1008, "Unauthorized")
            }
        }
        ws.onMessage { tunnel.receive(it, it.message()) }
        ws.onClose {
            mcpLog.info("tunnel_closed code=${it.status()}")
            tunnel.detach(it)
        }
        ws.onError {
            mcpLog.warning("tunnel_error error=${it.error()?.javaClass?.simpleName ?: "unknown"}")
            tunnel.detach(it)
        }
    }
    endpoints.forEach { (path, method) ->
        val handler = io.javalin.http.Handler { ctx ->
            ctx.header("Cache-Control", "no-store")
            ctx.header("Referrer-Policy", "no-referrer")
            ctx.header("X-Content-Type-Options", "nosniff")
            ctx.header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
            val response = tunnel.forward(Request(method, path, ctx.queryString().orEmpty(),
                ctx.body(), ctx.header("Authorization").orEmpty(), ctx.contentType().orEmpty(),
                ctx.header("Origin").orEmpty()))
            if (response == null) {
                ctx.status(503).header("Retry-After", "30").contentType("application/json")
                    .result(JSONObject().put("error", "temporarily_unavailable").toString())
            } else {
                val headers = response.getJSONObject("headers")
                val contentType = headers.optString("Content-Type", "application/json")
                ctx.contentType(contentType)
                if (path in setOf("/authorize", "/decision") &&
                    contentType.substringBefore(';') == "text/html") {
                    ctx.header("Content-Security-Policy",
                        "default-src 'none'; style-src 'sha256-$styleHash'; frame-ancestors 'none'; base-uri 'none'")
                }
                for (name in listOf("Location", "WWW-Authenticate", "Allow")) {
                    if (headers.has(name)) ctx.header(name, headers.getString(name))
                }
                ctx.status(response.getInt("status")).result(response.getString("body"))
            }
        }
        if (method == "GET") app.get(path, handler) else app.post(path, handler)
    }
    app.get("/mcp") {
        mcpLog.info("request method=GET route=/mcp status=405 detail=sse_unsupported")
        it.status(405).header("Allow", "POST")
    }
    return app
}

fun main() {
    gateway(System.getenv("PAIRING_SECRET") ?: error("Set PAIRING_SECRET"),
        System.getenv("GATEWAY_PASSWORD") ?: error("Set GATEWAY_PASSWORD"))
        .start(System.getenv("PORT")?.toInt() ?: 8080)
}

