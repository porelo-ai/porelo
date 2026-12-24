"""Stand-in MCP servers for the acceptance scenarios: MCP over streamable HTTP on loopback.

One process serves every server <work>/servers/<name>.json describes, over HTTPS with <work>/server.pem and
<work>/server.key, at /<name>/mcp. The description is read at each request, so a scenario changes a server while it
runs:

  revision  "2025-11-25", with a session opened by initialize, or "2026-07-28", which has none
  key       whether a request must carry "Authorization: Bearer <the content of <work>/servers/<name>.key>"
  tools     what tools/list answers, each an object with name, description and inputSchema
  page      how many tools one answer of tools/list holds, 0 for all
  events    whether answers come as server-sent events, each message over several data lines

It listens on 127.0.0.1 at a port of its own choosing and writes that port to <work>/port once it listens. Every
request it receives, a refused one too, is a line of <work>/requests.jsonl: the server, the HTTP method, the target,
whether it carried the key, a wrong one or none, the status, and each message's method and tool. No key, no argument
and no session id is written.

Usage: python3 -I stub-mcp-server.py <work>
"""

import hmac
import http.server
import json
import os
import re
import secrets
import ssl
import sys
import threading

WORK = sys.argv[1]
SERVERS = os.path.join(WORK, "servers")
MODERN = "2026-07-28"
VERSION = "io.modelcontextprotocol/protocolVersion"
LOCK = threading.Lock()
# The events each session of a server was sent, for a stream resumed after one of them.
SESSIONS = {}


def described(target):
    """The server a target names, or None for any other address."""
    found = re.fullmatch(r"/([a-z0-9][a-z0-9-]{0,30})/mcp", target)
    path = os.path.join(SERVERS, found.group(1) + ".json") if found else None
    if path is None or not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as kept:
        return dict(json.load(kept), name=found.group(1))


def error(ident, code, message):
    return {"jsonrpc": "2.0", "id": ident, "error": {"code": code, "message": message}}


def result_of(server, method, params):
    """The result of a request, or None for a method the server does not have."""
    modern = server["revision"] == MODERN
    info = {"name": "stub-mcp-server", "version": "1"}
    if method == "initialize" and not modern:
        return {"protocolVersion": server["revision"], "capabilities": {"tools": {}}, "serverInfo": info}
    if method == "ping" and not modern:
        return {}
    if method == "server/discover" and modern:
        result = {"supportedVersions": [MODERN], "capabilities": {"tools": {}}}
    elif method == "tools/list":
        start = int(params.get("cursor", "0"))
        end = start + server["page"] if server["page"] else len(server["tools"])
        result = {"tools": server["tools"][start:end]}
        if end < len(server["tools"]):
            result["nextCursor"] = str(end)
    elif method == "tools/call" and params.get("name") in [tool["name"] for tool in server["tools"]]:
        result = {"content": [{"type": "text", "text": "stub-mcp-server ran " + params["name"]}]}
    else:
        return None
    if modern:
        result["resultType"] = "complete"
        result["_meta"] = {"io.modelcontextprotocol/serverInfo": info}
    return result


class Mcp(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        self.serve()

    def do_POST(self):
        self.serve()

    def do_DELETE(self):
        self.serve()

    def body(self):
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            read = bytearray()
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip(), 16)
                if size == 0:
                    self.rfile.readline()
                    return bytes(read)
                read += self.rfile.read(size)
                self.rfile.readline()
        return self.rfile.read(int(self.headers.get("Content-Length", "0")))

    def key(self, server):
        sent = self.headers.get("Authorization")
        if sent is None:
            return "none"
        path = os.path.join(SERVERS, server["name"] + ".key")
        if not os.path.exists(path):
            return "wrong"
        with open(path, encoding="ascii") as kept:
            expected = "Bearer " + kept.read().strip()
        return "right" if hmac.compare_digest(sent.encode("latin-1"), expected.encode("ascii")) else "wrong"

    def serve(self):
        body = self.body()
        server = described(self.path)
        key = "none" if server is None else self.key(server)
        batch, messages = False, []
        try:
            read = json.loads(body) if body else []
            batch = isinstance(read, list)
            messages = [each for each in (read if batch else [read]) if isinstance(each, dict)]
        except ValueError:
            pass
        status, headers, answers = self.answered(server, key, batch, messages)
        # Before the answer: a scenario that has its answer finds the request in the log.
        self.record(server, key, status, messages)
        self.reply(server, status, headers, answers, batch)

    def answered(self, server, key, batch, messages):
        """The status, the headers and the messages a request is answered with."""
        if server is None:
            return 404, {}, []
        if server["key"] and key != "right":
            return 401, {"WWW-Authenticate": "Bearer"}, []
        modern = server["revision"] == MODERN
        session = self.headers.get("Mcp-Session-Id")
        opening = [each.get("method") for each in messages] == ["initialize"]
        if modern and self.command != "POST":
            return 405, {"Allow": "POST"}, []
        if not modern and not opening:
            if session is None:
                return 400, {}, [error(None, -32600, "no session")]
            if (server["name"], session) not in SESSIONS:
                return 404, {}, [error(None, -32600, "unknown session")]
        if self.command == "DELETE":
            SESSIONS.pop((server["name"], session), None)
            return 200, {}, []
        if self.command == "GET":
            return 200, {}, None
        if not messages:
            return 400, {}, [error(None, -32700, "no message")]
        if modern and (batch or not self.says(messages[0])):
            return 400, {}, [error(messages[0].get("id"), -32020, "the headers say something else than the body")]
        headers = {}
        if opening and not modern:
            session = secrets.token_hex(16)
            SESSIONS[server["name"], session] = []
            headers["Mcp-Session-Id"] = session
        answers = []
        for each in messages:
            if "id" not in each or "method" not in each:
                continue
            result = result_of(server, each["method"], each.get("params") or {})
            answers.append(
                error(each["id"], -32602 if each["method"] == "tools/call" else -32601, "not here")
                if result is None
                else {"jsonrpc": "2.0", "id": each["id"], "result": result}
            )
        return (200 if answers else 202), headers, answers

    def says(self, message):
        """Whether a request of the newer revision says in its headers what its body says."""
        params = message.get("params") or {}
        named = params.get("name") if message.get("method") == "tools/call" else None
        version = (params.get("_meta") or {}).get(VERSION)
        return (
            self.headers.get("MCP-Protocol-Version") == MODERN
            and self.headers.get("Mcp-Method") == message.get("method")
            and self.headers.get("Mcp-Name") == named
            and (version == MODERN or "id" not in message)
        )

    def reply(self, server, status, headers, answers, batch):
        events = status == 200 and self.command != "DELETE" and (answers is None or server["events"])
        if events:
            kind, content = "text/event-stream", self.events(server, headers, answers)
        elif answers:
            kind, content = "application/json", json.dumps(answers if batch else answers[0]).encode()
        else:
            kind, content = None, b""
        self.send_response(status)
        for name, value in headers.items():
            self.send_header(name, value)
        if kind:
            self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        # In two writes, so a reader meets an event that is not whole yet.
        half = len(content) // 2 if events else 0
        self.wfile.write(content[:half])
        self.wfile.flush()
        self.wfile.write(content[half:])

    def events(self, server, headers, answers):
        """The answers as events, or for a GET those after the event it names, or a comment when there are none."""
        session = headers.get("Mcp-Session-Id") or self.headers.get("Mcp-Session-Id")
        with LOCK:
            kept = SESSIONS.get((server["name"], session), [])
            if answers is None:
                after = self.headers.get("Last-Event-ID")
                known = [ident for ident, _ in kept]
                sent = kept[known.index(after) + 1:] if after in known else []
            else:
                sent = [(secrets.token_hex(8), json.dumps(each, indent=1)) for each in answers]
                kept.extend(sent)
        written = [
            "id: %s\nevent: message\n%s\n\n"
            % (ident, "\n".join("data: " + line for line in text.split("\n")))
            for ident, text in sent
        ]
        return ("".join(written) or ": nothing\n\n").encode()

    def record(self, server, key, status, messages):
        said = []
        for each in messages:
            params = each.get("params")
            tool = params.get("name") if each.get("method") == "tools/call" and isinstance(params, dict) else None
            said.append({"method": each.get("method"), "tool": tool})
        line = {
            "server": None if server is None else server["name"],
            "http": self.command,
            "target": self.path,
            "key": key,
            "status": status,
            "messages": said,
        }
        with LOCK, open(os.path.join(WORK, "requests.jsonl"), "a", encoding="utf-8") as log:
            log.write(json.dumps(line) + "\n")

    def log_message(self, format, *args):
        # The request log says it all, and never a header.
        return


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Mcp)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(os.path.join(WORK, "server.pem"), os.path.join(WORK, "server.key"))
server.socket = context.wrap_socket(server.socket, server_side=True)
port = os.path.join(WORK, "port")
with open(port + ".new", "w", encoding="ascii") as written:
    written.write(str(server.server_address[1]))
# Whole when it appears: the glue reads it as soon as it exists.
os.replace(port + ".new", port)
server.serve_forever()
