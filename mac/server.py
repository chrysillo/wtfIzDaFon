"""HTTP server: static UI from ./web plus a small JSON API."""
import json
import mimetypes
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

WEB_DIR = Path(__file__).resolve().parent / "web"


def make_server(phones, port):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def _send(self, code, body, ctype):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _json(self, obj, code=200):
            self._send(code, json.dumps(obj).encode(), "application/json")

        def _body(self):
            n = int(self.headers.get("Content-Length") or 0)
            try:
                return json.loads(self.rfile.read(n) or b"{}")
            except ValueError:
                return {}

        def do_GET(self):
            if self.path == "/api/phones":
                return self._json(phones.list())
            rel = "index.html" if self.path == "/" else self.path.lstrip("/")
            f = (WEB_DIR / rel).resolve()
            if WEB_DIR not in f.parents or not f.is_file():
                return self._json({"error": "not found"}, 404)
            ctype = mimetypes.guess_type(f.name)[0] or "application/octet-stream"
            self._send(200, f.read_bytes(), ctype + ("; charset=utf-8" if ctype.startswith("text/") else ""))

        def do_POST(self):
            d = self._body()
            try:
                if self.path == "/api/add":
                    phones.add(str(d.get("name") or ""), str(d.get("host") or ""))
                    return self._json({"ok": True})
                if self.path == "/api/remove":
                    phones.remove(d.get("name"))
                    return self._json({"ok": True})
            except ValueError as e:
                return self._json({"ok": False, "reply": str(e)}, 400)
            self._json({"error": "not found"}, 404)

    return ThreadingHTTPServer(("127.0.0.1", port), Handler)
