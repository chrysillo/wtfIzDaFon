#!/usr/bin/env python3
"""RingMe controller for macOS: finds RingMe phones on the LAN and rings them.

Standard library only. Discovery uses the macOS built-in `dns-sd` tool.
Run:  python3 mac/ringme.py [--port 8080] [--no-browser]
"""
import argparse
import json
import re
import subprocess
import threading
import time
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SERVICE_TYPE = "_ringme._tcp"
PHONE_PORT = 8765
CONFIG = Path.home() / ".ringme.json"

lock = threading.Lock()
discovered = {}  # name -> {"host": ip, "port": int, "seen": ts}


# ---------- discovery ----------

def _run_until(cmd, pattern, timeout=5):
    """Run a dns-sd command and return the first regex match from its output."""
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    timer = threading.Timer(timeout, p.kill)
    timer.start()
    try:
        for line in p.stdout:
            m = re.search(pattern, line)
            if m:
                return m
    finally:
        timer.cancel()
        p.kill()
    return None


def _resolve(name):
    m = _run_until(["dns-sd", "-L", name, SERVICE_TYPE, "local"],
                   r"can be reached at (\S+?)\.?:(\d+)")
    if not m:
        return
    hostname, port = m.group(1), int(m.group(2))
    a = _run_until(["dns-sd", "-G", "v4", hostname],
                   r"\s(\d+\.\d+\.\d+\.\d+)\s")
    if not a:
        return
    with lock:
        discovered[name] = {"host": a.group(1), "port": port, "seen": time.time()}


def browse_forever():
    while True:
        try:
            p = subprocess.Popen(["dns-sd", "-B", SERVICE_TYPE, "local"],
                                 stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
            for line in p.stdout:
                # e.g. "16:01:02.123  Add  3  4 local.  _ringme._tcp.  Google Pixel 7"
                m = re.match(r"\S+\s+(Add|Rmv)\s+\d+\s+\d+\s+\S+\s+_ringme\._tcp\.\s+(.+)$", line.rstrip())
                if not m:
                    continue
                action, name = m.group(1), m.group(2)
                if action == "Add":
                    threading.Thread(target=_resolve, args=(name,), daemon=True).start()
                else:
                    with lock:
                        discovered.pop(name, None)
        except FileNotFoundError:
            print("dns-sd not found; automatic discovery disabled (add phones by IP).")
            return
        time.sleep(2)


# ---------- manual phones ----------

def load_manual():
    try:
        return json.loads(CONFIG.read_text())
    except Exception:
        return {}


def save_manual(d):
    CONFIG.write_text(json.dumps(d, indent=2))


# ---------- phone calls ----------

def call_phone(host, port, path, timeout=3):
    try:
        with urllib.request.urlopen(f"http://{host}:{port}/{path}", timeout=timeout) as r:
            return True, r.read().decode(errors="replace")
    except Exception as e:
        return False, str(e)


def phone_list():
    with lock:
        phones = {n: dict(v, source="auto") for n, v in discovered.items()}
    for name, host in load_manual().items():
        phones.setdefault(name, {"host": host, "port": PHONE_PORT, "source": "manual"})
    return [dict(name=n, **v) for n, v in sorted(phones.items())]


# ---------- web ----------

PAGE = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>RingMe</title>
<style>
 :root{color-scheme:light dark;font-family:-apple-system,system-ui,sans-serif}
 body{max-width:640px;margin:40px auto;padding:0 16px}
 h1{font-size:22px} .phone{display:flex;align-items:center;gap:10px;padding:12px;border:1px solid #8884;border-radius:10px;margin:8px 0}
 .dot{width:10px;height:10px;border-radius:50%;background:#999}.on{background:#2a2}.off{background:#c33}
 .name{flex:1}.name small{display:block;opacity:.6}
 button{font-size:15px;padding:8px 14px;border-radius:8px;border:1px solid #8886;cursor:pointer}
 .ring{background:#e33;color:#fff;border:none} #msg{min-height:1.4em;opacity:.8}
 form{display:flex;gap:6px;margin-top:24px} input{padding:8px;border-radius:8px;border:1px solid #8886;flex:1}
</style></head><body>
<h1>RingMe</h1><div id="msg"></div><div id="list">Searching…</div>
<form id="add"><input id="n" placeholder="Name"><input id="ip" placeholder="IP address" required><button>Add</button></form>
<script>
const $=s=>document.querySelector(s);
async function api(p,o){const r=await fetch(p,o);return r.json()}
async function refresh(){
  const phones=await api('/api/phones');
  const l=$('#list');
  if(!phones.length){l.textContent='No phones found yet. Open RingMe on a phone on this Wi-Fi, or add one by IP.';return}
  l.innerHTML='';
  for(const p of phones){
    const d=document.createElement('div');d.className='phone';
    d.innerHTML=`<span class="dot"></span><span class="name"></span>
      <button class="ring">Ring</button><button>Stop</button>${p.source==='manual'?'<button>✕</button>':''}`;
    d.querySelector('.name').innerHTML=`${esc(p.name)}<small>${esc(p.host)} · ${p.source}</small>`;
    const [r,s,x]=d.querySelectorAll('button');
    r.onclick=()=>act(p,'ring');s.onclick=()=>act(p,'stop');
    if(x)x.onclick=async()=>{await api('/api/remove',{method:'POST',body:JSON.stringify({name:p.name})});refresh()};
    l.appendChild(d);
    api('/api/send',{method:'POST',body:JSON.stringify({host:p.host,port:p.port,action:'status'})})
      .then(j=>d.querySelector('.dot').classList.add(j.ok?'on':'off'));
  }
}
async function act(p,a){$('#msg').textContent=`${a} ${p.name}…`;
  const j=await api('/api/send',{method:'POST',body:JSON.stringify({host:p.host,port:p.port,action:a})});
  $('#msg').textContent=`${p.name}: ${j.ok?j.reply:'failed – '+j.reply}`}
function esc(s){return String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
$('#add').onsubmit=async e=>{e.preventDefault();
  await api('/api/add',{method:'POST',body:JSON.stringify({name:$('#n').value||$('#ip').value,host:$('#ip').value})});
  $('#n').value=$('#ip').value='';refresh()};
refresh();setInterval(refresh,5000);
</script></body></html>"""


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _json(self, obj, code=200):
        b = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        try:
            return json.loads(self.rfile.read(n) or b"{}")
        except ValueError:
            return {}

    def do_GET(self):
        if self.path == "/":
            b = PAGE.encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)
        elif self.path == "/api/phones":
            self._json(phone_list())
        else:
            self._json({"error": "not found"}, 404)

    def do_POST(self):
        d = self._body()
        if self.path == "/api/send":
            action = d.get("action")
            if action not in ("ring", "stop", "status"):
                return self._json({"ok": False, "reply": "bad action"}, 400)
            known = {(p["host"], int(p["port"])) for p in phone_list()}
            host, port = d.get("host", ""), int(d.get("port") or PHONE_PORT)
            if (host, port) not in known:
                return self._json({"ok": False, "reply": "unknown phone"}, 400)
            ok, reply = call_phone(host, port, action)
            self._json({"ok": ok, "reply": reply})
        elif self.path == "/api/add":
            host = str(d.get("host", "")).strip()
            if not re.fullmatch(r"[\w.\-]+", host):
                return self._json({"ok": False}, 400)
            m = load_manual()
            m[str(d.get("name") or host).strip()] = host
            save_manual(m)
            self._json({"ok": True})
        elif self.path == "/api/remove":
            m = load_manual()
            m.pop(d.get("name"), None)
            save_manual(m)
            self._json({"ok": True})
        else:
            self._json({"error": "not found"}, 404)


def main():
    ap = argparse.ArgumentParser(description="Ring RingMe phones from your Mac")
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--no-browser", action="store_true")
    a = ap.parse_args()
    threading.Thread(target=browse_forever, daemon=True).start()
    srv = ThreadingHTTPServer(("127.0.0.1", a.port), Handler)
    url = f"http://localhost:{a.port}"
    print(f"RingMe controller on {url}  (Ctrl+C to quit)")
    if not a.no_browser:
        threading.Timer(0.5, webbrowser.open, args=(url,)).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
