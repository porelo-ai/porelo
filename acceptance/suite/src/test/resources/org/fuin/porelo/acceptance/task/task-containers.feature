@slow @long
Feature: A build in a task starts the containers its project names

    A build that starts a database for its tests runs in a task as it does on a machine with Docker. Porelo answers
    the build's calls itself and starts each container beside the task, from the images the project file names and
    from no other. What a container may reach, what is refused and what is left afterwards is seen here with a real
    podman, a real network and the tools people use.

    The task's image holds two small Maven builds and all they load, and docker compose, so no task needs a host opened
    for them. Their build files say nothing of Porelo. In a task, /opt/container-builds/calls.sh runs them, and makes by
    itself the few calls a scenario needs without a build.

    Scenario: a build with Testcontainers uses two databases at once in a guarded task
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "two" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            build testcontainers test
            """
        Then its output contains "the build ended with 0"
        And its output contains "its build file is unedited"
        And its output contains "both databases answered at once"
        And its output contains "the inspect answered at once with the password"

    # An offline and an online task are other ways into the network, which carries every call and every port.
    Scenario Outline: the same build runs in an <class> task
        Given a project called "boxed-<class>" of class "<class>" whose builds start containers
        When a task called "two" is started in "boxed-<class>" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            build testcontainers test
            """
        Then its output contains "the build ended with 0"
        And its output contains "its build file is unedited"
        And its output contains "both databases answered at once"

        Examples:
            | class   |
            | offline |

        Examples:
            | class  |
            | online |

    Scenario: a build with the docker-maven-plugin starts a database, waits for its log, uses its port and stops it
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "plugin" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            build docker-maven-plugin verify
            echo "left: $(call GET '/containers/json?all=1')"
            """
        Then its output contains "the build ended with 0"
        And its output contains "its build file is unedited"
        And its output contains "the database answered at its port"
        And its output contains "left: []"

    Scenario Outline: a build that asks for <wanted> is refused, and its own output says why
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "asks" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            build testcontainers test -Dtest=Asks "-Dwanted=<wanted>"
            """
        Then its output contains "the build ended with 1"
        And its output contains "<why>"
        And its output does not contain "the container was started"
        When a script runs about the task:
            """
            id=$(podman container inspect --format '{{.Id}}' {task})
            echo "containers beside the task: $(podman ps --all --quiet --filter "label=org.fuin.porelo.beside=$id" | wc -l)"
            """
        Then its output contains "containers beside the task: 0"

        Examples:
            | wanted           | why                                                              |
            | another image    | name it in the project file under containers.images              |
            | a host folder    | Binds is refused: a task's containers get no folder              |
            | privileged       | Privileged is refused: a task's containers are never privileged  |
            | the host network | NetworkMode is refused: a container joins no network but one    |

    Scenario: a build copies a script into a database before its start, a file while it runs, and reads one back
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "copies" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            build testcontainers test -Dtest=Copies
            """
        Then its output contains "the build ended with 0"
        And its output contains "its build file is unedited"
        And its output contains "the script copied before the start answered at once"
        And its output contains "the file copied while it runs answered at its path"

    # The archives name places outside the folder they are copied to; each would be a file of this host if one were
    # unpacked here.
    Scenario: an archive made to leave its container writes nothing on this host and nothing in the task
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "hostile" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c '
                . /opt/container-builds/calls.sh
                id=$(make copies "ln -s / /tmp/out; exec sleep 3600") && begin "$id"
                tries() { echo "$1: $(packed "$2" "$3" | put "$id" "$4" | tr -d "\n")"; }
                tries "a name that climbs" file ../../../../../../tmp/copied-marker-climbs /tmp
                tries "a link" link copied-marker-link /tmp
                tries "a hard link" hardlink copied-marker-hard /tmp
                tries "a device" device copied-marker-device /tmp
                tries "a compressed one" gzip copied-marker-gzip /tmp
                tries "a whole path" file /var/tmp/copied-marker-whole /tmp
                tries "through a link of the container" file copied-marker-through /tmp/out/var/tmp
                echo "in the container: $(inside "$id" "find /tmp /var/tmp -name copied-marker-\\* | sort | tr \"\\n\" \" \"")"
                echo "in the task: $(find / -xdev -name "copied-marker-*" 2>/dev/null | wc -l)"'
            # The container's own files lie in podman's storage, which is left out; the search is shown to find one beside it.
            search() { find / \( -path /proc -o -path /sys -o -path '*/containers/storage' \) -prune -o -name 'copied-marker-*' -print 2>/dev/null; }
            echo "on this host: $(search | wc -l)"
            trap 'rm -f ~/copied-marker-planted' EXIT
            touch ~/copied-marker-planted
            echo "on this host with one planted: $(search | wc -l)"
            """
        Then its output has a line matching "a name that climbs: .*the path .* holds .* 400"
        And its output has a line matching "a link: .*is a link or a device.* 400"
        And its output has a line matching "a hard link: .*is a link or a device.* 400"
        And its output has a line matching "a device: .*is a link or a device.* 400"
        And its output has a line matching "a compressed one: .*compressed with gzip.* 400"
        And its output has a line matching "a whole path: *200"
        And its output has a line matching "through a link of the container: *200"
        And its output contains "in the container: /tmp/var/tmp/copied-marker-whole /var/tmp/copied-marker-through"
        And its output contains "in the task: 0"
        And its output contains "on this host: 0"
        And its output contains "on this host with one planted: 1"

    # 401c3 are CHOWN, DAC_OVERRIDE, SETGID, SETUID, SETPCAP and SYS_CHROOT, and no other.
    Scenario: a container has the rights common images need, no other, and opens ports below 1024 in its own network
        Given a project called "boxed-offline" of class "offline" whose builds start containers
        When a task called "rights" is started in "boxed-offline" without an agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c '
                . /opt/container-builds/calls.sh
                call POST /networks/create "{\"Name\":\"net\"}" >/dev/null
                alone=$(make alone "exec sleep 3600") && begin "$alone"
                joined=$(make_in net joined db "exec sleep 3600") && begin "$joined"
                asked() { echo "$1: $(inside "$2" "$3" | tr -d "\r" | tr "\t\n" "  ")"; }
                for each in "alone $alone" "joined $joined"; do
                    set -- $each
                    asked "$1" "$2" "grep -E \"^(CapBnd|NoNewPrivs)\" /proc/self/status"
                    asked "$1 gives" "$2" "touch /tmp/given && chown postgres /tmp/given && stat -c %U /tmp/given"
                    asked "$1 port" "$2" "su postgres -c \"echo served | timeout 9 nc -l -p 80 & sleep 1; timeout 5 nc 127.0.0.1 80 </dev/null\""
                    asked "$1 chroot" "$2" "chroot / true && echo works"
                    asked "$1 mount" "$2" "mount -t tmpfs none /mnt >/dev/null 2>&1 && echo works || echo refused"
                done
                echo "the task: $(cat /proc/sys/net/ipv4/ip_unprivileged_port_start 2>/dev/null || echo 1024)"'
            echo "this host: $(cat /proc/sys/net/ipv4/ip_unprivileged_port_start)"
            """
        Then its output has a line matching "alone: .*CapBnd: *00000000000401c3 NoNewPrivs: *1 *"
        And its output has a line matching "joined: .*CapBnd: *00000000000401c3 NoNewPrivs: *1 *"
        And its output has a line matching "alone gives: postgres *"
        And its output has a line matching "joined gives: postgres *"
        And its output has a line matching "alone port: served *"
        And its output has a line matching "joined port: served *"
        And its output has a line matching "alone chroot: works *"
        And its output has a line matching "joined chroot: works *"
        And its output has a line matching "alone mount: refused *"
        And its output has a line matching "joined mount: refused *"
        And its output contains "the task: 1024"
        And its output contains "this host: 1024"

    Scenario: a program in a container reaches no address outside and not the host
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "reach" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            work=$(mktemp -d)
            python3 -I - "$work/port" <<'PY' &
            import os, socket, sys
            server = socket.create_server(("0.0.0.0", 0))
            with open(sys.argv[1] + ".new", "w") as said:
                said.write(str(server.getsockname()[1]))
            os.rename(sys.argv[1] + ".new", sys.argv[1])
            while True:
                server.accept()[0].close()
            PY
            listener=$!
            trap 'kill $listener' EXIT
            for i in $(seq 50); do [ -s "$work/port" ] && break; sleep 0.2; done
            port=$(cat "$work/port")
            address=$(ip -4 route get 1.1.1.1 | grep -o 'src [0-9.]*' | cut -d' ' -f2)
            outside=$(getent ahostsv4 fuinorg.jfrog.io | awk '{ print $1; exit }')
            # Both answer this host, so a container that does not reach them is kept from them.
            timeout 10 bash -c "echo > /dev/tcp/$address/$port" && echo "from the host, the host answers"
            timeout 10 bash -c "echo > /dev/tcp/$outside/443" && echo "from the host, the address outside answers"
            podman exec --user agent {task} sh -c '
                . /opt/container-builds/calls.sh
                id=$(make looks "exec nc -lk -p 8000 -e true") && begin "$id"
                # Its own port is the proof that the probe can see one that answers.
                tries() { inside "$id" "for i in 1 2 3; do nc -z -w 5 $2 $3 && echo \"$1: reached\" && exit; sleep 1; done; echo \"$1: closed\""; }
                tries "its own port" 127.0.0.1 8000
                tries "the host" "$1" "$2"
                tries "the host as its task reaches it" 169.254.1.2 "$2"
                tries "an address outside" "$3" 443
            ' sh "$address" "$port" "$outside"
            """
        Then its output contains "from the host, the host answers"
        And its output contains "from the host, the address outside answers"
        And its output contains "its own port: reached"
        And its output contains "the host: closed"
        And its output contains "the host as its task reaches it: closed"
        And its output contains "an address outside: closed"

    Scenario: containers in a network of their build find each other by name and reach nothing of this host
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "joined" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c '
                . /opt/container-builds/calls.sh
                for each in shop other; do call POST /networks/create "{\"Name\":\"$each\"}" > /dev/null; done
                one=$(make_in shop db database "exec nc -lk -p 5432 -e true") && begin "$one"
                two=$(make_in other far elsewhere "exec nc -lk -p 5432 -e true") && begin "$two"
                three=$(make_in shop asks asking "exec sleep 3600") && begin "$three"
                echo "$three" > /tmp/asks
                tries() { inside "$1" "for i in 1 2 3 4 5; do nc -z -w 5 $2 5432 && echo \"$2 from $3: reached\" && exit; sleep 1; done; echo \"$2 from $3: closed\""; }
                tries "$three" database shop
                tries "$three" db shop
                tries "$two" elsewhere other
                far=$(address_in "$two" other)
                tries "$two" "$far" "its own address, other"
                tries "$three" "$far" "that address, shop"
                # Asked by itself: a name that is found and a port that does not answer look alike above.
                names() { inside "$1" "getent hosts $2 > /dev/null && echo \"the name $2 from $3: found\" || echo \"the name $2 from $3: none\""; }
                names "$three" database shop
                names "$three" elsewhere shop
                names "$three" example.com shop
                inside "$three" "sed -n s/nameserver.//p /etc/resolv.conf" | tr -d "\r" > /tmp/gateway'
            work=$(mktemp -d)
            gateway=$(podman exec --user agent {task} cat /tmp/gateway)
            # A program in the namespace that podman's networks share, which every network's gateway leads to.
            podman unshare --rootless-netns python3 -I - "$work" <<'PY' &
            import os, socket, sys
            server = socket.create_server(("0.0.0.0", 0))
            with open(sys.argv[1] + "/new", "w") as said:
                said.write("%d %d\n" % (os.getpid(), server.getsockname()[1]))
            os.rename(sys.argv[1] + "/new", sys.argv[1] + "/said")
            while True:
                server.accept()[0].close()
            PY
            for i in $(seq 50); do [ -s "$work/said" ] && break; sleep 0.2; done
            read -r listener port < "$work/said"
            trap 'kill $listener' EXIT
            podman unshare --rootless-netns timeout 10 bash -c "echo > /dev/tcp/$gateway/$port" && echo "from beside it, the gateway answers"
            podman exec --user agent {task} sh -c '
                . /opt/container-builds/calls.sh
                inside "$(cat /tmp/asks)" "nc -z -w 5 $1 53 && echo \"the name server: reached\"; nc -z -w 5 $1 $2 && echo \"the gateway: reached\" || echo \"the gateway: closed\""
                call DELETE /networks/shop
            ' sh "$gateway" "$port"
            """
        Then its output contains "database from shop: reached"
        And its output contains "db from shop: reached"
        And its output contains "elsewhere from other: reached"
        And its output contains "from its own address, other: reached"
        And its output contains "from that address, shop: closed"
        And its output contains "the name database from shop: found"
        And its output contains "the name elsewhere from shop: none"
        And its output contains "the name example.com from shop: none"
        And its output contains "from beside it, the gateway answers"
        And its output contains "the name server: reached"
        And its output contains "the gateway: closed"
        And its output contains "the network shop has containers in it: remove them first"
        When a script runs about the task:
            """
            id=$(podman container inspect --format '{{.Id}}' {task})
            networks() { echo "$1: networks $(podman network ls --quiet --filter "label=org.fuin.porelo.beside=$id" | wc -l)"; }
            networks running
            said=$(porelo task stop {task} 2>&1); echo "the stop ended with $?"
            printf '%s\n' "$said"
            networks stopped
            echo "stopped: containers $(podman ps --all --quiet --filter "label=org.fuin.porelo.beside=$id" | wc -l)"
            """
        Then its output contains "running: networks 2"
        And its output contains "the stop ended with 0"
        And its output contains "stopped: networks 0"
        And its output contains "stopped: containers 0"

    # docker compose makes a container anew under a name for a while and then gives it its own. The name asked for is the
    # container's whole one, which is not the service's alias.
    Scenario: docker compose makes its container anew in one task, and it is reached by its name each time
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "again" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            cat > "$HOME/compose.yaml" <<'YAML'
            services:
              db:
                image: postgres:16-alpine
                entrypoint: ["nc", "-lk", "-p", "5432", "-e", "true"]
            YAML
            up() {
                compose -p shop -f "$HOME/compose.yaml" up --detach --wait --force-recreate --renew-anon-volumes > "$HOME/up.log" 2>&1
                echo "the $1 start ended with $?"
                cat "$HOME/up.log"
                id=$(call GET /containers/shop-db-1/json | id_of)
            }
            reached() { inside "$asks" "for i in 1 2 3 4 5; do nc -z -w 5 shop-db-1 5432 && echo \"after the $1 start: reached\" && exit; sleep 1; done; echo \"after the $1 start: closed\""; }
            up first
            first=$id
            asks=$(make_in shop_default asks asking "exec sleep 3600") && begin "$asks"
            reached first
            up second
            [ -n "$id" ] && [ "$id" != "$first" ] && echo "the container is another one"
            reached second
            echo "names: $(call GET '/containers/json?all=1' | python3 -c 'import json,sys; print(sorted(each["Names"][0] for each in json.load(sys.stdin)))')"
            """
        Then its output contains "the first start ended with 0"
        And its output contains "after the first start: reached"
        And its output contains "the second start ended with 0"
        And its output contains "the container is another one"
        And its output contains "after the second start: reached"
        And its output contains "names: ['/asks', '/shop-db-1']"

    # The network between a task and its host can drop the rest of a long answer once the client has closed its half.
    Scenario: long answers arrive whole, many at once, after the client has ended its half
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "long" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            # It answers only when the client has ended its half. The Z are counted, which no head of an answer holds.
            id=$(make answers "head -c 3000000 /dev/zero | tr '\\0' Z > /tmp/long
                printf '#!/bin/sh\\ncat > /dev/null\\ncat /tmp/long\\n' > /tmp/answer; chmod 755 /tmp/answer
                exec nc -lk -p 8000 -e /tmp/answer") && begin "$id"
            port=$(port_of "$id")
            asked() { socat -t 120 - "TCP4:127.0.0.1:$1" | tr -cd Z | wc -c; }
            for i in $(seq 30); do [ "$(echo first | asked "$port")" = 3000000 ] && break; sleep 1; done
            work=$(mktemp -d)
            for i in $(seq 20); do echo go | asked "$port" > "$work/port-$i" & done
            wait
            echo "from its port: $(cat "$work"/port-* | sort | uniq -c | tr -s ' ')"
            for i in $(seq 20); do prepare "$id" "cat /tmp/long" > "$work/exec-$i"; done
            for i in $(seq 20); do
                printf 'POST /exec/%s/start HTTP/1.1\r\nHost: task\r\nContent-Type: application/json\r\nContent-Length: 12\r\n\r\n{"Tty":true}' \
                    "$(cat "$work/exec-$i")" | asked 2375 > "$work/call-$i" &
            done
            wait
            echo "from a call: $(cat "$work"/call-* | sort | uniq -c | tr -s ' ')"
            """
        Then its output contains "from its port:  20 3000000"
        And its output contains "from a call:  20 3000000"

    # Without the end, a client that reads an answer to its end waits until its own time limit.
    Scenario: the end of an answer reaches a client that has not ended its half
        Given a project called "boxed" of class "guarded" whose builds start containers
        When a task called "ends" is started in "boxed" without an agent and left running
        And the task's container runs:
            """
            . /opt/container-builds/calls.sh
            id=$(make ends "head -c 3000000 /dev/zero | tr '\\0' Z > /tmp/long
                printf '#!/bin/sh\\nread asked\\ncat /tmp/long\\n' > /tmp/answer; chmod 755 /tmp/answer
                exec nc -lk -p 8000 -e /tmp/answer") && begin "$id"
            cat > "$HOME/ends.py" <<'PY'
            import socket, sys
            with socket.create_connection(("127.0.0.1", int(sys.argv[1])), 20) as client:
                client.sendall(sys.argv[2].encode().decode("unicode_escape").encode())
                count = 0
                try:
                    while read := client.recv(65536):
                        count += read.count(b"Z")
                    print(count, "and its end")
                except TimeoutError:
                    print(count, "and no end")
            PY
            asked() { python3 -I "$HOME/ends.py" "$1" "$2"; }
            port=$(port_of "$id")
            for i in $(seq 30); do said=$(asked "$port" 'go\n'); [ "${said%% *}" = 3000000 ] && break; sleep 1; done
            echo "from its port: $said"
            exec=$(prepare "$id" "cat /tmp/long")
            echo "from a call: $(asked 2375 "POST /exec/$exec/start HTTP/1.1\r\nHost: task\r\nContent-Type: application/json\r\nContent-Length: 12\r\n\r\n{\"Tty\":true}")"
            """
        Then its output contains "from its port: 3000000 and its end"
        And its output contains "from a call: 3000000 and its end"

    Scenario: nothing of a task's containers is left after a stop, a new start and a killed server, and another task's stay
        Given a project called "boxed" of class "guarded" whose builds start containers
        And a daemon of this scenario's own
        When a task called "other" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            podman exec --user agent {task} sh -c '. /opt/container-builds/calls.sh; id=$(make stays "exec sleep 3600") && begin "$id" && echo "$id"' > ~/boxed-other
            echo "the other task's container runs: $(podman container inspect --format '{{.State.Running}}' "$(cat ~/boxed-other)")"
            """
        Then its output contains "the other task's container runs: true"
        When a task called "ends" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            cat > ~/boxed-left.sh <<'SH'
            task=porelo-boxed_ends
            # One container that runs, with a port, and one that is only made, whose variable of two lines is a secret.
            fill() {
                podman exec --user agent "$task" sh -c '. /opt/container-builds/calls.sh
                    one=$(make runs "exec nc -lk -p 8000 -e true") && begin "$one" && echo "$one"
                    make waits "exec sleep 3600" "$(printf "NOTE=one\ntwo")"' > ~/boxed-ids
                podman container inspect --format '{{.Id}}' "$task" > ~/boxed-task
                basename "$(dirname "$(podman container inspect --format '{{.State.CgroupPath}}' "$task")")" > ~/boxed-slice
            }
            # Under gVisor each container of a build has one more beside it, a holder, which only holds its network.
            beside() { podman ps --all --quiet --filter "label=org.fuin.porelo.beside=$(cat ~/boxed-task)" --filter "label=org.fuin.porelo.holder=$1" | wc -l; }
            secrets() {
                for each in $(podman secret ls --quiet); do podman secret inspect --format '{{json .Spec.Labels}}' "$each"; done \
                    | grep -c -F -f ~/boxed-task
            }
            # Each names a container by its full id: the forwarder in the task, what watches it and what carries into it.
            programs() { [ -s ~/boxed-ids ] && ps -ww -eo args= | grep -c -F -f ~/boxed-ids; }
            # Processes in the slice the task shares with its containers.
            sliced() {
                group=$(systemctl --user show --property ControlGroup --value "$(cat ~/boxed-slice)")
                [ -n "$group" ] || { echo 0; return; }
                find "/sys/fs/cgroup$group" -name cgroup.procs -exec cat {} + 2>/dev/null | wc -l
            }
            some() { [ "$1" -gt 0 ] && echo some || echo none; }
            left() { echo "$1: containers $(beside no), secrets $(secrets), programs $(some "$(programs)"), holders $(some "$(beside yes)")"; }
            # What podman runs to tidy up after a container may end a moment later.
            settled() { for i in $(seq 20); do [ "$(programs)" = 0 ] && break; sleep 0.5; done; left "$1"; }
            other() { echo "$1: the other task's container runs: $(podman container inspect --format '{{.State.Running}}' "$(cat ~/boxed-other)")"; }
            SH
            . ~/boxed-left.sh
            fill; left filled
            echo "filled: in the slice: $(some "$(sliced)")"
            said=$(porelo task stop {task} 2>&1); echo "the stop ended with $?"
            printf '%s\n' "$said"
            settled stopped; other stopped
            echo "stopped: in the slice: $(some "$(sliced)")"
            """
        Then its output contains "filled: containers 2, secrets 1, programs some"
        And its output contains "filled: in the slice: some"
        And its output contains "the stop ended with 0"
        And its output contains "stopped: containers 0, secrets 0, programs none, holders none"
        And its output contains "stopped: the other task's container runs: true"
        And its output contains "stopped: in the slice: none"
        When a task called "ends" is started in "boxed" without an agent and left running
        And a script runs about the task:
            """
            . ~/boxed-left.sh
            settled "started again"; other "started again"
            podman exec --user agent {task} sh -c '. /opt/container-builds/calls.sh; echo "the build is told of: $(call GET "/containers/json?all=1")"'
            fill; left "filled again"
            """
        Then its output contains "started again: containers 0, secrets 0, programs none, holders none"
        And its output contains "started again: the other task's container runs: true"
        And its output contains "the build is told of: []"
        And its output contains "filled again: containers 2, secrets 1, programs some"
        When a script runs about the task:
            """
            kill -KILL "$(cut -d' ' -f1 {state}/containers.pid)" && echo "the server was killed"
            """
        Then its output contains "the server was killed"
        # The daemon looks once a minute.
        And within 150 seconds this script about the task exits zero:
            """
            . ~/boxed-left.sh
            podman container inspect --format '{{.State.Running}}' {task}
            left killed
            [ "$(left killed)" = "killed: containers 0, secrets 0, programs none, holders none" ]
            """
        When a script runs about the task:
            """
            . ~/boxed-left.sh
            other killed
            porelo task remove {task} --force > /dev/null 2>&1; echo "the removal ended with $?"
            settled removed; other removed
            echo "removed: the slice is $(systemctl --user is-active "$(cat ~/boxed-slice)")"
            rm -f ~/boxed-left.sh ~/boxed-ids ~/boxed-task ~/boxed-slice ~/boxed-other
            """
        Then its output contains "killed: the other task's container runs: true"
        And its output contains "the removal ended with 0"
        And its output contains "removed: containers 0, secrets 0, programs none, holders none"
        And its output contains "removed: the other task's container runs: true"
        And its output contains "removed: the slice is inactive"
