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
  <p>Only the gateway administrator can connect their Vesper device.</p>
  <div id="login" hidden>
    <label for="admin-code">Gateway password</label>
    <input id="admin-code" type="password" autocomplete="off" spellcheck="false" maxlength="512" placeholder="Enter gateway password">
    <button id="sign-in">Connect securely</button>
  </div>
  <div id="admin" hidden>
    <button id="start">Connect Vesper</button>
    <button id="sign-out" class="secondary">Sign out</button>
  </div>
  <section id="pairing" hidden>
    <p class="small">Match this code in Vesper</p>
    <output id="code"></output>
    <p>Approve the request in the app. Approve only if you initiated this connection.</p>
    <div class="actions">
      <button id="retry" class="secondary">Retry local connection</button>
      <a id="open" class="secondary" href="/connect/app">Open Vesper</a>
    </div>
  </section>
  <p id="status" role="status" aria-live="polite">Checking admin session…</p>
  <section id="result" hidden>
    <p class="small">Installation ID</p>
    <output class="identity" id="identity"></output>
    <p>Vesper is connected. Each MCP client still needs separate authorization.</p>
  </section>
  <p class="hint">Sign in using the private gateway password for this gateway. On your phone, finish MCP setup in Vesper before connecting. The phone does not need an access code.</p>
</main>
</body>
</html>
""".trimIndent()

internal val pairingStyles = """
:root{color-scheme:dark;font-family:system-ui,sans-serif;background:#0b0b0e;color:#f2f1f5}
*{box-sizing:border-box}body{margin:0;padding:24px;min-height:100svh;display:grid;place-items:center;background:radial-gradient(ellipse at 15% 0%,#272934,#0b0b0e 62%)}
main{width:min(100%,440px);padding:30px;border:1px solid #ffffff1a;border-radius:28px;background:#ffffff07}
.brand{font-size:22px;font-weight:650;letter-spacing:-1px;margin-bottom:34px}h1{font-size:32px;line-height:1.1;letter-spacing:-1.2px;margin:0 0 12px}p{color:#bcbac5;line-height:1.55}button,a.secondary{cursor:pointer;font:inherit;border-radius:24px;border:1px solid #ffffff24;padding:12px 16px;text-align:center}button{background:#f1eff4;color:#13121a;font-weight:650;width:100%;margin-top:12px}button:disabled{opacity:.55;cursor:default}.secondary{background:#ffffff0b;color:#eee;text-decoration:none;display:block}.actions{display:grid;gap:8px}.actions button{margin:0}[hidden]{display:none!important}section{margin-top:24px;border-top:1px solid #ffffff18;padding-top:12px}.small{font-size:12px;text-transform:uppercase;letter-spacing:.08em}output{font-family:ui-monospace,monospace;font-size:28px;letter-spacing:3px}.identity{overflow-wrap:anywhere;font-size:15px;letter-spacing:0;display:block;color:#afdfbd}label{display:block;font-size:13px;color:#c5c3ce;margin:20px 0 7px}input{width:100%;padding:12px 14px;border:1px solid #ffffff30;border-radius:14px;background:#ffffff08;color:#f1f0f5;font:inherit}input:focus-visible{outline:2px solid #b3a7ef;outline-offset:2px}.hint{font-size:12px;margin-bottom:0}#status{color:#dfdbea}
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
  if (!response.ok) {
    const error = new Error("Request failed: " + response.status);
    error.status = response.status;
    throw error;
  }
  return response.json();
}
function showAdmin(signedIn, message) {
  ++generation;
  clearTimeout(pollTimer);
  current = null;
  ui("login").hidden = signedIn;
  ui("admin").hidden = !signedIn;
  ui("pairing").hidden = true;
  ui("result").hidden = true;
  ui("identity").textContent = "";
  ui("start").disabled = false;
  status(message);
}
async function session() {
  try {
    const result = await post("/connect/session", {});
    showAdmin(result.authenticated, result.authenticated ? "Ready to connect." : "Enter your gateway password.");
  } catch (_) { showAdmin(false, "Unable to check session. Try signing in."); }
}
async function signIn() {
  const code = ui("admin-code").value;
  ui("admin-code").value = "";
  if (!code) { status("Enter the Gateway password."); return; }
  ui("sign-in").disabled = true;
  status("Checking gateway password…");
  try {
    await post("/connect/login", {code});
    showAdmin(true, "Ready to connect.");
  } catch (error) { status(error.status === 401 ? "Invalid gateway password." : error.status === 429 ? "Too many attempts. Try again in a minute." : "Sign-in unavailable. Try again."); }
  finally { ui("sign-in").disabled = false; }
}
ui("sign-in").addEventListener("click", signIn);
ui("admin-code").addEventListener("keydown", event => {
  if (event.key === "Enter" && !ui("sign-in").disabled) signIn();
});
ui("sign-out").addEventListener("click", async () => {
  ui("sign-out").disabled = true;
  try { await post("/connect/logout", {}); showAdmin(false, "Signed out."); }
  catch (_) { status("Could not sign out. Try again."); }
  finally { ui("sign-out").disabled = false; }
});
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
    if (current === ticket) status("Request sent. Approve the matching code in the Vesper popup.");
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
  } catch (error) {
    if (run === generation && error.status === 401) {
      showAdmin(false, "Admin session expired. Sign in again.");
      return;
    }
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
  } catch (error) {
    if (run === generation) {
      if (error.status === 401) {
        showAdmin(false, "Admin session expired. Sign in again.");
        return;
      }
      status("Could not start pairing. Try again.");
      ui("start").disabled = false;
    }
  } finally { clearTimeout(timeout); }
});
ui("retry").addEventListener("click", localRequest);
session();
""".trimIndent()

