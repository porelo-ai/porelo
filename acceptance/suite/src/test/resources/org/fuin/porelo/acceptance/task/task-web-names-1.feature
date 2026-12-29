# Reads porelo's printed form: the lines of the task's own logs, which are no --json answer.
@slow @long
Feature: A task reaches the web by the names it declared, through a resolver and a proxy of its own (part 1)

    The task's resolver answers a declared name with the one address its connections come to the
    proxy at, and the proxy lets a connection through by the name in it. An address opens nothing by
    itself: another name at a declared name's address is another name. Both run on this host, for this
    task alone, and are gone with it. Nothing in the task is told of a proxy.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: every package tool and git reach their declared hosts, and none is given a proxy setting
        Given a project called "webtools" of class "guarded" whose project file also says:
            """
              run: |
                RUN apt-get update && apt-get install -y --no-install-recommends \
                      maven npm python3-pip golang-go cargo \
                    && rm -rf /var/lib/apt/lists/*
            egress:
              domains:
                - repo.maven.apache.org
                - registry.npmjs.org
                - pypi.org
                - files.pythonhosted.org
                - proxy.golang.org
                - sum.golang.org
                - index.crates.io
                - static.crates.io
                - azure.archive.ubuntu.com
                - salsa.debian.org
            """
        When a task called "tools" is started in "webtools" for the "stub" agent and left running
        And the task's container runs:
            """
            env | grep -i '_proxy=' || echo "no proxy is set"
            work=$(mktemp -d) && cd "$work" || exit 1
            # Each says what it got, or its last lines, so a failure here names its tool.
            tried() { name=$1; shift; if "$@" > "$work/$name.log" 2>&1; then echo "$name: fetched"; else echo "$name: failed"; tail -n 5 "$work/$name.log"; fi; }
            in_go() { mkdir go && cd go && export GOPATH="$work/gopath" GOTOOLCHAIN=local && go mod init example.test/x && go mod download golang.org/x/text@v0.14.0; }
            in_cargo() { export CARGO_HOME="$work/cargo-home"; cargo new --vcs none fetching && cd fetching && cargo add itoa@1.0.10 && cargo fetch; }
            in_npm() { mkdir npm && cd npm && npm install --cache "$work/npm-cache" --no-audit --no-fund is-number@7.0.0; }
            tried maven mvn -B -Dmaven.repo.local="$work/m2" dependency:get -Dartifact=org.apache.commons:commons-lang3:3.14.0
            (tried npm in_npm)
            tried pip pip install --no-cache-dir --target "$work/pip" six==1.16.0
            (tried go in_go)
            (tried cargo in_cargo)
            tried git git clone --depth 1 https://salsa.debian.org/debian/hello.git
            """
        Then its output contains "no proxy is set"
        And its output contains "maven: fetched"
        And its output contains "npm: fetched"
        And its output contains "pip: fetched"
        And its output contains "go: fetched"
        And its output contains "cargo: fetched"
        And its output contains "git: fetched"
        # Over plain HTTP, and as the container's root, whom the proxy tells from nobody else.
        When a script runs about the task:
            """
            podman exec --user root {task} apt-get update 2>&1 | tail -n 3
            podman exec --user root {task} sh -c 'ls /var/lib/apt/lists | grep -q InRelease' && echo "apt-get: fetched"
            grep -E ' http azure\.archive\.ubuntu\.com allowed: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            """
        Then its output contains "apt-get: fetched"
        And its output contains "logged: http azure.archive.ubuntu.com allowed: "

    Scenario: another name at a declared name's address is closed, and nobody is asked about it
        Given a project called "webnames" of class "guarded" whose project file also says:
            """
            egress:
              domains: [fuinorg.jfrog.io]
            """
        When a task called "second" is started in "webnames" for the "stub" agent and left running
        And a script runs about the task:
            """
            in_task() { podman exec --user agent {task} "$@"; }
            # Open once TLS with the host stands: how long its page takes is the host's own matter.
            in_task curl -s -o /dev/null --max-time 20 -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' && echo "the declared name is reached"
            timeout 25 porelo shield subscribe --socket {state}/clearance.sock --count 1 > "$HOME/asked.txt" 2>&1 & asking=$!
            sleep 2
            # At the address the task was told, which is its proxy's.
            address=$(in_task getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            in_task curl -sk -o /dev/null --max-time 10 --resolve "undeclared.example:443:$address" https://undeclared.example/ \
                && echo "a second name at its address is open" || echo "a second name at its address is closed"
            # And at the address the name really has, which this host is asked for.
            real=$(getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            in_task curl -sk -o /dev/null --max-time 5 --resolve "fuinorg.jfrog.io:443:$real" -w '%{time_appconnect}' https://fuinorg.jfrog.io/ | grep -q '[1-9]' \
                && echo "its real address is open" || echo "its real address is closed"
            wait "$asking"
            grep -E ' tls undeclared\.example refused: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            grep -c undeclared.example {state}/events.jsonl "$HOME/asked.txt" | sed 's|.*/||; s/^/named in /'
            grep -qF "$real" "$HOME/asked.txt" && echo "the bare address is asked about"
            rm -f "$HOME/asked.txt"
            """
        Then its output contains "the declared name is reached"
        And its output contains "a second name at its address is closed"
        And its output contains "its real address is closed"
        And its output contains "logged: tls undeclared.example refused: the task may not reach this name"
        And its output contains "named in events.jsonl:0"
        And its output contains "named in asked.txt:0"
        And its output contains "the bare address is asked about"

    Scenario: git over ssh to a declared host is closed, on 22 and on 443
        Given a project called "webnames" of class "guarded" whose project file also says:
            """
            egress:
              domains: [salsa.debian.org]
            """
        When a task called "ssh" is started in "webnames" for the "stub" agent and left running
        And a script runs about the task:
            """
            for port in 22 443; do
                said=$(podman exec --user agent {task} bash -c "exec 3<>/dev/tcp/salsa.debian.org/$port && printf 'SSH-2.0-probe\r\n' >&3 && timeout 10 head -c 3 <&3" 2>/dev/null)
                echo "ssh on $port: ${said:-closed}"
            done
            grep -E ' tls - refused: ' {state}/proxy.log | head -n 1 | sed 's/^[^ ]* /logged: /'
            """
        Then its output contains "ssh on 22: closed"
        And its output contains "ssh on 443: closed"
        And its output contains "logged: tls - refused: it is no TLS"
