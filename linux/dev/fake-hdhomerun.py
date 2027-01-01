#!/usr/bin/env python3
"""A pretend HDHomeRun for testing Live TV without a tuner. Standard library only.

  python3 linux/dev/fake-hdhomerun.py [video.ts]     # http://127.0.0.1:8099, discovery on UDP 65001

Add 127.0.0.1:8099 in Set up TV tuners (or let discovery find it). A scan takes about 8 seconds and
then adds channels. Like the real thing, "Found" is only reported while a scan is running.
Every channel plays video.ts, if given.
"""
import json, socket, struct, sys, threading, time, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PORT = 8099
BASE = f"http://127.0.0.1:{PORT}"
VIDEO = sys.argv[1] if len(sys.argv) > 1 else None
SCAN_SECONDS = 8
CHANNELS = [("2.1", "WCBS-HD"), ("4.1", "WNBC-HD"), ("7.1", "WABC-HD"), ("13.1", "WNET-HD"), ("13.2", "Kids")]
scan_started = None
scanned = False


def scanning():
    global scan_started, scanned
    if scan_started and time.time() - scan_started > SCAN_SECONDS:
        scan_started, scanned = None, True
    return scan_started is not None


class Tuner(BaseHTTPRequestHandler):
    def send(self, body, kind="application/json"):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = urlparse(self.path).path
        busy = scanning()
        if path == "/discover.json":
            out = {"FriendlyName": "HDHomeRun FLEX DUO", "ModelNumber": "HDFX-2US", "DeviceID": "10A0B0C0",
                   "BaseURL": BASE, "LineupURL": f"{BASE}/lineup.json", "TunerCount": 2}
        elif path == "/lineup_status.json":
            if busy:
                f = (time.time() - scan_started) / SCAN_SECONDS
                out = {"ScanInProgress": 1, "Progress": int(f * 100), "Found": int(f * len(CHANNELS))}
            else:
                out = {"ScanInProgress": 0, "ScanPossible": 1, "Source": "Antenna", "SourceList": ["Antenna", "Cable"]}
        elif path == "/lineup.json":
            out = [{"GuideNumber": n, "GuideName": name, "URL": f"{BASE}/auto/v{n}"} for n, name in CHANNELS] if scanned else []
            if scanned:
                out.append({"GuideNumber": "99.1", "GuideName": "Locked", "DRM": 1, "URL": f"{BASE}/auto/v99.1"})
        elif path.startswith("/auto/v") and VIDEO:
            with open(VIDEO, "rb") as f:
                return self.send(f.read(), "video/mpeg")
        else:
            return self.send_error(404)
        self.send(json.dumps(out).encode())

    def do_POST(self):
        global scan_started
        url = urlparse(self.path)
        q = parse_qs(url.query)
        if url.path == "/lineup.post" and q.get("scan") == ["start"] and q.get("source", [""])[0] in ("Antenna", "Cable"):
            scan_started = time.time()
            return self.send(b"")
        self.send_error(404)


def discovery():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("0.0.0.0", 65001))
    while True:
        data, who = s.recvfrom(1500)
        # A discovery request with a good checksum, or nothing: the real tuner ignores bad ones.
        if len(data) < 8 or data[:2] != b"\0\2" or struct.unpack("<I", data[-4:])[0] != zlib.crc32(data[:-4]):
            continue
        body = b"\x01\x04\0\0\0\x01" + b"\x02\x04\x10\xA0\xB0\xC0" + b"\x2A" + bytes([len(BASE)]) + BASE.encode()
        reply = b"\0\3" + struct.pack(">H", len(body)) + body
        s.sendto(reply + struct.pack("<I", zlib.crc32(reply)), who)


if __name__ == "__main__":
    threading.Thread(target=discovery, daemon=True).start()
    print(f"Fake HDHomeRun on {BASE}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), Tuner).serve_forever()
