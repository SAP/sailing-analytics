#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Serve the static studio locally, optionally relaying live public gallery GETs.

The relay is development-only: all selection, crops and PDF generation still run
in the browser. No catalog or photo library is written to disk.
"""
import argparse
import json
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


def allowed_url(url):
    parsed = urlsplit(url)
    host = parsed.hostname or ""
    return (parsed.scheme in ("http", "https") and not parsed.username and not parsed.password
            and parsed.port in (None, 80, 443)
            and (host == "sapsailing.com" or host.endswith((".sapsailing.com", ".amazonaws.com"))))


class PublicRedirects(HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        if not allowed_url(new_url):
            raise ValueError("Redirect outside the preview relay's supported hosts")
        return super().redirect_request(request, response, code, message, headers, new_url)


class Preview(SimpleHTTPRequestHandler):
    def do_GET(self):
        parsed = urlsplit(self.path)
        if parsed.path == "/calendar/dev-config.json":
            self.respond(200, "application/json", json.dumps({
                "relay": "/__calendar_fetch?url=" if self.server.relay else None}).encode())
        elif parsed.path == "/__calendar_fetch" and self.server.relay:
            host = self.headers.get("Host")
            origin = self.headers.get("Origin")
            url = parse_qs(parsed.query).get("url", [""])[0]
            if host not in (f"127.0.0.1:{self.server.server_port}", f"localhost:{self.server.server_port}"):
                self.respond(403, "text/plain", b"Local preview only")
            elif origin and origin != f"http://{host}":
                self.respond(403, "text/plain", b"Same-origin preview requests only")
            elif not allowed_url(url):
                self.respond(400, "text/plain", b"Expected a public sailing or S3 URL")
            else:
                try:
                    request = Request(url, headers={"User-Agent": "SAP-Sailing-Calendar-Local-Preview/1.0", "Accept-Encoding": "identity"})
                    with build_opener(PublicRedirects()).open(request, timeout=35) as response:
                        data = response.read(100 * 1024 * 1024 + 1)
                        if len(data) > 100 * 1024 * 1024:
                            raise ValueError("Response exceeds 100 MiB")
                        self.respond(200, response.headers.get("Content-Type", "application/octet-stream"), data)
                except (HTTPError, URLError, TimeoutError, ValueError, OSError) as error:
                    self.respond(502, "text/plain", str(error).encode())
        else:
            super().do_GET()

    def respond(self, code, content_type, data):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, format, *args):
        # Avoid logging long media URLs; errors remain visible in the browser.
        if args and str(args[1] if len(args) > 1 else "").startswith(("4", "5")):
            super().log_message(format, *args)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--direct", action="store_true", help="Use direct browser requests to verify CORS")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2] / "docs"
    server = ThreadingHTTPServer(("127.0.0.1", args.port), partial(Preview, directory=str(root)))
    server.relay = not args.direct
    print(f"Landing page: http://127.0.0.1:{server.server_port}/#calendar", flush=True)
    print(f"Calendar:     http://127.0.0.1:{server.server_port}/calendar/", flush=True)
    print("Live relay enabled; PDF generation is in-browser." if server.relay else "Direct requests; CORS must allow this localhost origin.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
