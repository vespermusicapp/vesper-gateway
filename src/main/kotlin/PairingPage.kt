internal val pairingPage = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Connect Vesper</title>
<link rel="stylesheet" href="/connect/page.css">
<script defer src="/connect/page.js"></script>
</head>
<body>
<main>
  <div class="brand">vesper.</div>
  <h1>Connect your phone</h1>
  <p>Pair this browser with the Vesper app on the same Android device.</p>
  <button id="start">Connect Vesper</button>
  <section id="pairing" hidden>
    <p class="small">Match this code in Vesper</p>
    <output id="code"></output>
    <p>Approve the request in the app. Your Admin access code stays on your phone.</p>
    <div class="actions">
      <button id="retry" class="secondary">Retry local connection</button>
      <a id="open" class="secondary" href="/connect/app">Open Vesper</a>
    </div>
  </section>
  <p id="status" role="status" aria-live="polite">Ready to connect.</p>
  <section id="result" hidden>
    <p class="small">Installation ID</p>
    <output class="identity" id="identity"></output>
    <p>Vesper is connected. Each MCP client still needs separate authorization.</p>
  </section>
  <p class="hint">First time? Connect the official gateway using your Admin code in Vesper Settings → MCP. Then return to this page.</p>
</main>
</body>
</html>
""".trimIndent()

internal val pairingStyles = """
:root{color-scheme:dark;font-family:system-ui,sans-serif;background:#0b0b0e;color:#f2f1f5}
*{box-sizing:border-box}body{margin:0;padding:24px;min-height:100svh;display:grid;place-items:center;background:radial-gradient(ellipse at 15% 0%,#272934,#0b0b0e 62%)}
main{width:min(100%,440px);padding:30px;border:1px solid #ffffff1a;border-radius:28px;background:#ffffff07}
.brand{font-size:22px;font-weight:650;letter-spacing:-1px;margin-bottom:34px}h1{font-size:32px;line-height:1.1;letter-spacing:-1.2px;margin:0 0 12px}p{color:#bcbac5;line-height:1.55}button,a.secondary{cursor:pointer;font:inherit;border-radius:24px;border:1px solid #ffffff24;padding:12px 16px;text-align:center}button{background:#f1eff4;color:#13121a;font-weight:650;width:100%;margin-top:12px}button:disabled{opacity:.55;cursor:default}.secondary{background:#ffffff0b;color:#eee;text-decoration:none;display:block}.actions{display:grid;gap:8px}.actions button{margin:0}[hidden]{display:none!important}section{margin-top:24px;border-top:1px solid #ffffff18;padding-top:12px}.small{font-size:12px;text-transform:uppercase;letter-spacing:.08em}output{font-family:ui-monospace,monospace;font-size:28px;letter-spacing:3px}.identity{overflow-wrap:anywhere;font-size:15px;letter-spacing:0;display:block;color:#afdfbd}.hint{font-size:12px;margin-bottom:0}#status{color:#dfdbea}
""".trimIndent()

internal val pairingScript = """
"use strict";
const ui = id => document.getElementById(id);
let current = null;
let generation = 0;
let pollTimer = null;
let localBusy = false;
function status(message) { ui("status").textContent = message; }
async function post(path, data, signal) {
  const response = await fetch(path, {method:"POST", headers:{"Content-Type":"application/json"},
    body:JSON.stringify(data), cache:"no-store", credentials:"same-origin", signal});
  if (!response.ok) throw new Error("Request failed: " + response.status);
  return response.json();
}
async function localRequest() {
  const ticket = current;
  if (!ticket || localBusy) return;
  localBusy = true;
  ui("retry").disabled = true;
  const timer = new AbortController();
  const timeout = setTimeout(() => timer.abort(), 8000);
  try {
    const response = await fetch("http://127.0.0.1:8763/pair", {
      method:"POST", mode:"cors", credentials:"omit",
      headers:{"Content-Type":"application/json"},
      body:JSON.stringify({challenge:ticket.challenge}),
      targetAddressSpace:"loopback", signal:timer.signal, cache:"no-store"
    });
    if (response.status !== 202) throw new Error("Local pairing unavailable");
    if (current === ticket) status("Request sent. Open Vesper and approve the matching code.");
  } catch (_) {
    if (current === ticket) status("Local connection unavailable. Open Vesper using the link or switch to the app, then retry.");
  } finally {
    clearTimeout(timeout);
    localBusy = false;
    ui("retry").disabled = false;
  }
}
async function poll(ticket, run) {
  if (run !== generation || current !== ticket) return;
  if (Date.now() >= ticket.deadline) {
    current = null;
    ui("pairing").hidden = true;
    ui("start").disabled = false;
    status("Request expired. Start a new connection.");
    return;
  }
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 5000);
  try {
    const result = await post("/connect/status", {challenge:ticket.challenge,pollToken:ticket.pollToken}, controller.signal);
    if (run !== generation || current !== ticket) return;
    if (result.state === "complete" && typeof result.installationId === "string") {
      current = null;
      ui("pairing").hidden = true;
      ui("identity").textContent = result.installationId;
      ui("result").hidden = false;
      ui("start").disabled = false;
      status("Connected successfully.");
      return;
    }
  } catch (_) {
    // A brief gateway restart or network loss should not discard the current challenge.
  } finally { clearTimeout(timeout); }
  if (run === generation && current === ticket) pollTimer = setTimeout(() => poll(ticket,run), 1500);
}
ui("start").addEventListener("click", async () => {
  const run = ++generation;
  clearTimeout(pollTimer);
  current = null;
  ui("start").disabled = true;
  ui("pairing").hidden = true;
  ui("result").hidden = true;
  status("Creating a secure pairing challenge…");
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 10000);
  try {
    const ticket = await post("/connect/challenge", {}, controller.signal);
    if (run !== generation) return;
    ticket.deadline = Date.now() + ticket.expiresInMs;
    current = ticket;
    ui("code").textContent = ticket.code;
    ui("open").href = "/connect/app#" + encodeURIComponent(ticket.challenge);
    ui("pairing").hidden = false;
    poll(ticket,run);
    await localRequest();
  } catch (_) {
    if (run === generation) {
      status("Could not start pairing. Try again.");
      ui("start").disabled = false;
    }
  } finally { clearTimeout(timeout); }
});
ui("retry").addEventListener("click", localRequest);
""".trimIndent()
