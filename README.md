# MCP Connect (experimental)

Vesper runs OAuth and the JSON-only Streamable HTTP MCP server on the phone.
The public relay serves one paired device. It has no OAuth database or playback API.

## Try it

1. Generate a unique key with `openssl rand -hex 32`. Store it as a private runtime
   environment variable named `PAIRING_SECRET`. Rotate it and restart the gateway
   if it leaks. Anyone holding this key can impersonate the phone when it is offline.
2. On Render use the repository root as Docker context, `mcp-gateway/Dockerfile`
   as Dockerfile, one instance and `/health` as the process health check.
   The service reads `PORT` (default 8080). Require HTTPS with WebSocket upgrade
   support, and restrict direct access to the plaintext internal port.
3. Generate the Admin code locally, using the deployed HTTPS origin and the
   same pairing key configured in Render. The command prompts for the key
   without echoing it. Treat the resulting code as a secret.

   ```sh
   python3 -c 'import base64,getpass,re; origin=input("HTTPS gateway origin: ").strip().rstrip("/"); key=getpass.getpass("Pairing key: "); assert re.fullmatch(r"[a-f0-9]{64}", key), "Expected a 64-character lowercase hex key"; host=base64.urlsafe_b64encode(origin.encode()).decode().rstrip("="); print(f"vesper-v1.admin.{host}.{key}")'
   ```

   Paste the Admin code in Vesper **Settings → MCP → Access code** and select
   **Connect**. When the host is connected, use **Create Client code** to
   share read-only access to the current track and upcoming queue. Paste that
   code into the same field on a second Vesper phone. Client codes expire in
   one hour and are scoped to the host that issued them. The host can revoke
   individual grants under **Authorized clients**.
4. Add `https://YOUR-HOST/mcp` as an OAuth connector in ChatGPT. The phone
   supports public client registration or client ID `vesper-chatgpt` with no
   client secret. Vesper supports the stable ChatGPT callback and ChatGPT
   callback-ID URLs. Authorization codes are bound to the exact redirect
   URI registered and used by the client. Other callback origins,
   confidential client authentication and refresh tokens are unsupported.
5. Match the browser code in Vesper, review scopes, approve or deny and return
   to the browser. Requests expire after two minutes. Authorization codes last
   one minute and require S256 PKCE. Tokens expire after one hour.
6. Ask for the current song with `playback.read` (default), including
   position and duration in milliseconds (null for unknown duration). To ask
   “What’s up next?”, request `queue.read` and approve it on the phone. The
   `up_next` tool returns up to 20 upcoming titles and artists in queue order
   and a `hasMore` flag. Existing tokens need fresh consent for this scope. Request
   `playback.control` for pause, resume, next and previous. Start a queue in Vesper first.
   Disconnect in Settings to revoke all grants. Reconnect and reauthorize after
   manual disconnection or process death.

## Operating limits

Treat the gateway, TLS terminator and operator as trusted. They can read or replay
bearer tokens, change responses and observe track metadata. Disable access logs,
query string logging, body tracing and header capture at every layer. Apply edge
rate limits to registration, authorization and WebSocket upgrades. The relay
uses bounded in-flight requests and returns 503 while offline or after a timeout.
Do not automatically retry playback commands after timeouts.

Vesper saves public client IDs and callback URLs for each gateway on the phone
so ChatGPT can reauthorize after a restart. The pairing key, grants, and tokens
live in memory. Enter the pairing key again when starting a new session. A
user-started foreground service keeps MCP available after closing the activity.
Enable notifications for the status and Disconnect button.
Temporary transport failures retry while the foreground session is active, with
delays capped at 30 seconds. A newly available network can trigger a retry sooner.
Existing grants keep their original expiry. Force-stop and process death clear
the active session.
Android can still restrict background network access. Google Play distribution
requires review of the specialUse foreground service declaration.
There is no SSE stream or multi-device routing.
The Android assistant switch controls the separate AppFunctions integration.

## Verification

From the repository root with JDK 21 run

```sh
./gradlew -p mcp-gateway test installDist
./gradlew :app:compileDebugKotlin
docker build -f mcp-gateway/Dockerfile -t vesper-gateway .
```

The JVM tests compile the phone protocol as test sources only. The gateway
distribution includes the wire format and relay only. Before exposing an
instance, verify denial, expiry, disconnect and each scope on a real device.
