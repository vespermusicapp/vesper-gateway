package vesper.mcp

import org.json.JSONObject

fun json(vararg entries: Pair<String, Any?>) = JSONObject().apply {
    entries.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

data class Request(
    val method: String, val path: String, val query: String = "", val body: String = "",
    val auth: String = "", val type: String = "", val origin: String = ""
) {
    fun encode(id: String) = json("id" to id, "method" to method, "path" to path,
        "query" to query, "body" to body, "auth" to auth, "type" to type, "origin" to origin).toString()

    companion object {
        fun decode(o: JSONObject) = Request(o.getString("method"), o.getString("path"),
            o.getString("query"), o.getString("body"), o.getString("auth"),
            o.getString("type"), o.getString("origin"))
    }
}

data class Reply(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap(),
                 val diagnostic: String? = null) {
    // Diagnostics stay with the process that produced the reply.
    fun encode(id: String) = json("id" to id, "status" to status, "body" to body,
        "headers" to JSONObject(headers)).toString()
}

val endpoints = mapOf(
    "/.well-known/oauth-protected-resource/mcp" to "GET",
    "/.well-known/oauth-protected-resource" to "GET",
    "/.well-known/oauth-authorization-server" to "GET",
    "/authorize" to "GET", "/decision" to "GET",
    "/register" to "POST", "/token" to "POST", "/mcp" to "POST"
)

