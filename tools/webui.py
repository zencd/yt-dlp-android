#!/usr/bin/env python3
"""Standalone browser UI for the yt-dlp Android REST API.

This script only uses the Python standard library. It serves a small HTML page
and proxies requests to the REST API, adding the password server-side so the
browser never needs to know it.

Start it on a computer that can reach the phone:

    export YTDLP_API_URL=http://192.168.1.50:8765
    export YTDLP_API_PASSWORD='the-password-from-settings'
    python3 tools/webui.py

Then open http://127.0.0.1:8080 in a browser. For a USB connection, run
`adb forward tcp:8765 tcp:8765` first and leave the default API URL.
"""

from __future__ import annotations

import argparse
import getpass
import json
import os
import sys
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_BODY_BYTES = 1024 * 1024


HTML = r"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Download queue</title>
<style>
  :root {
    color-scheme: dark;
    --bg: #111418;
    --panel: #1b2027;
    --panel-2: #232a33;
    --text: #e8edf3;
    --muted: #97a3b3;
    --line: #303946;
    --accent: #6ea8fe;
    --ok: #59c98a;
    --warn: #e2b85c;
    --bad: #ef7b7b;
  }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    background: var(--bg);
    color: var(--text);
    font: 15px/1.45 system-ui, -apple-system, "Segoe UI", sans-serif;
  }
  header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    padding: 22px clamp(16px, 4vw, 48px) 12px;
  }
  h1 { margin: 0; font-size: 24px; }
  #subtitle { margin: 4px 0 0; color: var(--muted); font-size: 14px; }
  main {
    max-width: 1100px;
    margin: 0 auto;
    padding: 8px clamp(16px, 4vw, 48px) 64px;
  }
  .badge {
    display: inline-block;
    padding: 4px 10px;
    border-radius: 999px;
    background: var(--panel-2);
    color: var(--muted);
    font-size: 12px;
    font-weight: 600;
    letter-spacing: .03em;
    text-transform: uppercase;
  }
  .badge.ok { color: var(--ok); }
  .badge.bad { color: var(--bad); }
  form {
    display: flex;
    gap: 10px;
    margin: 8px 0 18px;
  }
  input, button {
    font: inherit;
    border-radius: 9px;
    border: 1px solid var(--line);
  }
  input {
    flex: 1;
    min-width: 0;
    padding: 11px 13px;
    background: var(--panel);
    color: var(--text);
    outline: none;
  }
  input:focus { border-color: var(--accent); }
  button {
    padding: 10px 15px;
    background: var(--panel-2);
    color: var(--text);
    cursor: pointer;
  }
  button:hover:not(:disabled) { border-color: var(--accent); }
  button:disabled { opacity: .45; cursor: default; }
  button.primary { background: #2d5ea8; border-color: #3c74c6; }
  button.danger { color: #ffc4c4; }
  .error {
    margin: 0 0 16px;
    padding: 11px 13px;
    border: 1px solid #6b3535;
    border-radius: 9px;
    background: #2a1b1d;
    color: #ffc4c4;
    white-space: pre-wrap;
  }
  #jobs { display: grid; gap: 12px; }
  .empty { color: var(--muted); }
  .job {
    padding: 14px 16px;
    border: 1px solid var(--line);
    border-radius: 12px;
    background: var(--panel);
  }
  .job-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
  }
  .job-title {
    font-weight: 650;
    overflow-wrap: anywhere;
  }
  .status {
    flex: none;
    padding: 2px 8px;
    border-radius: 999px;
    background: var(--panel-2);
    color: var(--muted);
    font-size: 11px;
    font-weight: 700;
    letter-spacing: .04em;
  }
  .job.fetching .status, .job.downloading .status, .job.processing .status {
    color: var(--accent);
  }
  .job.queued .status, .job.stopping .status, .job.paused .status {
    color: var(--warn);
  }
  .job.completed .status { color: var(--ok); }
  .job.failed .status { color: var(--bad); }
  .url {
    margin-top: 5px;
    color: var(--muted);
    font-size: 12px;
    overflow-wrap: anywhere;
  }
  .bar {
    height: 7px;
    margin: 11px 0 8px;
    overflow: hidden;
    border-radius: 999px;
    background: var(--panel-2);
  }
  .bar > div {
    height: 100%;
    border-radius: inherit;
    background: linear-gradient(90deg, #4f8fe8, #6ea8fe);
    transition: width .35s ease;
  }
  .meta {
    color: var(--muted);
    font-size: 13px;
    overflow-wrap: anywhere;
  }
  .job-error {
    margin-top: 8px;
    color: var(--bad);
    font-size: 13px;
    overflow-wrap: anywhere;
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 12px;
  }
  .actions button { padding: 7px 12px; font-size: 13px; }
  footer {
    max-width: 1100px;
    margin: 0 auto;
    padding: 0 clamp(16px, 4vw, 48px) 32px;
    color: var(--muted);
    font-size: 12px;
  }
</style>
</head>
<body>
<header>
  <div>
    <h1>Download queue</h1>
    <p id="subtitle">Connecting…</p>
  </div>
  <span id="health" class="badge">Connecting</span>
</header>
<main>
  <form id="add-form">
    <input id="url" type="url" placeholder="https://www.youtube.com/watch?v=…" autocomplete="off" required>
    <button class="primary" type="submit">Add download</button>
  </form>
  <div id="error" class="error" hidden></div>
  <section id="jobs" aria-live="polite"></section>
</main>
<footer>
  The password is added by the local proxy and is never exposed to this page.
</footer>
<script>
  const jobsEl = document.getElementById("jobs");
  const errorEl = document.getElementById("error");
  const healthEl = document.getElementById("health");
  const subtitleEl = document.getElementById("subtitle");
  const urlEl = document.getElementById("url");
  const formEl = document.getElementById("add-form");

  let loading = false;
  let timer = null;

  function schedule(delay) {
    clearTimeout(timer);
    timer = setTimeout(refresh, delay);
  }

  function showError(message) {
    errorEl.textContent = message;
    errorEl.hidden = false;
  }

  function clearError() {
    errorEl.hidden = true;
    errorEl.textContent = "";
  }

  function escapeText(value) {
    const div = document.createElement("div");
    div.textContent = value == null ? "" : String(value);
    return div.innerHTML;
  }

  function escapeAttr(value) {
    return escapeText(value).replaceAll('"', "&quot;").replaceAll("'", "&#39;");
  }

  function formatBytes(value) {
    const bytes = Number(value) || 0;
    if (bytes <= 0) return "0 B";
    const units = ["B", "KiB", "MiB", "GiB", "TiB"];
    const index = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
    const amount = bytes / Math.pow(1024, index);
    return (index === 0 ? amount.toFixed(0) : amount.toFixed(1)) + " " + units[index];
  }

  function formatSpeed(value) {
    return formatBytes(value) + "/s";
  }

  function formatEta(value) {
    if (value == null) return "—";
    let seconds = Math.max(0, Math.round(Number(value) || 0));
    if (seconds < 60) return seconds + "s";
    const minutes = Math.floor(seconds / 60);
    seconds %= 60;
    if (minutes < 60) return minutes + "m " + seconds + "s";
    const hours = Math.floor(minutes / 60);
    return hours + "h " + (minutes % 60) + "m";
  }

  function statusClass(status) {
    return String(status || "").toLowerCase().replace(/[^a-z]/g, "");
  }

  function actionButtons(job) {
    const id = escapeAttr(job.id);
    const status = job.status;
    const active = status === "FETCHING" || status === "DOWNLOADING" || status === "PROCESSING";
    const finished = status === "COMPLETED" || status === "FAILED";
    const stopping = status === "STOPPING";
    const buttons = [];

    if (status === "PAUSED" || status === "FAILED") {
      buttons.push(`<button data-action="start" data-id="${id}">Start</button>`);
    }
    if (status === "QUEUED" || active) {
      buttons.push(`<button data-action="pause" data-id="${id}">Pause</button>`);
    }
    if (stopping) {
      buttons.push(`<button disabled>Stopping…</button>`);
    } else if (finished) {
      buttons.push(`<button class="danger" data-action="stop" data-id="${id}">Remove</button>`);
    } else {
      buttons.push(`<button class="danger" data-action="stop" data-id="${id}">Stop</button>`);
    }
    return buttons.join("");
  }

  function jobCard(job) {
    const status = job.status || "UNKNOWN";
    const progress = Math.max(0, Math.min(100, Number(job.progress) || 0));
    const active = status === "FETCHING" || status === "DOWNLOADING" ||
      status === "PROCESSING" || status === "QUEUED";
    const title = job.title || job.url || job.id;
    const meta = [];

    if (active) {
      meta.push(Math.round(progress) + "%");
      if (job.total > 0) {
        meta.push(formatBytes(job.downloaded) + " / " + formatBytes(job.total));
      }
      if (job.speed > 0) meta.push(formatSpeed(job.speed));
      if (job.eta != null) meta.push("ETA " + formatEta(job.eta));
    }
    if (job.phase) meta.push(job.phase);
    if (job.message) meta.push(job.message);
    if (status === "COMPLETED" && job.outputName) meta.push(job.outputName);

    return `<article class="job ${statusClass(status)}">
      <div class="job-head">
        <div class="job-title" title="${escapeAttr(job.url)}">${escapeText(title)}</div>
        <span class="status">${escapeText(status)}</span>
      </div>
      <div class="url">${escapeText(job.url)}</div>
      <div class="bar"><div style="width:${progress}%"></div></div>
      <div class="meta">${escapeText(meta.join(" · "))}</div>
      ${job.error ? `<div class="job-error">${escapeText(job.error)}</div>` : ""}
      <div class="actions">${actionButtons(job)}</div>
    </article>`;
  }

  async function api(path, options) {
    const response = await fetch(path, options);
    const text = await response.text();
    let data = null;
    if (text) {
      try {
        data = JSON.parse(text);
      } catch (_) {
        data = text;
      }
    }
    if (!response.ok) {
      const message = data && typeof data === "object" && data.error
        ? data.error
        : (response.status + " " + response.statusText).trim();
      throw new Error(message);
    }
    return data;
  }

  async function refresh() {
    if (loading) {
      schedule(500);
      return;
    }
    loading = true;
    try {
      const jobs = await api("/api/downloads");
      const list = Array.isArray(jobs) ? jobs : [];
      subtitleEl.textContent = list.length === 1 ? "1 download" : list.length + " downloads";
      jobsEl.innerHTML = list.length
        ? list.map(jobCard).join("")
        : '<p class="empty">No downloads yet. Paste a URL above to add one.</p>';
      healthEl.textContent = "Connected";
      healthEl.className = "badge ok";
      clearError();
    } catch (error) {
      healthEl.textContent = "Offline";
      healthEl.className = "badge bad";
      showError("Cannot reach the REST API: " + error.message);
    } finally {
      loading = false;
      schedule(2000);
    }
  }

  jobsEl.addEventListener("click", async (event) => {
    const button = event.target.closest("button[data-action]");
    if (!button) return;
    button.disabled = true;
    try {
      const id = encodeURIComponent(button.dataset.id);
      await api("/api/downloads/" + id + "/" + button.dataset.action, { method: "POST" });
      clearError();
      schedule(250);
    } catch (error) {
      showError(error.message);
      button.disabled = false;
    }
  });

  formEl.addEventListener("submit", async (event) => {
    event.preventDefault();
    const url = urlEl.value.trim();
    if (!url) return;
    const button = formEl.querySelector("button");
    button.disabled = true;
    try {
      await api("/api/downloads", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url }),
      });
      urlEl.value = "";
      clearError();
      schedule(250);
    } catch (error) {
      showError(error.message);
    } finally {
      button.disabled = false;
    }
  });

  refresh();
</script>
</body>
</html>
"""


class AppServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(
        self,
        address: tuple[str, int],
        handler: type[BaseHTTPRequestHandler],
        api_url: str,
        password: str,
        timeout: float,
    ) -> None:
        super().__init__(address, handler)
        self.api_url = api_url.rstrip("/")
        self.password = password
        self.timeout = timeout


class Handler(BaseHTTPRequestHandler):
    server_version = "YtDlpWebUI/1.0"

    @property
    def app(self) -> AppServer:
        return self.server  # type: ignore[return-value]

    def log_request(self, code: object = "-", size: object = "-") -> None:
        """Keep the 2-second polling quiet; log actions and errors."""
        try:
            status = int(code)  # type: ignore[arg-type]
        except (TypeError, ValueError):
            status = 0
        if status >= 400 or self.path not in ("/", "/favicon.ico", "/api/downloads"):
            super().log_request(code, size)

    def do_GET(self) -> None:  # noqa: N802 (http.server naming)
        if self.path in ("/", "/index.html"):
            self.send_html(HTML)
        elif self.path == "/favicon.ico":
            self.send_response(204)
            self.end_headers()
        elif self.path.startswith("/api/"):
            self.proxy("GET")
        else:
            self.send_json(404, {"error": "not found"})

    def do_POST(self) -> None:  # noqa: N802 (http.server naming)
        if self.path.startswith("/api/"):
            self.proxy("POST")
        else:
            self.send_json(404, {"error": "not found"})

    def do_PUT(self) -> None:  # noqa: N802 (http.server naming)
        if self.path.startswith("/api/"):
            self.proxy("PUT")
        else:
            self.send_json(404, {"error": "not found"})

    def do_DELETE(self) -> None:  # noqa: N802 (http.server naming)
        if self.path.startswith("/api/"):
            self.proxy("DELETE")
        else:
            self.send_json(404, {"error": "not found"})

    def send_html(self, body: str) -> None:
        data = body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, status: int, payload: object) -> None:
        data = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def read_body(self) -> bytes | None:
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = 0
        if length <= 0:
            return None
        if length > MAX_BODY_BYTES:
            raise ValueError("request body is too large")
        return self.rfile.read(length)

    def proxy(self, method: str) -> None:
        try:
            body = self.read_body()
        except ValueError as exc:
            self.send_json(413, {"error": str(exc)})
            return

        request = urllib.request.Request(
            self.app.api_url + self.path,
            data=body,
            method=method,
        )
        request.add_header("Authorization", "Bearer " + self.app.password)
        if body is not None:
            request.add_header(
                "Content-Type",
                self.headers.get("Content-Type") or "application/json",
            )

        try:
            with urllib.request.urlopen(request, timeout=self.app.timeout) as response:
                data = response.read()
                self.send_response(response.status)
                self.send_header(
                    "Content-Type",
                    response.headers.get("Content-Type", "application/json; charset=utf-8"),
                )
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if data:
                    self.wfile.write(data)
        except urllib.error.HTTPError as exc:
            data = exc.read()
            self.send_response(exc.code)
            self.send_header(
                "Content-Type",
                exc.headers.get("Content-Type", "application/json; charset=utf-8"),
            )
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if data:
                self.wfile.write(data)
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            self.send_json(
                502,
                {"error": f"cannot reach {self.app.api_url}: {exc}"},
            )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Browser UI and local proxy for the yt-dlp Android REST API.",
    )
    parser.add_argument(
        "--api",
        default=os.environ.get("YTDLP_API_URL", "http://127.0.0.1:8765"),
        help="REST API base URL (default: %(default)s; env: YTDLP_API_URL)",
    )
    parser.add_argument(
        "--password",
        default=os.environ.get("YTDLP_API_PASSWORD"),
        help="REST API password (prefer env: YTDLP_API_PASSWORD)",
    )
    parser.add_argument(
        "--host",
        default=os.environ.get("YTDLP_WEBUI_HOST", "127.0.0.1"),
        help="address for the browser UI (default: %(default)s)",
    )
    parser.add_argument(
        "--port",
        type=int,
        default=int(os.environ.get("YTDLP_WEBUI_PORT", "8080")),
        help="port for the browser UI (default: %(default)s)",
    )
    parser.add_argument(
        "--timeout",
        type=float,
        default=10.0,
        help="REST API request timeout in seconds (default: %(default)s)",
    )
    args = parser.parse_args()

    if not args.api.startswith(("http://", "https://")):
        parser.error("--api must start with http:// or https://")

    if not args.password:
        if sys.stdin.isatty():
            args.password = getpass.getpass("REST API password: ")
        if not args.password:
            parser.error("set --password or YTDLP_API_PASSWORD")

    return args


def main() -> None:
    args = parse_args()
    server = AppServer(
        (args.host, args.port),
        Handler,
        api_url=args.api,
        password=args.password,
        timeout=args.timeout,
    )

    print(f"REST API: {args.api.rstrip('/')}")
    print(f"Web UI:   http://{args.host}:{args.port}")
    if args.host not in ("127.0.0.1", "localhost", "::1"):
        print(
            "warning: the browser UI has no login of its own. Bind to 127.0.0.1 "
            "unless you trust everyone who can reach this port.",
            file=sys.stderr,
        )

    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nStopping.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
