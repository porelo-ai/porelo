"""A forge's authorization server for the acceptance scenarios: the OAuth device grant (RFC 8628) on loopback.

POST /device answers a device code and a user code at once. POST /token answers a device code with the token in
<work>/token and the refresh token in <work>/refresh when <work>/mode holds "grant", with access_denied when it holds
"deny", and renews a refresh token with the same token and a rotated refresh token in the same way. It listens on
127.0.0.1 at a port of its own choosing and writes that port to <work>/port once it listens. It logs each request's
method, path and status, never a header or a body.

Usage: python3 -I stub-auth-server.py <work>
"""

import http.server
import json
import os
import sys
import urllib.parse

WORK = sys.argv[1]


def kept(name):
    with open(os.path.join(WORK, name), encoding="utf-8") as one:
        return one.read().strip()


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        sys.stderr.write("%s %s %s\n" % (self.command, self.path, args[1] if len(args) > 1 else ""))

    def answer(self, status, body):
        data = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        form = urllib.parse.parse_qs(self.rfile.read(int(self.headers.get("Content-Length", "0"))).decode("utf-8"))
        if self.path == "/device":
            self.answer(200, {
                "device_code": "stub-device-code",
                "user_code": "STUB-1234",
                "verification_uri": "https://forge.invalid/login/device",
                "expires_in": 120,
                "interval": 1,
            })
        elif self.path == "/token":
            if kept("mode") != "grant":
                self.answer(400, {"error": "access_denied"})
            elif form.get("grant_type", [""])[0] == "refresh_token":
                self.answer(200, {"access_token": kept("token"), "refresh_token": kept("refresh") + "-next", "expires_in": 3600})
            else:
                self.answer(200, {"access_token": kept("token"), "refresh_token": kept("refresh"), "expires_in": 3600})
        else:
            self.answer(404, {"error": "not_found"})


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
with open(os.path.join(WORK, "port.tmp"), "w", encoding="ascii") as one:
    one.write(str(server.server_address[1]))
os.rename(os.path.join(WORK, "port.tmp"), os.path.join(WORK, "port"))
server.serve_forever()
