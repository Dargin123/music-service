"""Loopback preview for the same client bundled in the Android APK."""
import argparse
import http.client
import mimetypes
import re
import shutil
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent
PREFIX = "/hsmobile/"
ASSETS = {name: ROOT / "web" / name for name in ("index.html", "app.css", "app.js", "logo.svg", "cover.svg")}
ASSETS["listening-signals.js"] = ROOT.parent / "core" / "static" / "listening-signals.js"
ENDPOINTS = {
    "GET": re.compile(
        r"/(?:api/v1/(?:health|auth/csrf|profile|tracks(?:/\d+/stream)?|recommendations/wave|"
        r"albums/\d+/tracks|playlists(?:/\d+)?)|collection/(?:liked|history)|tracks/\d+/cover|playlists/\d+/cover)/"
    ),
    "POST": re.compile(
        r"/(?:api/v1/(?:auth/(?:login|logout|register)|playback/resolve|recommendations/listen|"
        r"playlists(?:/\d+/tracks)?)|tracks/\d+/(?:like|played))/"
    ),
}
REQUEST_HEADERS = ("Content-Type", "Cookie", "Range", "If-Range", "X-CSRFToken", "X-Requested-With")
RESPONSE_HEADERS = {"cache-control", "content-length", "content-range", "content-type",
                    "accept-ranges", "etag", "expires", "set-cookie", "vary"}
CSP = "default-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"


class Preview(BaseHTTPRequestHandler):
    def do_GET(self):
        self.serve()

    def do_HEAD(self):
        self.serve()

    def do_POST(self):
        self.serve()

    def serve(self):
        origin = f"http://127.0.0.1:{self.server.server_port}"
        if self.headers.get("Host") != urlsplit(origin).netloc or self.headers.get("Sec-Fetch-Site") == "cross-site":
            return self.send_error(403)
        if not self.path.startswith("/") or self.path.startswith("//"):
            return self.send_error(400)
        target = urlsplit(self.path)
        if target.path.startswith(PREFIX) and self.command in ("GET", "HEAD"):
            name = target.path.removeprefix(PREFIX) or "index.html"
            asset = ASSETS.get(name)
            if asset is None:
                return self.send_error(404)
            mime = mimetypes.guess_type(asset)[0]
            content = asset.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", mime + ("; charset=utf-8" if name.endswith((".js", ".css", ".html")) else ""))
            self.send_header("Content-Length", str(len(content)))
            self.send_header("Content-Security-Policy", CSP)
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(content)
            return
        method = "GET" if self.command == "HEAD" else self.command
        if not ENDPOINTS[method].fullmatch(target.path):
            return self.send_error(404)
        headers = {name: self.headers[name] for name in REQUEST_HEADERS if name in self.headers}
        body = None
        if method == "POST":
            if self.headers.get("Origin") != origin:
                return self.send_error(403)
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 <= size <= 65536:
                    return self.send_error(413)
            except ValueError:
                return self.send_error(400)
            body = self.rfile.read(size)
            headers["Origin"] = self.server.upstream_origin
            headers["Referer"] = self.server.upstream_origin + "/"
        self.forward(headers, body)

    def forward(self, headers, body):
        upstream = urlsplit(self.server.upstream_origin)
        connection_type = http.client.HTTPSConnection if upstream.scheme == "https" else http.client.HTTPConnection
        connection = connection_type(upstream.netloc, timeout=12)
        try:
            try:
                connection.request(self.command, self.path, body=body, headers=headers)
                response = connection.getresponse()
            except (OSError, http.client.HTTPException):
                return self.send_error(502, "HeavySwagMusic is unavailable")
            if 300 <= response.status < 400 and response.status != 304:
                self.send_error(401, "Sign in again")
                return
            self.send_response(response.status)
            for name, value in response.getheaders():
                if name.lower() not in RESPONSE_HEADERS:
                    continue
                if name.lower() == "set-cookie":
                    # This preview stores the upstream session in its local browser origin.
                    fields = value.split(";")
                    value = ";".join([fields[0], *(field for field in fields[1:]
                                     if field.strip().lower() != "secure" and not field.strip().lower().startswith("domain="))])
                self.send_header(name, value)
            self.send_header("Content-Security-Policy", "default-src 'none'; sandbox")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            if self.command != "HEAD":
                try:
                    shutil.copyfileobj(response, self.wfile, 64 * 1024)
                except (OSError, http.client.HTTPException):
                    pass
        finally:
            connection.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--no-browser", action="store_true")
    parser.add_argument("--local-django-port", type=int, default=8000, help="Port of the local Django instance")
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", args.port), Preview) as server:
        server.upstream_origin = f"http://127.0.0.1:{args.local_django_port}"
        url = f"http://127.0.0.1:{server.server_port}{PREFIX}"
        print(f"HeavySwagMusic  {url}", flush=True)
        if not args.no_browser:
            webbrowser.open(url)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
