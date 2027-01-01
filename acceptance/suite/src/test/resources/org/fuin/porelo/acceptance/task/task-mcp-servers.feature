# Reads porelo's printed form: the status page's mcp tools line; every other fact is read from the task's journal.
@slow @long
Feature: A task reaches an MCP server outside of Porelo through the gateway alone, which reads what passes

    A project names the server under mcp_servers. The gateway puts the server's key on each request, keeps each list
    of tools and each call in the task's journal, and refuses what leads past the server's address or was not granted.
    The stub agent's own settings file names the servers, as every agent's does, and each request here is made from it.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a daemon of this scenario's own
        # Each request is made in the task by curl, from nothing but the agent's own settings file:
        # <task> <revision> <server> <method> <params> [<path> | twice | open | in=<session> | named=<tool in Mcp-Name>]
        And a script runs:
            """
            cat > "$HOME/acceptance-mcp-ask.py" <<'PY'
            import json, subprocess, sys
            task, revision, name, method = sys.argv[1:5]
            asked = json.loads(sys.argv[5])
            inside = ["podman", "exec", "--user", "agent", "-i", task]
            read = subprocess.run(inside + ["cat", "/home/agent/.porelo-stub/mcp.json"], capture_output=True, check=True)
            entry = json.loads(read.stdout)["mcpServers"][name]
            how = sys.argv[6] if len(sys.argv) > 6 else ""
            twice = ('"params": ', '"params": {}, "params": ') if how == "twice" else ("", "")
            def post(message, more, path="/"):
                headers = dict(entry["headers"], **more)
                headers.update({"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
                                "MCP-Protocol-Version": revision})
                lines = ["url = " + json.dumps(entry["url"].rstrip("/") + path), "data = " + json.dumps(json.dumps(message).replace(*twice))]
                lines += ["header = " + json.dumps(k + ": " + v) for k, v in headers.items()]
                said = subprocess.run(inside + ["curl", "-s", "-i", "--path-as-is", "--max-time", "30", "-K", "-"],
                                      input="\n".join(lines).encode(), capture_output=True).stdout.decode()
                head, _, body = said.replace("\r\n", "\n").partition("\n\n")
                first, *rest = head.split("\n")
                return first.split(" ")[1], dict(each.split(": ", 1) for each in rest if ": " in each), body
            if how.startswith("in="):
                more = {"Mcp-Session-Id": how[3:]}
            elif revision == "2025-11-25":
                _, headers, _ = post({"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {
                    "protocolVersion": revision, "capabilities": {}, "clientInfo": {"name": "a", "version": "1"}}}, {})
                more = {k: v for k, v in headers.items() if k.lower() == "mcp-session-id"}
            else:
                more = {"Mcp-Method": method}
                if "name" in asked:
                    more["Mcp-Name"] = how[6:] if how.startswith("named=") else asked["name"]
                asked["_meta"] = {"io.modelcontextprotocol/protocolVersion": revision,
                                  "io.modelcontextprotocol/clientInfo": {"name": "a", "version": "1"},
                                  "io.modelcontextprotocol/clientCapabilities": {}}
            if how == "open":
                sys.exit(print(*more.values()))
            status, _, body = post({"jsonrpc": "2.0", "id": 1, "method": method, "params": asked}, more, how if how.startswith("/") else "/")
            print(name, status, " ".join(body.split("\n")))
            PY
            """

    Scenario Outline: two servers at one address are told apart by their tokens, and a changed tool is named, in revision <revision>
        Given a stand-in MCP server "search" of revision "<revision>" with the tools "read_a, read_b"
        And a stand-in MCP server "docs" of revision "<revision>" without a key and with the tools "look_up"
        And a script runs:
            """
            stub="$HOME/porelo-stub-mcp-server/servers"
            at="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            mkdir -p "$at"
            printf '%s\n' 'name: acceptance-search' 'kind: mcp' "upstream: $(cat "$stub/search.url")" \
                'auth_header: Authorization' 'auth_prefix: "Bearer "' > "$at/acceptance-search.yaml"
            printf '%s\n' 'name: acceptance-docs' 'kind: mcp' "upstream: $(cat "$stub/docs.url")" > "$at/acceptance-docs.yaml"
            porelo vault put search < "$stub/search.key"
            """
        And a project called "served" of class "guarded" whose project file also says:
            """
            mcp_servers:
              search: acceptance-search
              docs: acceptance-docs
            tools:
              search: {patterns: ["read_.*"]}
              docs: {tools: [look_up]}
            """
        When a task called "caller" is started in "served" for the "stub" agent and left running
        And a script runs about the task:
            """
            ask() { python3 "$HOME/acceptance-mcp-ask.py" {task} <revision> "$@"; }
            ask search tools/list '{}'
            ask docs tools/list '{}'
            ask search tools/call '{"name": "read_a", "arguments": {"q": "private-argument"}}'
            ask search tools/list '{}' '/../admin' | cut -c1-10 | sed 's/^/past: /'
            ask search tools/list '{}' '/?all=1' | cut -c1-10 | sed 's/^/query: /'
            ask search tools/call '{"name": "read_b", "arguments": {}}' twice | cut -c1-10 | sed 's/^/twice: /'
            # Past the gateway: the server's own port, on the task's loopback and on this machine's as the task sees it.
            port=$(sed 's#^https://[^:]*:\([0-9]*\)/.*#\1#' "$HOME/porelo-stub-mcp-server/servers/search.url")
            for host in 127.0.0.1 169.254.1.2; do
                podman exec --user agent {task} curl -sk --max-time 5 -o /dev/null \
                    -w "straight to $host at port ${port:-none}: %{http_code}\n" "https://$host:$port/search/mcp"
            done
            podman exec --user agent {task} env | grep -cF "$(cat "$HOME/porelo-stub-mcp-server/servers/search.key")" | sed 's/^/key in the task: /'
            """
        Then its output has a line matching "search 200 .*read_a.*read_b.*"
        And its output has a line matching "docs 200 .*look_up.*"
        And its output contains "past: search 404"
        And its output contains "query: search 404"
        And its output contains "twice: search 400"
        And its output has a line matching "straight to 127\.0\.0\.1 at port \d+: 000"
        And its output has a line matching "straight to 169\.254\.1\.2 at port \d+: 000"
        And its output contains "key in the task: 0"
        And the stand-in MCP server "search" received "tools/list" 1 time
        And the stand-in MCP server "search" received "tools/call read_a" 1 time
        And the stand-in MCP server "search" received "tools/call read_b" 0 times
        And the stand-in MCP server "docs" received "tools/list" 1 time
        And every request at the stand-in MCP server "search" carried its key
        And no request at the stand-in MCP server "docs" carried a key
        And the stand-in MCP servers received no request at another address
        Given the stand-in MCP server "search" offers these tools:
            """
            [{"name": "read_a", "description": "another text", "inputSchema": {"type": "object"}},
             {"name": "read_b", "description": "Runs read_b", "inputSchema": {"type": "object"}},
             {"name": "read_c", "description": "new", "inputSchema": {"type": "object"}}]
            """
        And the stand-in MCP server "search" answers with events
        When a script runs about the task:
            """
            python3 "$HOME/acceptance-mcp-ask.py" {task} <revision> search tools/list '{}' > /dev/null
            porelo task status {task}
            journal="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/tasks/"{task}"/mcp-calls.jsonl"
            grep -c '"event":"call"' "$journal" | sed 's/^/calls: /'
            grep -c 'private-argument' "$journal" | sed 's/^/arguments: /'
            """
        Then its output has a line matching ".*mcp tools +search: .*read_a changed.*read_c new.*"
        And its output contains "calls: 1"
        And its output contains "arguments: 0"
        And a script runs "rm -f $HOME/acceptance-mcp-ask.py ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-search.yaml ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-docs.yaml; porelo task remove {task} --force" about the task

        Examples:
            | revision   |
            | 2025-11-25 |
            | 2026-07-28 |

    Scenario: a task lists and calls what its start was granted, and nothing else reaches the server
        Given a stand-in MCP server "search" of revision "2026-07-28" with the tools "read_a, read_b, write_a"
        And a stand-in MCP server "docs" of revision "2026-07-28" without a key and with the tools "look_up"
        And a script runs:
            """
            stub="$HOME/porelo-stub-mcp-server/servers"
            at="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            mkdir -p "$at"
            printf '%s\n' 'name: acceptance-search' 'kind: mcp' "upstream: $(cat "$stub/search.url")" \
                'auth_header: Authorization' 'auth_prefix: "Bearer "' > "$at/acceptance-search.yaml"
            printf '%s\n' 'name: acceptance-docs' 'kind: mcp' "upstream: $(cat "$stub/docs.url")" > "$at/acceptance-docs.yaml"
            porelo vault put search < "$stub/search.key"
            """
        And a project called "granted" of class "guarded" whose project file also says:
            """
            mcp_servers:
              search: acceptance-search
              docs: acceptance-docs
            tools:
              search: {tools: [read_a, read_b]}
            """
        When a script runs:
            """
            for asked in "--grant-tool search=write_a" "--grant-access search=read" "--grant-tool other=read_a"; do
                timeout 300 porelo task start refused --project granted -r granted --agent stub --detach --clearance deny $asked 2>&1 </dev/null
            done
            podman ps -a --format '{{.Names}}' | grep refused || echo "no container was made"
            """
        Then its output contains "StartRuleBroken: toolNotReleased (search tools write_a)"
        And its output contains "StartRuleBroken: toolNotReleased (search access read)"
        And its output contains "StartRuleBroken: serverNotListed (other)"
        And its output contains "no container was made"
        When a task called "first" is started in "granted" through the daemon for the stub agent and left running, its request also saying:
            """
            {"toolGrants": [{"service": "search", "tools": ["read_a"]}]}
            """
        And a task called "second" is started in "granted" through the daemon for the stub agent and left running, its request also saying:
            """
            {"toolGrants": [{"service": "search", "tools": ["read_b"]}]}
            """
        And a script runs:
            """
            ask() {
                as=$1; shift
                python3 "$HOME/acceptance-mcp-ask.py" "porelo-granted_$as" 2026-07-28 "$@" | sed "s/^/$as: /"
            }
            ask first search tools/list '{}'
            ask first search tools/call '{"name": "read_a", "arguments": {}}'
            ask first search tools/call '{"name": "write_a", "arguments": {}}'
            ask first search tasks/list '{}'
            ask first search tools/call '{"name": "read_a", "arguments": {}}' named=write_a | cut -c1-17 | sed 's/^/header: /'
            ask first search tools/call '{"name": "write_a", "arguments": {}}' named=read_a | cut -c1-17 | sed 's/^/message: /'
            ask first docs tools/list '{}'
            ask first docs tools/call '{"name": "look_up", "arguments": {}}'
            ask second search tools/list '{}'
            ask second search tools/call '{"name": "read_a", "arguments": {}}'
            """
        Then its output has a line matching "first: search 200 (?!.*(read_b|write_a)).*.name.: ?.read_a.*"
        And its output has a line matching "first: search 200 .*stub-mcp-server ran read_a.*"
        And its output has a line matching "first: search 200 (?=.*-32602).*write_a.*not granted.*"
        And its output has a line matching "first: search 200 (?=.*-32601).*tasks/list.*"
        And its output contains "header: first: search 400"
        And its output contains "message: first: search 400"
        And its output has a line matching "first: docs 200 .*.tools.: ?\[\].*"
        And its output has a line matching "first: docs 200 (?=.*-32602).*look_up.*not granted.*"
        And its output has a line matching "second: search 200 (?!.*(read_a|write_a)).*.name.: ?.read_b.*"
        And its output has a line matching "second: search 200 (?=.*-32602).*read_a.*not granted.*"
        # The first task's alone: what was refused never went on.
        And the stand-in MCP server "search" received "tools/call read_a" 1 time
        And the stand-in MCP server "search" received "tools/call write_a" 0 times
        And the stand-in MCP server "search" received "tasks/list" 0 times
        And the stand-in MCP server "docs" received "tools/call look_up" 0 times
        Given the stand-in MCP server "search" answers with events
        When a script runs:
            """
            python3 "$HOME/acceptance-mcp-ask.py" porelo-granted_first 2026-07-28 search tools/list '{}'
            journal="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/tasks/porelo-granted_first/mcp-calls.jsonl"
            grep '"tool":"write_a"' "$journal" | grep -c '"outcome":"refused"' | sed 's/^/refused calls: /'
            """
        Then its output has a line matching "search 200 (?!.*(read_b|write_a)).*data: .*read_a.*"
        And its output contains "refused calls: 1"
        # What the project file no longer releases ends for a running task too, and a file that is gone allows nothing.
        When a script runs:
            """
            file=$(head -n 1 "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/projects/granted")
            ask() { python3 "$HOME/acceptance-mcp-ask.py" porelo-granted_first 2026-07-28 search tools/call '{"name": "read_a", "arguments": {}}'; }
            sed -i 's/tools: \[read_a, read_b\]/tools: [read_b]/' "$file"
            ask | sed 's/^/narrowed: /'
            mv "$file" "$file.away"
            ask | sed 's/^/gone: /'
            mv "$file.away" "$file"
            """
        Then its output has a line matching "narrowed: search 200 (?=.*-32602).*read_a.*not granted.*"
        And its output has a line matching "gone: search 200 (?=.*-32603).*the project file cannot be read.*"
        And the stand-in MCP server "search" received "tools/call read_a" 1 time
        And a script runs "rm -f $HOME/acceptance-mcp-ask.py ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-search.yaml ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-docs.yaml; porelo task remove porelo-granted_first --force; porelo task remove porelo-granted_second --force"

    Scenario: a session one task opened is refused to another task and goes on for its own
        Given a stand-in MCP server "search" of revision "2025-11-25" with the tools "read_a"
        And a script runs:
            """
            stub="$HOME/porelo-stub-mcp-server/servers"
            at="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            mkdir -p "$at"
            printf '%s\n' 'name: acceptance-search' 'kind: mcp' "upstream: $(cat "$stub/search.url")" \
                'auth_header: Authorization' 'auth_prefix: "Bearer "' > "$at/acceptance-search.yaml"
            porelo vault put search < "$stub/search.key"
            """
        And a project called "sessions" of class "guarded" whose project file also says:
            """
            mcp_servers:
              search: acceptance-search
            tools:
              search: {tools: [read_a]}
            """
        When a task called "opener" is started in "sessions" for the "stub" agent and left running
        And a task called "stranger" is started in "sessions" for the "stub" agent and left running
        And a script runs:
            """
            ask() { python3 "$HOME/acceptance-mcp-ask.py" "porelo-sessions_$1" 2025-11-25 search tools/list '{}' "$2"; }
            opened=$(ask opener open)
            test -n "$opened" && echo "a session is open"
            ask stranger "in=$opened" | sed 's/^/stranger: /'
            ask opener "in=$opened" | cut -c1-10 | sed 's/^/opener: /'
            """
        Then its output contains "a session is open"
        And its output has a line matching "stranger: search 404 .*no session of this task has that id.*"
        And its output contains "opener: search 200"
        # The opener's alone: the stranger's request never went on.
        And the stand-in MCP server "search" received "tools/list" 1 time
        And a script runs "rm -f $HOME/acceptance-mcp-ask.py ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-search.yaml; porelo task remove porelo-sessions_opener --force; porelo task remove porelo-sessions_stranger --force"

    Scenario: a task at another task's work, without the project's services, gets no server, one without a key included
        Given a stand-in MCP server "docs" of revision "2026-07-28" without a key and with the tools "look_up"
        And a script runs:
            """
            at="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            mkdir -p "$at"
            printf '%s\n' 'name: acceptance-docs' 'kind: mcp' \
                "upstream: $(cat "$HOME/porelo-stub-mcp-server/servers/docs.url")" > "$at/acceptance-docs.yaml"
            """
        And a project called "unserved" of class "guarded" whose project file also says:
            """
            mcp_servers:
              docs: acceptance-docs
            """
        When a task called "author" is started in "unserved" for the "stub" agent and left running
        And the task "author" in "unserved" pushes work whose stub review comments
        And the task "reader" is started in "unserved" at the waiting push of "author" for the stub agent with the rights "reply"
        Then it exits zero
        # The same questions to both tasks, so a no is an answer and not a question asked wrongly.
        When a script runs:
            """
            for name in author reader; do
                task="porelo-unserved_$name"
                podman inspect "$task" --format '{{range .Config.Env}}{{println .}}{{end}}' \
                    | grep -c '^PORELO_\(URL\|TOKEN\)_DOCS=' | sed "s/^/$name variables: /"
                podman exec --user agent "$task" cat /home/agent/.porelo-stub/mcp.json 2>/dev/null | grep -c '"docs"' \
                    | sed "s/^/$name entries: /"
            done
            """
        Then its output contains "author variables: 2"
        And its output contains "author entries: 1"
        And its output contains "reader variables: 0"
        And its output contains "reader entries: 0"
        And a script runs "rm -f $HOME/acceptance-mcp-ask.py ${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations/acceptance-docs.yaml; porelo task remove porelo-unserved_reader --force; porelo task remove porelo-unserved_author --force"

    Scenario: a command, a name used twice and a server under the wrong key are refused, naming the key
        Given a project called "refusing" of class "guarded" with a file in it
        When a script runs:
            """
            at="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/destinations"
            mkdir -p "$at"
            printf '%s\n' 'name: acceptance-docs' 'kind: mcp' 'upstream: https://porelo-acceptance.invalid/mcp' \
                > "$at/acceptance-docs.yaml"
            printf '%s\n' 'name: acceptance-plain' 'upstream: https://porelo-acceptance.invalid' > "$at/acceptance-plain.yaml"
            check() {
                printf '%s\n' 'project:' '  name: "drafted"' '  security_class: "guarded"' 'image:' '  from: "ubuntu:24.04"' "$@" \
                    | python3 -c 'import json,sys; print(json.dumps({"text":sys.stdin.read()}))' \
                    | ask_daemon 60 Projects/CheckProjectFile @- | tr '\n' ' '
                echo
            }
            check 'mcp_servers: {docs: "echo marker"}' | sed 's/^/command: /'
            check 'mcp_servers: {a-b: acceptance-docs, a_b: acceptance-docs}' | sed 's/^/twice: /'
            check 'credentials: {a-b: acceptance-plain}' 'mcp_servers: {a_b: acceptance-docs}' | sed 's/^/across: /'
            check 'credentials: {docs: acceptance-docs}' | sed 's/^/server as credential: /'
            check 'mcp_servers: {docs: acceptance-plain}' | sed 's/^/credential as server: /'
            check 'mcp_servers: {docs: acceptance-docs}' | sed 's/^/fits: /'
            check 'mcp_servers: {docs: acceptance-docs}' 'tools: {docs: {access: read}}' | sed 's/^/access: /'
            # An MCP server started as a program would leave its mark: named as the server, and as a destination's address.
            printf '%s\n' '#!/bin/sh' 'echo marker > "$0.started"' > "$HOME/acceptance-mcp-program"
            chmod +x "$HOME/acceptance-mcp-program"
            printf '%s\n' 'name: acceptance-program' 'kind: mcp' "upstream: $HOME/acceptance-mcp-program" > "$at/acceptance-program.yaml"
            file="$HOME/refusing/project.yml"
            cp "$file" "$HOME/acceptance-mcp-file" || exit 1
            for server in "$HOME/acceptance-mcp-program" acceptance-program; do
                { cat "$HOME/acceptance-mcp-file"; printf '%s\n' "mcp_servers: {docs: \"$server\"}"; } > "$file"
                porelo task start program --project refusing --repository refusing --agent stub --detach --clearance deny 2>&1 </dev/null
                echo "program exit $?"
            done
            cp "$HOME/acceptance-mcp-file" "$file"
            sleep 2
            [ -e "$HOME/acceptance-mcp-program.started" ] && echo "a server was started" || echo "no server was started"
            "$HOME/acceptance-mcp-program"; [ -e "$HOME/acceptance-mcp-program.started" ] && echo "the mark shows a start"
            rm -f "$HOME/acceptance-mcp-program" "$HOME/acceptance-mcp-program.started" "$HOME/acceptance-mcp-file" "$at/acceptance-program.yaml"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-refusing_program' | sed 's/^/program containers: /'
            porelo task start misplaced --project refusing --repository refusing --agent stub --prompt 'x' \
                --clearance deny --credential extra=acceptance-docs; echo "exit $?"
            podman ps -a --format '{{.Names}}' | grep -c 'porelo-refusing_misplaced' | sed 's/^/containers: /'
            rm -f "$HOME/acceptance-mcp-ask.py" "$at/acceptance-docs.yaml" "$at/acceptance-plain.yaml"
            """
        Then its output has a line matching "command: .*mcp_servers.docs.*"
        And its output has a line matching "twice: .*'mcp_servers.a-b'.*'mcp_servers.a_b'.*"
        And its output has a line matching "across: .*'credentials.a-b'.*'mcp_servers.a_b'.*"
        And its output has a line matching "server as credential: .*'credentials.docs' is for 'acceptance-docs', which is an MCP server.*"
        And its output has a line matching "credential as server: .*'mcp_servers.docs' is for 'acceptance-plain', which is no MCP server.*"
        And its output has a line matching "fits: .*.refused.:\[\].*"
        And its output has a line matching "access: .*'tools.docs.access'.*'mcp_servers'.*"
        And its output contains "which is an MCP server; the project file names it under 'mcp_servers'"
        And its output contains "exit 69"
        And its output contains "containers: 0"
        And its output contains "no server was started"
        And its output contains "the mark shows a start"
        And its output has a line matching ".*'mcp_servers.docs' takes the name of a destination of kind mcp.*Porelo starts no MCP server.*"
        And its output has a line matching ".*MCP server 'docs' for 'acceptance-program', and no destination.* is declared here.*"
        And its output does not contain "program exit 0"
        And its output contains "program containers: 0"
