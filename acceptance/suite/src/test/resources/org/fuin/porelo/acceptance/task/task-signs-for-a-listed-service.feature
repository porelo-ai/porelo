@slow
Feature: A project that lists a service under signed has its tasks' requests to that service signed as the task

    A task's porelo-mcp asks the task's own daemon socket to sign each request it sends a service its project lists
    under signed, and the service verifies who wrote with porelod's VerifySignature on the person's socket.
    porelod signs with the task's key through the certificate the person's computer issued, in the namespace
    porelo-service-<service> alone, so the signature is never a commit's, a message's or another service's. Only a
    project whose file lists a service has the method on its tasks' sockets, and only for that service.

    Background:
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"

    Scenario: a certified task's request is signed as the task for a listed service, and the verifier names it
        Given a project called "planned" of class "guarded" whose project file also says:
            """
            signed: [ledger]
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        # The project as an organization places it, naming the one key that may certify its tasks, as a start
        # through the daemon with certify asks of it.
        When a script runs:
            """
            work=~/planned/.git/person; mkdir -p "$work"
            ssh-keygen -q -t ed25519 -N '' -C person -f "$work/person"
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            mkdir -p "$places"
            ln -sfnT ~/planned "$places/planned.git"
            python3 - "$work/person.pub" "$places/planned.json" <<'PY'
            import json, sys
            key = " ".join(open(sys.argv[1]).read().split()[:2])
            json.dump({"project": "planned", "revision": "c0", "address": "https://forge.example/planned.git",
                       "fetch_from": None, "homeserver": None, "room": None,
                       "signing_keys": [{"login": "person", "role": "member", "key": key, "valid_from": "2000-01-01",
                                         "valid_until": "2999-01-01", "revoked_since": None}]},
                      open(sys.argv[2], "w"))
            PY
            cat > "$work/start.py" <<'PY'
            import datetime, json, os, subprocess, sys
            task, work = sys.argv[1], sys.argv[2]
            def call(method, parameters, more=False):
                message = {"method": "org.fuin.porelo.Tasks1." + method, "parameters": parameters}
                if more:
                    message["more"] = True
                connection = subprocess.Popen(["porelo", "daemon", "connect"], stdin=subprocess.PIPE,
                                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                connection.stdin.write(json.dumps(message).encode() + b"\0")
                connection.stdin.flush()
                return connection
            def replies(connection):
                buffer = b""
                while True:
                    byte = connection.stdout.read(1)
                    if not byte:
                        return
                    if byte == b"\0":
                        yield json.loads(buffer)
                        buffer = b""
                    else:
                        buffer += byte
            def sign(asked):
                public = os.path.join(work, task + ".pub")
                open(public, "w").write(asked["key"] + "\n")
                end = datetime.datetime.fromisoformat(asked["valid_before"].replace("Z", "+00:00"))
                now = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(seconds=60)
                subprocess.run(["ssh-keygen", "-q", "-s", os.path.join(work, "person"), "-I", asked["key_id"],
                                "-n", asked["principal"],
                                "-V", now.strftime("%Y%m%d%H%M%SZ") + ":" + end.strftime("%Y%m%d%H%M%SZ"), public],
                               check=True)
                return open(os.path.join(work, task + "-cert.pub")).read().strip()
            start = call("Start", {"task": task, "project": "planned", "agent": "stub", "repository": "planned",
                                   "clearance": "deny", "mode": "AGENT", "certify": True}, more=True)
            for reply in replies(start):
                parameters = reply.get("parameters", {})
                if "error" in reply:
                    print("error:", json.dumps(reply))
                if "certify" in parameters:
                    wanted = parameters["certify"]
                    answered = next(replies(call("Certify", {"start": wanted["start"],
                                                             "certificate": sign(wanted)})))
                    print("certify answered:", "error" not in answered)
                if not reply.get("continues"):
                    print("exit code:", parameters.get("exitCode"))
                    break
            start.terminate()
            PY
            cat > "$work/sign.py" <<'PY'
            import base64, glob, json, os, socket, subprocess, sys
            container, form = sys.argv[1], sys.argv[2].encode()
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", container + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            def ask(method, parameters):
                with socket.socket(socket.AF_UNIX) as connection:
                    connection.connect(sockets[0])
                    connection.sendall(json.dumps({"method": method, "parameters": parameters}).encode() + b"\0")
                    buffer = b""
                    while not buffer.endswith(b"\0"):
                        read = connection.recv(65536)
                        if not read:
                            return {"error": "closed"}
                        buffer += read
                    return json.loads(buffer[:-1])
            described = ask("org.varlink.service.GetInterfaceDescription", {"interface": "org.fuin.porelo.Tasks1"})
            print("described:", "method SignFor(" in described["parameters"]["description"])
            # The label, its zero byte, then a field as porelo-mcp writes one.
            request = b"porelo-service-ledger-task-request-1\0" + len(form).to_bytes(4, "big") + form
            open(sys.argv[3] + "/form", "wb").write(request)
            answer = ask("org.fuin.porelo.Tasks1.SignFor", {"service": "ledger", "bytes": base64.b64encode(request).decode()})
            if "error" in answer:
                print("error:", answer["error"])
            else:
                print("principal:", answer["parameters"]["principal"])
                open(sys.argv[3] + "/form.sig", "w").write(answer["parameters"]["signature"])
            other = ask("org.fuin.porelo.Tasks1.SignFor", {"service": "ledger", "bytes": base64.b64encode(b"tree 1\n").decode()})
            print("other bytes:", other.get("error"), json.dumps(other.get("parameters")))
            unlisted = ask("org.fuin.porelo.Tasks1.SignFor", {"service": "other", "bytes": base64.b64encode(request).decode()})
            print("unlisted service:", unlisted.get("error"), json.dumps(unlisted.get("parameters")))
            PY
            """
        Then it exits zero
        When a script runs:
            """
            timeout 900 python3 ~/planned/.git/person/start.py signed ~/planned/.git/person
            """
        Then its output contains "certify answered: True"
        And its output contains "exit code: 0"
        When a script runs:
            """
            work=~/planned/.git/person
            timeout 60 python3 "$work/sign.py" porelo-planned_signed POST "$work"
            printf 'task:planned:signed cert-authority,namespaces="porelo-service-ledger,git,porelo-message" %s\n' \
                "$(cut -d' ' -f1-2 "$work/person.pub")" > "$work/allowed"
            for ns in porelo-service-ledger porelo-service-other git porelo-message; do
                ssh-keygen -Y verify -f "$work/allowed" -I task:planned:signed -n "$ns" -s "$work/form.sig" \
                    < "$work/form" >/dev/null 2>&1 && echo "verified in $ns" || echo "refused in $ns"
            done
            cat > "$work/verify.py" <<'PY'
            import base64, json, os, subprocess, sys
            work = sys.argv[1]
            form = open(work + "/form", "rb").read()
            signature = "".join(l for l in open(work + "/form.sig").read().splitlines() if "-----" not in l)
            def ask(method, parameters):
                connection = subprocess.run(["porelo", "daemon", "connect"], stdout=subprocess.PIPE,
                                            stderr=subprocess.DEVNULL,
                                            input=json.dumps({"method": "org.fuin.porelo.Tasks1." + method,
                                                              "parameters": parameters}).encode() + b"\0")
                return json.loads(connection.stdout.split(b"\0")[0])
            def verify(what, bytes, project, service="ledger"):
                answer = ask("VerifySignature", {"service": service, "project": project, "signature": signature,
                                                 "bytes": base64.b64encode(bytes).decode()})
                said = answer.get("parameters", {})
                print(what + ":", answer.get("error", "").split(".")[-1], said.get("reason", ""), said.get("task", ""))
            verify("its own", form, "planned")
            verify("another project", form, "unplanned")
            verify("a changed byte", form[:-1] + bytes([form[-1] ^ 1]), "planned")
            verify("an unlisted service", form, "planned", "other")
            print("never offered:", "VerifySignature" in ask("McpMethods", {})["parameters"]["never"])
            place = os.path.join(os.environ.get("XDG_STATE_HOME", os.path.expanduser("~/.local/state")),
                                 "porelo/organization-projects/planned.json")
            kept = open(place).read()
            open(place, "w").write("{ not a listing")
            verify("an unreadable listing", form, "planned")
            open(place, "w").write(kept)
            PY
            timeout 60 python3 "$work/verify.py" "$work"
            """
        Then its output contains "sockets: 1"
        And its output contains "described: True"
        And its output contains "principal: task:planned:signed"
        And its output contains "verified in porelo-service-ledger"
        And its output contains "refused in porelo-service-other"
        And its output contains "refused in git"
        And its output contains "refused in porelo-message"
        And its output contains "other bytes: org.varlink.service.InvalidParameter"
        And its output contains "unlisted service: org.fuin.porelo.Tasks1.ServiceNotSigned"
        And its output contains "its own:   signed"
        And its output contains "another project: SignatureRefused wrongPrincipal"
        And its output contains "a changed byte: SignatureRefused notVerified"
        And its output contains "an unlisted service: ServiceNotSigned"
        And its output contains "never offered: True"
        And its output contains "an unreadable listing: CheckImpossible listingUnreadable"
        And its output does not contain "BEGIN OPENSSH PRIVATE KEY"
        When a script runs:
            """
            porelo task remove porelo-planned_signed --force >/dev/null 2>&1
            places="${XDG_STATE_HOME:-$HOME/.local/state}/porelo/organization-projects"
            rm -f "$places/planned.json" "$places/planned.git"
            true
            """

    Scenario: a task of a project whose file lists no service under signed has no such method on its socket
        Given a project called "unplanned" of class "guarded" whose project file also says:
            """
            limits:
              reports: 1
            mcp:
              methods: ["List", "Report"]
              agents:
                stub:
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "plain" is started in "unplanned" through the daemon for the stub agent with the rights "report" and left running
        And a script runs:
            """
            python3 - porelo-unplanned_plain <<'PY'
            import base64, glob, json, os, socket, subprocess, sys
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", sys.argv[1] + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            def ask(method, parameters):
                with socket.socket(socket.AF_UNIX) as connection:
                    connection.connect(sockets[0])
                    connection.sendall(json.dumps({"method": method, "parameters": parameters}).encode() + b"\0")
                    buffer = b""
                    while not buffer.endswith(b"\0"):
                        read = connection.recv(65536)
                        if not read:
                            return {"error": "closed"}
                        buffer += read
                    return json.loads(buffer[:-1])
            described = ask("org.varlink.service.GetInterfaceDescription", {"interface": "org.fuin.porelo.Tasks1"})
            print("described:", "method SignFor(" in described["parameters"]["description"])
            request = b"porelo-service-ledger-task-request-1\0"
            print("answer:", ask("org.fuin.porelo.Tasks1.SignFor",
                                 {"service": "ledger", "bytes": base64.b64encode(request).decode()}).get("error"))
            PY
            """
        Then its output contains "sockets: 1"
        And its output contains "described: False"
        And its output contains "answer: org.varlink.service.MethodNotFound"

    Scenario: a project that lists a service under signed and has no mcp section signs for it and refuses List
        Given a project called "signing" of class "guarded" whose project file also says:
            """
            signed: [ledger]
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "plain" is started in "signing" through the daemon for the stub agent and left running
        And a script runs:
            """
            python3 - porelo-signing_plain <<'PY'
            import base64, glob, json, os, socket, subprocess, sys
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", sys.argv[1] + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            def ask(method, parameters):
                with socket.socket(socket.AF_UNIX) as connection:
                    connection.connect(sockets[0])
                    connection.sendall(json.dumps({"method": method, "parameters": parameters}).encode() + b"\0")
                    buffer = b""
                    while not buffer.endswith(b"\0"):
                        read = connection.recv(65536)
                        if not read:
                            return {"error": "closed"}
                        buffer += read
                    return json.loads(buffer[:-1])
            described = ask("org.varlink.service.GetInterfaceDescription", {"interface": "org.fuin.porelo.Tasks1"})
            description = described["parameters"]["description"]
            print("described:", "method SignFor(" in description)
            print("list asked:", ask("org.fuin.porelo.Tasks1.List", {}).get("error"))
            request = b"porelo-service-ledger-task-request-1\0"
            answered = ask("org.fuin.porelo.Tasks1.SignFor",
                           {"service": "ledger", "bytes": base64.b64encode(request).decode()}).get("error")
            print("sign answered as missing:", answered == "org.varlink.service.MethodNotFound")
            PY
            """
        Then its output contains "sockets: 1"
        And its output contains "described: True"
        And its output contains "list asked: org.varlink.service.MethodNotFound"
        And its output contains "sign answered as missing: False"
