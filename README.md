# Vesper Gateway

Vesper runs OAuth and the JSON-only Streamable HTTP MCP server on the phone.
The public relay serves one paired device. It has no OAuth database or playback API.

## Try it

1. Generate a unique key with `openssl rand -hex 32`. Store it as a private runtime
   environment variable named `PAIRING_SECRET`. Rotate it and restart the gateway
   if it leaks. Anyone holding this key can impersonate the phone when it is offline.
2. On Render connect this repository, use the repository root as the Docker
   context, `./Dockerfile` as the Dockerfile, one instance, and `/health`
   as the process health check.
   The service reads `PORT` (default 8080). Require HTTPS with WebSocket upgrade
   support, and restrict direct access to the plaintext internal port.
   When migrating an existing Render service, switch its repository to this
   one and keep its existing public URL and `PAIRING_SECRET`.
3. Generate the Admin code locally, using the deployed HTTPS origin and the
   same pairing key configured in Render. The command prompts for the key
   without echoing it. Treat the resulting code as a secret.

   ```sh
   python3 -c 'import base64,getpass,re; origin=input("HTTPS gateway origin: ").strip().rstrip("/"); key=getpass.getpass("Pairing key: "); assert re.fullmatch(r"[a-f0-9]{64}", key), "Expected a 64-character lowercase hex key"; host=base64.urlsafe_b64encode(origin.encode()).decode().rstrip("="); print(f"vesper-v1.admin.{host}.{key}")'
   ```

   Paste the Admin code in Vesper **Settings → MCP → Access code** and select
   **Connect**. The host can revoke individual grants in **Settings → MCP**.
   A valid Client code from another Vesper host can still be pasted into the
   same field for read-only access to that host's current track and queue.
4. Add `https://YOUR-HOST/mcp` as a remote MCP server in your assistant or
   MCP client. Use Streamable HTTP and OAuth with Dynamic Client Registration
   and S256 PKCE. Vesper accepts registered HTTPS callbacks and local HTTP
   callbacks. Native clients that register a literal loopback address
   (`127.0.0.1` or `[::1]`) can select a different port at authorization.
   The authorization code is bound to the exact callback used for consent.
   A client that sends an Origin header can use its approved callback origin
   with its access token. ChatGPT can still use the built-in public client
   ID `vesper-chatgpt` and its supported callbacks. A client that accepts a
   manually entered public client ID can obtain one from `POST /register`.
   Clients that require a client secret, a refresh token or the older HTTP+SSE
   transport need a different configuration.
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

## Browser pairing

Open `https://vesper-mcp.onrender.com/connect` on the same Android phone as Vesper,
sign in as admin, select **Connect Vesper**, and allow browser loopback permission if prompted.
The page sends a short-lived challenge to Vesper on `127.0.0.1:8763`. Compare the
eight-character code on both screens and approve in the app or its system overlay. Enable Display over other apps in Vesper's MCP settings for background prompts; enable notifications for the fallback. If loopback access
fails, use **Open Vesper** or switch to the app and retry.

The phone must already have the Admin code for this gateway saved in MCP
settings. Sign in to the connection page using the same private Admin code
(the Client code cannot sign in). Only one browser admin session is valid at a
time, with an eight-hour lifetime; signing out or signing in again invalidates
the previous session and its pending challenges. The session uses a Secure,
HttpOnly, SameSite=Strict cookie, and the browser does not persist the Admin code
itself. Browser pairing does not issue Admin codes or OAuth credentials,
and each MCP client still requires independent consent. A successful pairing
shows a stable, app-installation-scoped ID derived from the phone's P-256
public key. The Android private key is non-exportable, and the ID changes on
a clean reinstall/data reset. The gateway verifies a signed, single-use
challenge authenticated using the existing Admin credential. The gateway never
returns that credential to the browser. Pairing tickets expire in two minutes; their
separate polling capability is never sent to localhost. They are held in
bounded memory, not persisted across gateway restarts.

For verified Android App Links on the official domain, configure
`VESPER_ANDROID_CERT_SHA256` in Render with the SHA-256 signing certificate
fingerprint (comma-separated fingerprints for authorized builds, if needed).
The gateway publishes it at `/.well-known/assetlinks.json`. This is a public
certificate fingerprint, not a private signing key. The normal access-code
workflow and single-host MCP tunnel remain available. Deploy this gateway
change and the matching Vesper Android build together.

## Approval screen

When Vesper is open, it shows the consent dialog in the app. To see a
consent popover over another app, allow **Display over other apps** during MCP
setup or in Android's app settings. The phone must be unlocked and
Android must permit the launch. Otherwise, tap the MCP access notification
to review the request in Vesper.

The browser shows the verification code on a Liquid Glass-themed waiting
page. Deploy the matching gateway and phone build together to load the
stylesheet under the gateway's content security policy.

## Library, queue and playlist tools

Authorize the scopes you need when creating the OAuth session. Existing
tokens retain their original grants until you reauthorize.

| Scope | Tools |
| --- | --- |
| `playback.read`, `queue.read` | Now playing and upcoming tracks, including IDs |
| `playback.control` | Resume, pause, next, previous, seek, play a track or playlist, and edit the upcoming queue |
| `library.read` | Search tracks, list playlists, and inspect playlist tracks |
| `playlist.write` | Create or rename local playlists, add tracks, remove tracks, and reorder them |
| `playlist.cover` | Upload or remove local playlist covers |
| `playlist.delete` | Delete a local playlist with explicit confirmation |

Keep the Vesper activity available for search, playlist and queue editing.
If Android destroys the activity, open the app again. Basic playback still
uses the foreground MCP service. Client codes remain read-only for playback
and the upcoming queue.

For artwork, use `upload_playlist_cover` with the playlist ID and
`image_base64`, a raw base64 string containing JPEG, PNG, or WebP image bytes.
Resize and compress to **20 KiB or less** before encoding. Clients need
access to the file bytes to supply them. The phone decodes and stores the
cover locally. URL fetching and updating YouTube Music playlists are
outside these tools.

## Operating limits

Treat the gateway, TLS terminator and operator as trusted. They can read or replay
bearer tokens, change responses and observe track metadata. Disable access logs,
query string logging, body tracing and header capture at every layer. Apply edge
rate limits to registration, authorization and WebSocket upgrades. The relay
uses bounded in-flight requests and returns 503 while offline or after a timeout.
Do not automatically retry playback commands after timeouts.

Vesper saves public client IDs and callback URLs for each gateway on the phone
so ChatGPT can reauthorize after a restart. Successful Admin and Client codes
are saved encrypted outside Android backups. A saved Admin connection resumes
when Vesper opens unless the user disconnected it. Use **Forget saved code**
to remove it. Issued OAuth grants and access tokens stay in memory.
A foreground service keeps MCP available after closing the activity. Its quiet
Android notification includes a **Disconnect** button.
Temporary transport failures retry while the foreground session is active, with
delays capped at 30 seconds. A newly available network can trigger a retry sooner.
Existing grants keep their original expiry. Force-stop and process death clear
the active session.
Android can still restrict background network access. Google Play distribution
requires review of the specialUse foreground service declaration.
There is no SSE stream or multi-device routing.

## Build and run

Use JDK 21 and the included Gradle wrapper.

```sh
./gradlew test installDist
./gradlew run
```

Set `PAIRING_SECRET` in your environment before running. It must contain 64
lowercase hexadecimal characters. The HTTP port defaults to 8080 and can be
overridden with `PORT`. A local `GET /health` should return HTTP 200 while
the gateway is up. MCP itself returns HTTP 503 until the phone attaches.

```sh
docker build -t vesper-gateway .
docker run --rm -p 127.0.0.1:8080:8080 --env PAIRING_SECRET vesper-gateway
```

The phone transport models and OAuth page stylesheet are vendored from the
[Vesper app](https://github.com/vespermusicapp/vesper) so this repository can
build on its own. Keep these files in sync when changing the tunnel format
or the consent page styles. The gateway deliberately starts with no app
source, OAuth token store, or music library.

## Troubleshooting

On Render, open the gateway service’s **Logs**. On Android, use `adb logcat -s VesperMcp`.
After reproducing an error, match the `request id` on both sides. The gateway records
tunnel attachment and closure, relay failures, HTTP status, and latency. Android
records retry timing, the MCP operation, and HTTP, JSON-RPC, or tool error codes.
A relay request with `detail=phone_offline` has no matching Android request.
The logs omit access codes, tokens, URLs supplied by clients, and request or response payloads.

## License

Vesper Gateway is licensed under [GPL-3.0-only](LICENSE). Dependencies retain their own licenses.

