package vesper.mcp

// Shared so the relay can allow exactly this stylesheet in its OAuth page CSP.
val oauthPageCss = """
    :root { color-scheme: dark; font-family: system-ui, sans-serif; color: #fcf7f3; background: #100e14; }
    * { box-sizing: border-box; }
    body { margin: 0; min-height: 100vh; min-height: 100svh; display: grid; grid-template-rows: auto 1fr;
           padding: clamp(20px, 5vw, 72px); isolation: isolate; }
    body::before { content: ""; position: fixed; z-index: -1; inset: 0; pointer-events: none;
        background:
            radial-gradient(ellipse at 42% 24%, #f5a59430, transparent 45%),
            radial-gradient(ellipse at 79% 62%, #8c65ba44, transparent 47%),
            radial-gradient(ellipse at 18% 85%, #496f985e, transparent 52%),
            linear-gradient(153deg, #120f16 12%, #211522 48%, #100f18 80%); }
    body::after { content: ""; position: fixed; z-index: -1; pointer-events: none;
        inset: 23% -12% -28%; transform: rotate(-12deg);
        border-radius: 49% 52% 43% 48%;
        background: radial-gradient(ellipse at 47% 8%, #cfa1cd6b, #734c8f26 32%, transparent 62%);
        filter: blur(38px); }
    header { font-weight: 650; font-size: 20px; letter-spacing: -.04em; }
    main { align-self: center; justify-self: center; width: min(100%, 420px); padding: clamp(22px, 5vw, 32px);
          border: 1px solid #ffffff26; border-radius: 26px;
          background: linear-gradient(145deg, #302432da, #17141ee8);
          box-shadow: 0 24px 80px #0006, inset 0 1px #ffffff12; backdrop-filter: blur(22px); }
    h1 { margin: 0 0 10px; font-size: clamp(23px, 5vw, 29px); letter-spacing: -.035em; }
    p { margin: 0; color: #d2c6d0; font-size: 15px; line-height: 1.5; }
    .code { margin: 22px 0; font: 650 clamp(23px, 7vw, 34px) ui-monospace, monospace;
            letter-spacing: .12em; color: #fcf7f3; }
    .waiting { border-top: 1px solid #ffffff24; padding-top: 14px; font-size: 13px; }
""".trimIndent()

