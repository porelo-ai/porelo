# Reads porelo's printed form: the start's refusal.
@slow @long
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
            tools:
              ledger:
                tools: [getPage, setTitle]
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
            { daemon_python; cat <<'PY'; } > "$work/start.py"
            import datetime, subprocess, sys
            task, work = sys.argv[1], sys.argv[2]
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
            for event, reply in daemon_stream("TaskControl/Start", {
                    "task": task, "project": "planned", "agent": "stub", "repository": "planned",
                    "clearance": "deny", "mode": "AGENT", "certify": True,
                    "toolGrants": [{"service": "ledger", "tools": ["getPage"]}]}):
                if event == "error":
                    print("error:", json.dumps(reply))
                if "certify" in reply:
                    wanted = reply["certify"]
                    answered = daemon_ask("TaskCertificates/Certify", {"start": wanted["start"],
                                                                       "certificate": sign(wanted)})
                    print("certify answered:", "error" not in answered)
                if event != "more":
                    print("exit code:", reply.get("exitCode"))
            PY
            { daemon_python; cat <<'PY'; } > "$work/sign.py"
            import base64, glob, subprocess, sys
            container, form = sys.argv[1], sys.argv[2].encode()
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", container + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            print("described:", "/TaskCertificates/SignFor" in daemon_paths(at=sockets[0]))
            # The label, its zero byte, then a field as porelo-mcp writes one.
            request = b"porelo-service-ledger-task-request-1\0" + len(form).to_bytes(4, "big") + form
            open(sys.argv[3] + "/form", "wb").write(request)
            def sign_for(service, asked):
                return daemon_ask("TaskCertificates/SignFor",
                                  {"service": service, "bytes": base64.b64encode(asked).decode()}, at=sockets[0])
            answer = sign_for("ledger", request)
            if "error" in answer:
                print("error:", answer["error"])
            else:
                print("principal:", answer["principal"])
                open(sys.argv[3] + "/form.sig", "w").write(answer["signature"])
            other = sign_for("ledger", b"tree 1\n")
            print("other bytes:", other.get("error"), json.dumps(other.get("parameters")))
            may = daemon_ask("TaskCertificates/ToolsGranted", {"service": "ledger", "operations": [
                {"name": name, "kind": "tool"} for name in ("getPage", "setTitle", "dropPage")]}, at=sockets[0])
            print("may call:", [each["name"] for each in may.get("granted", [])], may.get("error", ""))
            unlisted = sign_for("other", request)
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
            { daemon_python; cat <<'PY'; } > "$work/verify.py"
            import base64, sys
            work = sys.argv[1]
            form = open(work + "/form", "rb").read()
            signature = "".join(l for l in open(work + "/form.sig").read().splitlines() if "-----" not in l)
            def verify(what, bytes, project, service="ledger"):
                answer = daemon_ask("TaskCertificates/VerifySignature", {
                    "service": service, "project": project, "signature": signature, "kind": "none",
                    "bytes": base64.b64encode(bytes).decode()})
                print(what + ":", answer.get("error", ""), answer.get("parameters", {}).get("reason", ""),
                      answer.get("task", ""))
            verify("its own", form, "planned")
            verify("another project", form, "unplanned")
            verify("a changed byte", form[:-1] + bytes([form[-1] ^ 1]), "planned")
            verify("an unlisted service", form, "planned", "other")
            def call(what, kind, operation=None):
                asked = {"service": "ledger", "project": "planned", "signature": signature, "kind": kind,
                         "bytes": base64.b64encode(form).decode()}
                if operation:
                    asked["operation"] = operation
                answer = daemon_ask("TaskCertificates/VerifySignature", asked)
                print(what + ":", answer.get("error", "granted to " + str(answer.get("task"))))
            call("the tool it took", "tool", "getPage")
            call("a tool the file alone releases", "tool", "setTitle")
            call("a resource", "resource", "getPage")
            file = os.path.expanduser("~/planned/project.yml")
            whole = open(file).read()
            open(file, "w").write(whole.replace("tools: [getPage, setTitle]", "tools: [setTitle]"))
            call("the tool once the file releases it no longer", "tool", "getPage")
            open(file, "w").write(whole)
            print("never offered:", "VerifySignature" in daemon_ask("Machine/McpMethods", {})["never"])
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
        And its output contains "may call: ['getPage']"
        And its output contains "the tool it took: granted to signed"
        And its output contains "a tool the file alone releases: ToolNotGranted"
        And its output contains "a resource: ToolNotGranted"
        And its output contains "the tool once the file releases it no longer: ToolNotGranted"
        And its output contains "refused in git"
        And its output contains "refused in porelo-message"
        And its output contains "other bytes: InvalidParameter"
        And its output contains "unlisted service: ServiceNotSigned"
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
            { daemon_python; cat <<'PY'; } | python3 - porelo-unplanned_plain
            import base64, glob, subprocess, sys
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", sys.argv[1] + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            print("described:", "/TaskCertificates/SignFor" in daemon_paths(at=sockets[0]))
            request = b"porelo-service-ledger-task-request-1\0"
            print("answer:", daemon_ask("TaskCertificates/SignFor",
                                        {"service": "ledger", "bytes": base64.b64encode(request).decode()},
                                        at=sockets[0]).get("error"))
            PY
            """
        Then its output contains "sockets: 1"
        And its output contains "described: False"
        And its output contains "answer: MethodNotFound"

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
            { daemon_python; cat <<'PY'; } | python3 - porelo-signing_plain
            import base64, glob, subprocess, sys
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            sockets = glob.glob(os.path.join(runtime, "**", sys.argv[1] + ".daemon.sock"), recursive=True)
            print("sockets:", len(sockets))
            if not sockets:
                sys.exit(subprocess.run(["podman", "ps", "-a", "--filter", "name=" + sys.argv[1]]).returncode or 1)
            print("described:", "/TaskCertificates/SignFor" in daemon_paths(at=sockets[0]))
            print("list asked:", daemon_ask("TaskControl/List", {}, at=sockets[0]).get("error"))
            request = b"porelo-service-ledger-task-request-1\0"
            answered = daemon_ask("TaskCertificates/SignFor",
                                  {"service": "ledger", "bytes": base64.b64encode(request).decode()},
                                  at=sockets[0]).get("error")
            print("sign answered as missing:", answered == "MethodNotFound")
            PY
            """
        Then its output contains "sockets: 1"
        And its output contains "described: True"
        And its output contains "list asked: MethodNotFound"
        And its output contains "sign answered as missing: False"

    # What a task may call of a listed service is what its start took of what the project file releases.
    Scenario: a start takes one of the tools a file releases, and neither it nor a task it starts gets another
        Given a project called "granting" of class "guarded" whose project file also says:
            """
            signed: [ledger, silent]
            tools:
              ledger:
                tools: [getPage, listPages]
                patterns: ["set.*"]
                access: read
            mcp:
              methods: ["Start", "List"]
              agents:
                stub:
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a script runs:
            """
            for asked in "--grant-tool ledger=deletePage" "--grant-pattern ledger=.*" "--grant-access ledger=write" \
                "--grant-tool silent=getPage" "--grant-tool other=getPage"; do
                timeout 300 porelo task start refused --project granting -r granting --agent stub --detach --clearance deny $asked 2>&1 </dev/null
                echo "exit of $asked: $?"
            done
            podman ps -a --format '{{.Names}}' | grep refused || echo "no container was made"
            """
        Then its output contains "StartRuleBroken: toolNotReleased (ledger tools deletePage)"
        And its output contains "StartRuleBroken: toolNotReleased (ledger patterns .*)"
        And its output contains "StartRuleBroken: toolNotReleased (ledger access write)"
        And its output contains "StartRuleBroken: toolNotReleased (silent tools getPage)"
        And its output contains "StartRuleBroken: serverNotListed (other)"
        And its output contains "no container was made"
        # Its project offers an mcp endpoint, which a start on the command line cannot give.
        When a task called "whole" is started in "granting" through the daemon for the stub agent with the rights "push" and left running
        And a task called "narrow" is started in "granting" through the daemon for the stub agent and left running, its request also saying:
            """
            {"rights": ["push", "start"], "toolGrants": [{"service": "ledger", "tools": ["getPage"]}]}
            """
        And a script runs:
            """
            { daemon_python; cat <<'PY'; } | python3 -
            import glob
            def said(value):
                return json.dumps(value, sort_keys=True).replace('"', "")
            for row in daemon_ask("TaskControl/List", {})["tasks"]:
                if row["project"] == "granting":
                    print(row["task"], "may call", said(row["toolGrants"]))
            runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
            at = glob.glob(os.path.join(runtime, "**", "porelo-granting_narrow.daemon.sock"), recursive=True)[0]
            wider = daemon_ask("TaskControl/Start", {
                "task": "wider", "project": "granting", "repository": "granting", "agent": "stub", "prompt": "go",
                "minutes": 5, "mode": "UNATTENDED", "rights": ["push"],
                "toolGrants": [{"service": "ledger", "tools": ["listPages"]}]}, at=at)
            print("wider:", wider.get("error"), said(wider.get("parameters")))
            PY
            """
        Then its output contains "narrow may call [{service: ledger, tools: [getPage]}]"
        And its output contains "whole may call [{access: read, patterns: [set.*], service: ledger, tools: [getPage, listPages]}]"
        And its output contains "wider: StartRuleBroken {detail: toolGrants ledger tools listPages, rule: exceedsParent}"
