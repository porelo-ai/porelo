# Reads porelo's printed form: the note under the task list's table; that no row lists the container is a --json field.
Feature: A task is what Porelo made

    Anything that runs as the account can start a container with any name and any label. So a container is a task
    only when its id is the one Porelo recorded when it created it - 2026-10-04: "Porelo must not pick
    running containers by their name. Anybody could start such a container and Porelo would think it is its own."

    Scenario: a container named and labelled like a task is no task, and nothing is done to it
        # Any image the machine already holds will do; what matters is the name and the labels it is given.
        When a script runs "podman rm -f porelo-forged_task >/dev/null 2>&1; podman run -d --name porelo-forged_task --label org.fuin.porelo.project=forged --label org.fuin.porelo.class=guarded --label org.fuin.porelo.security-class=guarded --entrypoint sleep $(podman images --format '{{.Repository}}:{{.Tag}}' | grep -v '<none>' | head -1) 600 >/dev/null && echo started"
        Then it exits zero
        And its output contains "started"
        # Not a row of the table, but named under it as what it is: decided on 2026-10-10, so that "No tasks" never hides a
        # container whose removal removes what is in it.
        When a script runs "porelo task list"
        Then its output contains "not listed: porelo-forged_task"
        And its output contains "no container id"
        When a script runs "porelo task list --json"
        Then its JSON answer has no entry in "tasks" whose "name" is "porelo-forged_task"
        When a script runs "porelo task stop porelo-forged_task"
        Then it exits non-zero
        When a script runs "podman ps --format '{{.Names}}' | grep -c '^porelo-forged_task$'"
        Then its output contains "1"
        When a script runs "podman rm -f porelo-forged_task >/dev/null && echo gone"
        Then it exits zero
        And its output contains "gone"
