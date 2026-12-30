"""Serve only synthetic test data to the API 28 emulator via adb reverse."""
import json
import ssl
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

base = "https://127.0.0.1:18443"
assets = Path("app/src/androidTestPlus/assets")

class Media(BaseHTTPRequestHandler):
    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        path = self.path.split("?")[0]
        print(self.command, path, flush=True)
        if path in ("/audio.m4a", "/video.mp4"):
            audio = path.endswith(".m4a")
            data = (assets / ("tone.m4a" if audio else "offline.mp4")).read_bytes()
            mime = "audio/mp4" if audio else "video/mp4"
        else:
            meta = {"total": 0, "data": [], "chapters": [], "storyboards": []}
            if path in ["/api/v1/videos/" + name for name in ("audio-case", "video-case", "background-case", "deleted-case", "unreadable-case", "offline-case", "absent-case")]:
                meta = {
                    "name": "Test recording", "duration": 12, "nsfw": False, "isLive": False,
                    "views": 1, "likes": 0, "dislikes": 0, "privacy": {"id": 1},
                    "category": {"id": 15, "label": "Science & Technology"},
                    "licence": {"id": 7, "label": "Public Domain"},
                    "language": {"id": "en", "label": "English"},
                    "description": "Synthetic audio and video for the Android playback test.",
                    "publishedAt": "2025-01-01T00:00:00.000Z", "tags": [],
                    "account": {"name": "fixture", "host": "127.0.0.1", "displayName": "Test channel", "avatars": []},
                    "channel": {"name": "fixture", "displayName": "Test channel", "url": base + "/c/fixture", "avatars": []},
                    "files": [
                        {"fileUrl": base + "/audio.m4a", "resolution": {"id": 0, "label": "Audio"}, "torrentUrl": ""},
                        {"fileUrl": base + "/video.mp4", "resolution": {"id": 144, "label": "144p"}, "torrentUrl": "", "hasAudio": True}
                    ], "streamingPlaylists": []
                }
            data = json.dumps(meta).encode()
            mime = "application/json"
        self.send_response(200)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

server = ThreadingHTTPServer(("127.0.0.1", 18443), Media)
ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(sys.argv[1], sys.argv[2])
server.socket = ctx.wrap_socket(server.socket, server_side=True)
server.serve_forever()
