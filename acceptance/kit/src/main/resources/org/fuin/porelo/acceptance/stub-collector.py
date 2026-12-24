"""Stand-in telemetry collector for the acceptance scenarios: OTLP over HTTP with protobuf, on loopback.

It keeps every request's body, unpacked, as <work>/bodies/<number>, so a scenario can look for text that must never
arrive, and writes each span, each log line and each point of a sum of it to <work>/received.jsonl: what kind it is, the
service it came from, its name or text, the ids of its trace, its span and its parent, its attributes, and a point's
value. Of protobuf it knows only how fields are laid out and the numbers of the few it reads.

It listens on 127.0.0.1 at the port given, 0 for one of its own choosing, and writes it to <work>/port.

Usage: python3 -I stub-collector.py <work> <port>
"""

import gzip
import http.server
import json
import os
import sys
import threading

WORK = sys.argv[1]
LOCK = threading.Lock()
COUNT = [0]


def number(data, at):
    value = shift = 0
    while True:
        byte = data[at]
        at += 1
        value |= (byte & 0x7F) << shift
        shift += 7
        if byte < 0x80:
            return value, at


def fields(data):
    """Each field of a message: its number and its value, bytes for one with a length."""
    at = 0
    while at < len(data):
        key, at = number(data, at)
        kind = key & 7
        if kind == 0:
            value, at = number(data, at)
        else:
            if kind == 2:
                size, at = number(data, at)
            else:
                size = {1: 8, 5: 4}[kind]
            value = data[at : at + size]
            if len(value) != size:
                raise ValueError("a field is cut off")
            at += size
        yield key >> 3, value


def every(data, wanted):
    return [value for field, value in fields(data) if field == wanted]


def first(data, wanted):
    return next(iter(every(data, wanted)), b"")


def service(resource):
    for attribute in every(resource, 1):
        if first(attribute, 1) == b"service.name":
            return first(first(attribute, 2), 1).decode()
    return ""


def attributes(data, field):
    """The attributes of a span or a log line that are a text or a whole number, each as a text."""
    found = {}
    for attribute in every(data, field):
        for kind, value in fields(first(attribute, 2)):
            if kind == 1:
                found[first(attribute, 1).decode()] = value.decode()
            elif kind == 3:
                found[first(attribute, 1).decode()] = str(value - (1 << 64) if value >> 63 else value)
    return found


def points(metric):
    """The points of a metric that is a sum of whole numbers, each with its value."""
    for sum in every(metric, 7):
        for point in every(sum, 1):
            for value in every(point, 6):
                yield attributes(point, 7), str(int.from_bytes(value, "little", signed=True))


def read(path, body):
    """The spans, log lines or points of one request."""
    for group in every(body, 1):
        source = service(first(group, 1))
        for scope in every(group, 2):
            for item in every(scope, 2):
                if path == "/v1/metrics":
                    for given, value in points(item):
                        yield {
                            "kind": "point",
                            "service": source,
                            "said": first(item, 1).decode(),
                            "trace": "",
                            "span": "",
                            "parent": "",
                            "attributes": given,
                            "value": value,
                        }
                    continue
                if path == "/v1/traces":
                    ids = first(item, 1), first(item, 2), first(item, 4)
                    kind, said, given = "span", first(item, 5), attributes(item, 9)
                else:
                    ids = first(item, 9), first(item, 10), b""
                    kind, said, given = "line", first(first(item, 5), 1), attributes(item, 6)
                yield {
                    "kind": kind,
                    "service": source,
                    "said": said.decode(),
                    "trace": ids[0].hex(),
                    "span": ids[1].hex(),
                    "parent": ids[2].hex(),
                    "attributes": given,
                    "value": "",
                }


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def body(self):
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers.get("Content-Length", 0)))
        parts = []
        while True:
            size = int(self.rfile.readline().split(b";")[0], 16)
            parts.append(self.rfile.read(size))
            self.rfile.readline()
            if size == 0:
                return b"".join(parts)

    def do_POST(self):
        body = self.body()
        if self.headers.get("Content-Encoding") == "gzip":
            body = gzip.decompress(body)
        found = list(read(self.path, body)) if self.path in ("/v1/traces", "/v1/logs", "/v1/metrics") else []
        with LOCK:
            COUNT[0] += 1
            with open(os.path.join(WORK, "bodies", str(COUNT[0])), "wb") as kept:
                kept.write(body)
            with open(os.path.join(WORK, "received.jsonl"), "a", encoding="utf-8") as received:
                for each in found:
                    received.write(json.dumps(each) + "\n")
        self.send_response(200)
        self.send_header("Content-Type", "application/x-protobuf")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *arguments):
        pass


os.makedirs(os.path.join(WORK, "bodies"), exist_ok=True)
# Started again, it keeps what it received before.
COUNT[0] = len(os.listdir(os.path.join(WORK, "bodies")))
server = http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[2])), Handler)
with open(os.path.join(WORK, "port.new"), "w", encoding="ascii") as port:
    port.write(str(server.server_address[1]) + "\n")
os.rename(os.path.join(WORK, "port.new"), os.path.join(WORK, "port"))
server.serve_forever()
