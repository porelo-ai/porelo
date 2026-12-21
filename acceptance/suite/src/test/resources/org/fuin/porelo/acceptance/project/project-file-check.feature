Feature: A draft project file is checked against this machine before a person commits it

    What Porelo refuses anywhere blocks the commit, and what only this machine lacks warns. A transport's section
    that declares settings blocks the commit, as a start refuses it; an empty one is asked of the transport, when its
    describe offers the check.

    Scenario: an interface checks a draft, and a transport judges its own section
        Given a daemon of this scenario's own
        When a script runs:
            """
            scheme="checked$$"
            transports="${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/$scheme"
            mkdir -p -m 755 "$transports"
            adapter="$transports/adapter"
            # A transport of the scenario's own: it offers the check, refuses a tls_verify that is not on or off, and
            # warns otherwise.
            # Porelo hands every transport its limits line before the verb.
            printf '%s\n' '#!/bin/sh' \
                '[ "$1" = --limits ] && shift 2' \
                "[ \"\$1\" = describe ] && { echo '{\"adapter\":\"$scheme\",\"services\":[{\"name\":\"transport\",\"contract\":\"Transport\",\"version\":1,\"functions\":[\"send\",\"setup\",\"settings\"],\"credentialKinds\":[\"token\"]}],\"scheme\":\"$scheme\",\"lifecycle\":[\"setup\",\"settings\"]}'; exit 0; }" \
                '[ "$1" = settings ] || exit 64' \
                'if grep -q "\"maybe\"" ; then echo "{\"refused\":[\"tls_verify is on or off\"],\"warnings\":[]}";' \
                'else echo "{\"refused\":[],\"warnings\":[\"tls_verify off is for development only\"]}"; fi' > "$adapter"
            chmod +x "$adapter"
            check() {
                python3 -c 'import json,sys; print(json.dumps({"method":"org.fuin.porelo.Tasks1.CheckProjectFile","parameters":{"text":sys.stdin.read()}}), end="\0")' \
                    | timeout 60 porelo daemon connect | tr '\0' '\n' | head -1
            }
            draft() {
                printf '%s\n' 'project:' '  name: "drafted"' '  security_class: "guarded"' 'image:' '  from: "ubuntu:24.04"' \
                    'mail:' '  transports:' "    $scheme: $1"
            }
            draft '{tls_verify: maybe}' | check | grep -q "declares settings under 'mail.transports.$scheme'" \
                && echo "a declared setting blocks the commit"
            draft '{}' | check | grep -o "mail.transports.$scheme: tls_verify off is for development only" \
                && echo "a warning of its own warns"
            draft '{}' | check | grep -q '"refused":\[\]' && echo "and blocks nothing"
            rm -rf "$transports"
            """
        Then its output contains "a declared setting blocks the commit"
        And its output contains "a warning of its own warns"
        And its output contains "and blocks nothing"
