<div align="center">

# Vesper Gateway

**Connect your music to your AI assistant.**

A lightweight, self-hosted MCP relay for Vesper on Android.

[![Gateway CI](https://github.com/vespermusicapp/vesper-gateway/actions/workflows/ci.yml/badge.svg)](https://github.com/vespermusicapp/vesper-gateway/actions/workflows/ci.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
![Kotlin](https://img.shields.io/badge/Kotlin-JVM-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-21-ED8B00)

[Android app](https://github.com/vespermusicapp/vesper) · [Setup](#getting-started) · [Self-hosting](#self-hosting) · [Issues](https://github.com/vespermusicapp/vesper-gateway/issues)

[![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https%3A%2F%2Fgithub.com%2Fvespermusicapp%2Fvesper-gateway)

</div>

## Overview

Vesper Gateway connects compatible Model Context Protocol (MCP) clients, including ChatGPT, to a paired Vesper Android installation. Ask about your music, manage playlists or control playback using permissions you approve on your phone.

The gateway is a relay, not a music streaming server. Your phone owns the music library, playback engine and OAuth grants. The gateway operator is trusted and can observe relayed requests.

## Features

- JSON-based Streamable HTTP MCP transport over HTTPS.
- Android-owned OAuth authorization with dynamic client registration and S256 PKCE.
- Code-free device reconnection using Android Keystore P-256 signatures and single-use challenges.
- Optional persistent device enrollment across gateway restarts.
- Rotating refresh tokens and fixed 30-day client authorization with the matching updated Android build.
- Granular permissions and independent consent for each MCP client.
- WebSocket relay, heartbeat, bounded requests and temporary offline responses.
- Docker deployment and automated GitHub Actions verification.

## Architecture

```mermaid
flowchart LR
    A[MCP client] <-->|HTTPS / OAuth / MCP| B[Vesper Gateway]
    B <-->|Authenticated WebSocket| C[Vesper Android]
    C --> D[Playback and library]
    C --> E[OAuth grants and consent]
```

One gateway supports one enrolled installation and one active device tunnel. No audio is streamed through the gateway.

## Getting started

1. Deploy your own gateway using the instructions below. The official Vesper gateway is a private-use instance, not a shared public relay.
2. In Vesper, open **Settings → MCP → Start setup** and grant the requested notification and overlay permissions.
3. Open your gateway's `/connect` page, sign in as its administrator, and select **Connect Vesper**. Approve the matching pairing request on the phone.
4. Add `https://YOUR-HOST/mcp` to your compatible MCP client using Streamable HTTP and OAuth.
5. Review the requested scopes on your phone and approve only those you want to grant.

The Android app does not require a pasted administrator access code. First-time enrollment still requires administrator authorization in the browser. Previously enrolled devices can authenticate automatically.

**Compatibility:** the current Android pairing implementation uses `https://vesper-mcp.onrender.com` as its trusted origin. For a different self-hosted domain, configure the matching Android and gateway pairing origin and rebuild both. Client support for refresh tokens varies.

## Self-hosting

### Requirements

JDK 21 or Docker, an HTTPS endpoint supporting WebSocket upgrades, and a matching Vesper Android build.

### Docker

```bash
docker build -t vesper-gateway .
export PAIRING_SECRET="$(openssl rand -hex 32)"
read -rs -p "Gateway password: " GATEWAY_PASSWORD; echo
export GATEWAY_PASSWORD
docker run --rm -p 127.0.0.1:8080:8080 --env PAIRING_SECRET --env GATEWAY_PASSWORD vesper-gateway
```

Save the generated secret securely for subsequent runs. Put a TLS reverse proxy in front of the local port for remote access.

### Render

[![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https%3A%2F%2Fgithub.com%2Fvespermusicapp%2Fvesper-gateway)

Click the button to create a free Docker web service from the included Blueprint. Enter your own `PAIRING_SECRET` (64 lowercase hex characters) and `GATEWAY_PASSWORD` (at least 16 characters) when prompted. Review the service and confirm deployment. Free instances do not retain enrollment across restarts. Custom gateway domains require a matching Android build as described above.

Connect this repository to a Docker web service, select `./Dockerfile`, configure `/health` as the health check and use a single instance. Set the required environment variables in the dashboard. To retain enrollment across restarts, mount a persistent disk and configure the enrollment file on it; this is optional and may require a paid plan.

### Configuration

| Variable | Required | Description |
| --- | --- | --- |
| `PAIRING_SECRET` | Yes | Private 64-character lowercase hexadecimal administrator secret |
| `GATEWAY_PASSWORD` | Yes | Distinct strong browser enrollment password, 16–512 characters |
| `PORT` | No | HTTP port, defaults to `8080` |
| `VESPER_ENROLLMENT_FILE` | No | Persistent identity file, e.g. `/var/data/vesper-enrollment.json` |
| `VESPER_ANDROID_CERT_SHA256` | No | Defaults to the official universal Vesper signing certificate; override with comma-separated public fingerprints for custom builds |

Never commit actual secrets. See [`.env.example`](.env.example). Ensure the container's non-root user can write to the enrollment directory.

### Administrator sign-in

Enter your `GATEWAY_PASSWORD` on `/connect`. Keep `PAIRING_SECRET` separate for internal authentication. The browser admin session lasts eight hours and is separate from client authorization. The phone receives its own random device credential directly over HTTPS. The admin secret must never be distributed to MCP clients.

## Authentication and session lifetime

| Item | Lifetime / behavior |
| --- | --- |
| Browser admin session | 8 hours |
| Initial pairing challenge | 2 minutes |
| Device authentication challenge | 60 seconds, single use |
| OAuth authorization code | 1 minute |
| OAuth access token | Up to 1 hour |
| OAuth refresh authorization | Fixed 30 days with updated Android build |
| Phone offline | HTTP 503 with Retry-After; not an authorization failure |

Disconnecting the transport does not intentionally revoke client grants in the updated app. Explicit revocation remains available in Android settings. Refresh requests still require the phone online. Gateway restarts require re-enrollment unless persistent identity storage is configured; with it, the enrolled phone can obtain a new device credential using its signing key. Existing installations may need one initial pairing after migration.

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
uses the foreground MCP service. Legacy client codes remain read-only for playback and the upcoming queue.

For artwork, use `upload_playlist_cover` with the playlist ID and
`image_base64`, a raw base64 string containing JPEG, PNG, or WebP image bytes.
Resize and compress to **20 KiB or less** before encoding. Clients need
access to the file bytes to supply them. The phone decodes and stores the
cover locally. URL fetching and updating YouTube Music playlists are
outside these tools.

## API routes

| Route | Purpose |
| --- | --- |
| `/health` | Process health check |
| `/connect` | Administrator pairing page |
| `/connect/device/challenge` | Request a device authentication challenge |
| `/connect/device/authenticate` | Verify signed device proof |
| `/device` | Authenticated WebSocket tunnel |
| `/mcp` | MCP Streamable HTTP endpoint |
| `/authorize`, `/token`, `/register` | Relayed OAuth endpoints |

## Security and limitations

- Trust the gateway operator and TLS terminator: they can observe or replay relayed bearer tokens. Avoid logging headers, bodies and query strings.
- Keep administrator secrets private, restrict direct HTTP access and apply edge rate limits.
- New installations require explicit enrollment. Unknown device identities are rejected.
- A powered-off or disconnected phone cannot execute tools or refresh OAuth tokens. Clients may handle temporary failures differently.
- No multi-device routing or legacy HTTP+SSE transport. Do not blindly retry playback commands after a timeout.
- Android background restrictions may interrupt the tunnel. Use the app's foreground service where supported.

## Development

```bash
git clone https://github.com/vespermusicapp/vesper-gateway.git
cd vesper-gateway
./gradlew test installDist
```

Set `PAIRING_SECRET` and `GATEWAY_PASSWORD` before running `./gradlew run`. Check `http://localhost:8080/health` for process health. Keep vendored protocol models and OAuth page styles synchronized with the Android app.

## Troubleshooting

Check the gateway logs and `adb logcat -s VesperMcp`. Match request IDs across the two processes. `detail=phone_offline` means there is no attached phone; it does not mean the OAuth grant has been revoked. Verify the trusted pairing origin, signing certificate fingerprints, and persistent storage permissions if reconnection fails.

## Contributing

Open an issue or pull request with a description of the change and relevant test results. Never include access tokens, administrator secrets or personal playback data in reports.

## License

Licensed under [GPL-3.0-only](LICENSE). Dependencies retain their respective licenses.

---

<div align="center">
Part of the <a href="https://github.com/vespermusicapp">Vesper</a> project.
</div>
