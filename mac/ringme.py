#!/usr/bin/env python3
"""RingMe controller for macOS: finds RingMe phones on the LAN and rings them.

Standard library only.  Run:  python3 mac/ringme.py [--port 8080] [--no-browser]
"""
import argparse
import threading
import webbrowser

from discovery import Discovery
from phones import Phones
from server import make_server


def main():
    ap = argparse.ArgumentParser(description="Ring RingMe phones from your Mac")
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--no-browser", action="store_true")
    args = ap.parse_args()

    discovery = Discovery()
    discovery.start()
    srv = make_server(Phones(discovery), args.port)

    url = f"http://localhost:{args.port}"
    print(f"RingMe controller on {url}  (Ctrl+C to quit)")
    if not args.no_browser:
        threading.Timer(0.5, webbrowser.open, args=(url,)).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
