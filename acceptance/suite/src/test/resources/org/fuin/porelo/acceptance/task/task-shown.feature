@slow @long
Feature: A task shows its person a picture, and the person gets Porelo's copy

    A task whose project's `mcp.methods` names Show and whose `limits.shown` is above 0 calls Show with a file in its
    workspace. Porelo keeps its own copy only when the bytes are a picture: a PNG, JPEG, WebP or GIF as it is, an SVG
    only as cleaned from an allowlist. The person lists and saves the copies with `porelo task shown`; no task's
    endpoint carries Shown or ShownContent, so no task reads a picture another task showed. A task's numbers are
    never reused, its drafts outlive it, and `limits.shown: 2` keeps only the newest two: this run's PNG and SVG.

    Scenario: a guarded task shows a PNG and a cleaned SVG, an HTML file named .png is refused, and no task reads them
        Given the environment variable "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" is set
        And a vault of this scenario's own, unlocked with the passphrase "acceptance"
        And the vault holds the value of "PORELO_ACCEPTANCE_FAKE_CREDENTIAL" as "provider-a" of kind "api-key"
        And a project called "shows" of class "guarded" whose project file also says:
            """
            limits:
              shown: 2
            mcp:
              methods: ["List", "Show"]
              agents:
                stub:
              tasks: 2
              minutes: 5
            """
        And a daemon of this scenario's own
        And the scenario's vault is open to its daemon
        When a task called "looker" is started in "shows" through the daemon for the stub agent and left running
        And a task called "shower" is started in "shows" through the daemon for the stub agent and left running
        Then the own endpoint of the task "looker" offers "Show" and not "Shown, ShownContent"
        # A 1x1 PNG, an HTML page named .png, and an SVG with a script in it, written into the shower's workspace.
        When a script runs about the task:
            """
            put() { podman exec -i --user agent {task} sh -c "cat > /workspace/$1"; }
            printf '%s' 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==' | base64 -d | put dot.png
            printf '%s\n' '<!doctype html><html><body>not a picture</body></html>' | put page.png
            printf '%s\n' '<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><script>echo marker</script><rect width="10" height="10" fill="red"/></svg>' | put drawing.svg
            echo written
            """
        Then its output contains "written"
        When the task "shower" calls "Show" on its own endpoint with:
            """
            {"task": "{container}", "path": "dot.png"}
            """
        Then its output has a line matching '.*"number" *: *[0-9]+.*'
        When the task "shower" calls "Show" on its own endpoint with:
            """
            {"task": "{container}", "path": "page.png"}
            """
        Then its output contains "NotAPicture"
        When the task "shower" calls "Show" on its own endpoint with:
            """
            {"task": "{container}", "path": "drawing.svg"}
            """
        Then its output has a line matching '.*"number" *: *[0-9]+.*'
        When a script runs about the task:
            """
            saved=$(mktemp -d); t={task}
            porelo task shown "$t" --save "$saved"
            echo "png bytes $( [ "$(sha256sum < "$saved"/*.png)" = "$(podman exec --user agent "$t" cat /workspace/dot.png | sha256sum)" ] && echo identical || echo differ)"
            grep -q '<rect' "$saved"/*.svg && echo "svg keeps its rect"
            grep -q '<script' "$saved"/*.svg && echo "svg keeps its script"
            ls "$saved" | wc -l | sed 's/^/files saved: /'
            rm -rf "$saved"
            """
        Then its output contains "png bytes identical"
        And its output contains "svg keeps its rect"
        And its output does not contain "svg keeps its script"
        And its output contains "files saved: 2"
        And its output does not contain "page.png"
