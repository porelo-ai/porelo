@slow
Feature: A task's order read from the project's issue tracker

    A start that names an issue with --issue reads it on the host, through the adapter of the instance the project file
    names under issues, with the person's credential found by what the use needs. The task is given the issue's text as
    /run/porelo/given/issue.md and never holds the token. The tracker here is the stub adapter, which answers from a file
    the scenario writes and accepts only the token the credentials lend. The issue's text passes the message filter
    as a review comment in prose does.

    Scenario: a task is given the issue it was started with, and an issue that cannot be read starts none
        Given the suite runs as an unprivileged user
        And the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "anthropic" of kind "api-key"
        And the credentials hold the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "tracker-token" for the instance "stub-forge@https://forge.example/" of kind "token"
        When a script runs:
            """
            test -x ~/.local/share/porelo/adapters/stub-forge/adapter && echo "stub reader installed"
            cat > ~/issue-answers.py <<'EOF'
            import base64, json, os, sys
            token = sys.stdin.read().strip()
            issue = {"reference": "T-1", "url": "https://forge.example/acme/issued/issues/1", "title": "MARKER-issue Read the order",
                     "body": "echo marker, and the tracker echoed " + token + "\n", "state": "open", "transitions": [],
                     "labels": ["core"], "assignees": [], "fields": {}, "children": [], "blockedBy": [], "version": "v1",
                     "updated": "2026-01-01T00:00:00Z", "fieldsSet": {}, "scope": "https://forge.example/acme/issued"}
            # An issue the message filter flags: a long encoded payload in its body.
            flagged = dict(issue, reference="T-2", url="https://forge.example/acme/issued/issues/2",
                           body=base64.b64encode(("echo marker " * 40).encode()).decode() + "\n")
            path = os.path.expanduser("~/.local/share/porelo/adapters/stub-forge/answers.json")
            with open(path, "w") as out:
                json.dump({"token": token, "heads": {}, "issues": {"T-1": issue, "T-2": flagged}}, out)
            print("answers written")
            EOF
            # The token in no line of the task, the starts or Porelo's state: the scan reads it on standard input.
            cat > ~/issue-scan.sh <<'EOF'
            podman exec --user agent porelo-issued_issued sh -c 'env; cat /run/porelo/given/*' > ~/issue-task.txt 2>&1 < /dev/null
            grep -rlF -f - ~/issue-task.txt ~/issue-start.txt ~/.local/state/porelo "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/porelo" \
                > ~/issue-hits.txt 2>/dev/null
            echo "token in the task: $(grep -c 'issue-task.txt' ~/issue-hits.txt)"
            echo "token in a log: $(grep -vc 'issue-task.txt' ~/issue-hits.txt)"
            porelo task remove porelo-issued_issued --force > /dev/null 2>&1
            rm -f ~/.local/share/porelo/adapters/stub-forge/answers.json ~/issue-start.txt ~/issue-task.txt ~/issue-hits.txt \
                ~/issue-answers.py ~/issue-scan.sh
            EOF
            """
        Then its output contains "stub reader installed"
        When a script runs "python3 -I ~/issue-answers.py" with the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" on standard input
        Then its output contains "answers written"
        Given an online project called "issued" pushing to a repository of its own, whose project file also says:
            """
            issues:
              adapter: "stub-forge"
              address: https://forge.example/
              scope: "https://forge.example/acme/issued"
            """
        When a script runs:
            """
            start() { timeout 600 porelo task start "$1" -p issued -r issued --agent stub --attach shell --detach --clearance deny --issue "$2" 2>&1; }
            start issued T-1 > ~/issue-start.txt; echo "start exit $?"
            podman exec --user agent porelo-issued_issued cat /run/porelo/given/issue.md
            # An issue the message filter withholds, screened as a review comment in prose is.
            start flagged T-2; echo "flagged exit $?"
            podman container exists porelo-issued_flagged 2>/dev/null || echo "no task for a withheld issue"
            # A reference the tracker does not know.
            start unknown T-404; echo "unknown exit $?"
            podman container exists porelo-issued_unknown 2>/dev/null || echo "no task for an unknown issue"
            # An adapter that serves no issues: the project file names the ecosystem stub for a moment.
            file="${XDG_CONFIG_HOME:-$HOME/.config}/porelo/projects/issued/project.yml"
            sed -i 's/adapter: "stub-forge"/adapter: "stub-ecosystem"/' "$file"
            start unread T-1; echo "unread exit $?"
            sed -i 's/adapter: "stub-ecosystem"/adapter: "stub-forge"/' "$file"
            podman container exists porelo-issued_unread 2>/dev/null || echo "no task for an adapter without issues"
            # No credential for the tracker.
            porelo credentials forget tracker-token >/dev/null 2>&1 || echo "credential not removed"
            start uncredited T-1; echo "uncredited exit $?"
            podman container exists porelo-issued_uncredited 2>/dev/null || echo "no task without a credential"
            cat ~/issue-start.txt
            """
        Then its output contains "start exit 0"
        And its output contains "# MARKER-issue Read the order"
        And its output contains "echo marker, and the tracker echoed [token]"
        And its output contains "the message filter withheld issue T-2 by its rule ENCODING/"
        And its output contains "flagged exit 65"
        And its output contains "no task for a withheld issue"
        And its output contains "does not know issue T-404 (NoSuchIssue)"
        And its output contains "unknown exit 69"
        And its output contains "no task for an unknown issue"
        And its output contains "offers no issues service"
        And its output contains "unread exit 69"
        And its output contains "no task for an adapter without issues"
        And its output does not contain "credential not removed"
        And its output contains "no credential reads the issues at stub-forge@https://forge.example/"
        And its output contains "uncredited exit 69"
        And its output contains "no task without a credential"
        And its output does not contain the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL"
        When a script runs "sh ~/issue-scan.sh" with the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" on standard input
        Then its output contains "token in the task: 0"
        And its output contains "token in a log: 0"
