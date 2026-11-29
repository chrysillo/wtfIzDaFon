"""Phone registry: discovered phones plus ones added by hand."""
import json
import re
from pathlib import Path

PHONE_PORT = 8765
_HOST = re.compile(r"[\w.\-]+")


class Phones:
    def __init__(self, discovery, config=Path.home() / ".ringme.json"):
        self._discovery = discovery
        self._config = config

    def _manual(self):
        try:
            return json.loads(self._config.read_text())
        except (OSError, ValueError):
            return {}

    def _save(self, d):
        self._config.write_text(json.dumps(d, indent=2))

    def list(self):
        phones = {n: dict(v, source="auto") for n, v in self._discovery.snapshot().items()}
        known_hosts = {v["host"] for v in phones.values()}
        for name, host in self._manual().items():
            if host in known_hosts:
                continue
            phones.setdefault(name, {"host": host, "port": PHONE_PORT, "source": "manual"})
        return [dict(name=n, **v) for n, v in sorted(phones.items(), key=lambda kv: kv[0].lower())]

    def add(self, name, host):
        host = host.strip()
        if not _HOST.fullmatch(host):
            raise ValueError("Enter a valid IP address or hostname")
        m = self._manual()
        m[(name or host).strip()] = host
        self._save(m)

    def remove(self, name):
        m = self._manual()
        m.pop(name, None)
        self._save(m)
