"""Finds RingMe phones on the LAN using the macOS built-in `dns-sd` tool."""
import re
import subprocess
import threading
import time

SERVICE_TYPE = "_ringme._tcp"
_RENAME_SUFFIX = re.compile(r" \(\d+\)$")  # added by mDNS when a stale record still holds the name
_BROWSE_LINE = re.compile(r"\S+\s+(Add|Rmv)\s+\d+\s+\d+\s+\S+\s+_ringme\._tcp\.\s+(.+)$")


class Discovery:
    def __init__(self):
        self._lock = threading.Lock()
        self._phones = {}  # name -> {"host", "port"}

    def snapshot(self):
        """Phones keyed by display name, one entry per IP address.

        A restarted phone can show up both under its old record and as
        "Name (2)"; both resolve to the same address, so they are merged.
        """
        with self._lock:
            items = list(self._phones.items())
        by_host = {}
        for name, v in items:
            by_host.setdefault(v["host"], (_RENAME_SUFFIX.sub("", name), v))
        return {name: dict(v) for name, v in by_host.values()}

    def start(self):
        threading.Thread(target=self._browse_forever, daemon=True).start()

    def _browse_forever(self):
        while True:
            try:
                p = subprocess.Popen(["dns-sd", "-B", SERVICE_TYPE, "local"],
                                     stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
            except FileNotFoundError:
                print("dns-sd not found; automatic discovery disabled (add phones by IP).")
                return
            for line in p.stdout:
                m = _BROWSE_LINE.match(line.rstrip())
                if not m:
                    continue
                action, name = m.groups()
                if action == "Add":
                    threading.Thread(target=self._resolve, args=(name,), daemon=True).start()
                else:
                    with self._lock:
                        self._phones.pop(name, None)
            time.sleep(2)

    def _resolve(self, name):
        m = _first_match(["dns-sd", "-L", name, SERVICE_TYPE, "local"],
                         r"can be reached at (\S+?)\.?:(\d+)")
        if not m:
            return
        hostname, port = m.group(1), int(m.group(2))
        a = _first_match(["dns-sd", "-G", "v4", hostname], r"\s(\d+\.\d+\.\d+\.\d+)\s")
        if a:
            with self._lock:
                self._phones[name] = {"host": a.group(1), "port": port}


def _first_match(cmd, pattern, timeout=5):
    """Run a long-lived dns-sd command and return the first regex match in its output."""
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
