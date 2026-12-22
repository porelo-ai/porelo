# ask_daemon <seconds> <Contract>/<Method> [<request> [<curl option>...]]: asks the daemon once and prints its answer
# as one line, an error's document included. The request is JSON, @<file>, or @- for standard input; without one it is
# empty.
ask_daemon() {
    local seconds=$1 call=$2 request='{}'
    shift 2
    if [ $# -gt 0 ]; then
        request=$1
        shift
    fi
    curl -sS --max-time "$seconds" --unix-socket "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo/porelod.sock" \
        -H 'Content-Type: application/json' --data-binary "$request" -w '\n' "$@" "http://localhost/$call"
}
# daemon_python: prints what a Python script begins with to ask the daemon, or a task's socket given as at=<path>.
daemon_python() {
    cat <<'DAEMON_PYTHON'
import http.client, json, os, socket


class DaemonSocket(http.client.HTTPConnection):
    def __init__(self, at=None):
        super().__init__("localhost")
        runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
        self.at = at or os.path.join(runtime, "porelo/porelod.sock")

    def connect(self):
        self.sock = socket.socket(socket.AF_UNIX)
        self.sock.connect(self.at)


def daemon_ask(call, parameters, at=None):
    """The one answer to a call, or the error's document, which alone has a member error."""
    connection = DaemonSocket(at)
    try:
        connection.request("POST", "/" + call, json.dumps(parameters), {"Content-Type": "application/json"})
        return json.loads(connection.getresponse().read())
    finally:
        connection.close()


def daemon_stream(call, parameters):
    """Each event of a call as its name, more, last or error, and its document."""
    connection = DaemonSocket()
    try:
        connection.request("POST", "/" + call, json.dumps(parameters),
                           {"Content-Type": "application/json", "Accept": "text/event-stream"})
        answer = connection.getresponse()
        if answer.status != 200:
            # An error before the first event is a plain answer.
            yield "error", json.loads(answer.read())
            return
        event = None
        for line in iter(answer.readline, b""):
            name, _, value = line.decode().rstrip("\r\n").partition(": ")
            if name == "event":
                event = value
            elif name == "data":
                yield event, json.loads(value)
                if event != "more":
                    return
        raise ConnectionError("the stream of " + call + " broke off without its last answer")
    finally:
        connection.close()


def daemon_paths(at=None):
    """The paths of the calls the socket serves, as GET /openapi names them."""
    connection = DaemonSocket(at)
    try:
        connection.request("GET", "/openapi")
        return json.loads(connection.getresponse().read())["paths"]
    finally:
        connection.close()


DAEMON_PYTHON
}
