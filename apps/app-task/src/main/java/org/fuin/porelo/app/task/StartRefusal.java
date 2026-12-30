package org.fuin.porelo.app.task;

/**
 * Why a start ended without a task, each with the exit code the start answers: the one place that
 * code is written. The lines a person reads for one are made by {@link StartLines}.
 */
public enum StartRefusal {

    /** The options, names or values given cannot go together or are not allowed. */
    WRONG_USE(64),

    /** This machine is not set up for tasks yet. */
    NOT_SET_UP(69),

    /** The project file cannot be read, or the project refuses the start. */
    PROJECT_REFUSED(2),

    /** A new task on a host needs central's newest main, and this machine's copy is behind it. */
    CENTRAL_BEHIND(69),

    /** The repository's own settings or its image cannot be used for this start. */
    SETTINGS_REFUSED(64),

    /**
     * The agent, provider or model asked for cannot run this start; answers 2. An agent that cannot
     * be had while a task is brought back or a new start's credentials are checked is {@link
     * #CREDENTIAL_REFUSED}, which answers 69; the model check of those credentials is this one.
     */
    AGENT_REFUSED(2),

    /**
     * This machine's container runtime, podman, OpenSSH or commit hooks are below what a task
     * needs, its runtime cannot start a stopped task again, it lacks a role the start needs, or it
     * cannot run a task under the runtime its project names.
     */
    MACHINE_UNSUPPORTED(69),

    /** The project's tool repositories cannot be matched to a credential or set up. */
    TOOL_SETTINGS_REFUSED(69),

    /** Another task already holds the container's name. */
    NAME_TAKEN(64),

    /** A task of the project has or had the caller's key, and none is made. */
    CALLER_KEY_USED(65),

    /** The project's stock holds no certified key of the start's purpose, and none is made. */
    NO_CERTIFIED_KEY(69),

    /**
     * The project's stock holds keys of the start's purpose, none released for the repository the
     * start is on or for reading the whole project, and none is made.
     */
    NOT_RELEASED(69),

    /** What an earlier start left behind under the name could not be deleted. */
    LEFTOVER_NOT_DELETED(70),

    /** The vault is shut and the start needs it open. */
    VAULT_LOCKED(69),

    /** The vault is shut and the task's messages or its shell are not allowed without it. */
    VAULT_NEEDED(77),

    /** The agent's provider needs a sign-in before the start can go on. */
    SIGN_IN_NEEDED(69),

    /** The task is running, or its agent's run still goes. */
    TASK_RUNNING(65),

    /** The task was made another way than this start asks, and stays so. */
    TASK_KEPT_AS_MADE(64),

    /** The task belongs to another project than the one this start names. */
    TASK_OF_ANOTHER_PROJECT(64),

    /** What the task may do, as it recorded it, breaks a rule of Porelo's own. */
    PARTS_BROKEN(64),

    /** This start's parts or place are not the ones the task recorded, or there is no record. */
    RIGHTS_CHANGED(69),

    /** What the task's last run left could not be kept, so it was not started. */
    LAST_RUN_NOT_KEPT(70),

    /** The task's last run ended just now and how cannot be read yet. */
    LAST_RUN_JUST_ENDED(75),

    /** The task's workspace could not be moved to the place its run begins at. */
    RUN_PLACE_NOT_REACHED(69),

    /**
     * The account's unattended starts are held, as after a restart of the host, until the person
     * says Go on; nothing was made, and the start may be made again once they are let go.
     */
    STARTS_HELD(75),

    /**
     * The person's memory bound on this host leaves too little free for a task with its agent at
     * rest, or how much it leaves cannot be read; nothing was made, and the start may be made again
     * once a task was stopped.
     */
    MEMORY_SHORT(75),

    /** The machine restarted since the task ran, and it cannot come back whole. */
    TASK_PREDATES_RESTART(69),

    /** The task's helpers did not all come up, so it was not brought back. */
    HELPERS_NOT_UP(70),

    /**
     * A credential the task needs is not there, cannot be brokered or bought, or goes nowhere; also
     * an agent that cannot be had while a task is brought back or a new start's credentials are
     * checked. Answers 69, where the same agent elsewhere in a start is {@link #AGENT_REFUSED},
     * which answers 2.
     */
    CREDENTIAL_REFUSED(69),

    /** This machine has never met the host the repository is at. */
    HOST_NEVER_MET(69),

    /** The repository's upstream cannot be read, and no mirror stands in for it. */
    UPSTREAM_UNREADABLE(69),

    /** No agent is installed to attach to or to run the prompt. */
    AGENT_MISSING(69),

    /** The task's agent cannot be chosen, asked or built. */
    AGENT_UNAVAILABLE(69),

    /** Another task of this machine works on the task's branch. */
    BRANCH_TAKEN(64),

    /** A repository the task's checkout is made of cannot take part. */
    SOURCES_REFUSED(65),

    /**
     * The start chose online and cannot be: outside {@code default}, with no central address, or
     * beside an option it cannot go with; or a file chose a class for a repository of {@code
     * default}, which only a start does. Nothing was made.
     */
    ONLINE_REFUSED(64),

    /** The new checkout cannot be made at its place. */
    CHECKOUT_REFUSED(64),

    /** Earlier work under the task's name waits at its gate. */
    EARLIER_WORK(65),

    /** The landed work the start pins is another commit by now; nothing was made. */
    LANDED_MOVED(65),

    /** The pull request the task would go on in is merged or closed; nothing was made. */
    PULL_REQUEST_ENDED(65),

    /** The branch of the pull request the task would go on in left its head; nothing was made. */
    PULL_REQUEST_MOVED(65),

    /** What the task would be given holds a secret. */
    SECRETS_FOUND(65),

    /** The task needs its gate, and the gate did not open. */
    GATE_NOT_OPEN(69),

    /** The task cannot take part in its project's conversations. */
    CONVERSATIONS_UNREACHABLE(69),

    /** No repository the task was to read could be read. */
    NOTHING_TO_READ(69),

    /** The Porelo host refused the task. */
    HOST_REFUSED(65),

    /** The Porelo host's helper could not be run. */
    HOST_UNREACHABLE(69),

    /** The task would run without a certificate, and that is not allowed here. */
    CERTIFICATION_REFUSED(65),

    /** The certificates the task is handed cannot be read or placed. */
    CERTIFICATES_REFUSED(70),

    /** The credential broker the task asked for did not come up. */
    BROKER_DOWN(70),

    /** The task's MCP endpoint needs something this machine does not have or reach. */
    MCP_MISSING(69),

    /** The task's MCP endpoint did not come up. */
    MCP_FAILED(70),

    /** The session end chosen for the task cannot be recorded. */
    PROFILE_NOT_KEPT(70),

    /** A command the start ran failed. */
    COMMAND_FAILED(70),

    /** A file or helper the task needs could not be set up. */
    SETUP_FAILED(70),

    /** The start failed for a reason nothing else names. */
    START_FAILED(70),

    /** Somebody ended the start while it was under way, by its id. */
    START_STOPPED(70),

    /** The task was started without a prompt, so its agent has nothing to run. */
    NO_PROMPT(2),

    /** The agent's binary in the task cannot be trusted or checked. */
    BINARY_REFUSED(70),

    /** The run could not begin: its log could not be emptied. */
    RUN_NOT_BEGUN(70),

    /** The task was started with an effort its agent no longer takes. */
    EFFORT_GONE(64),

    /** The task's container is gone, so there is nothing to bring back. */
    CONTAINER_GONE(69),

    /**
     * A probe from inside the task, as its agent's user, reached what its network block must keep
     * out; no agent's session came up, and the line names what was reached.
     */
    NETWORK_BLOCK_OPEN(69),

    /**
     * A probe from inside the task could not show its network block holding: a tool was missing, it
     * ran out of time, its answer could not be read, or its listener or the way to the host was not
     * shown. No agent's session came up, and the line says why.
     */
    NETWORK_BLOCK_UNREADABLE(69),

    /**
     * The egress rules loaded in the task's network namespace are not the ones its start prepared,
     * or could not be compared with them: the task is stopped and kept, no agent's session came up,
     * and each line names one difference.
     */
    EGRESS_RULES_DIFFER(70),

    /**
     * The organization's project refused the start; the daemon answers with the organization's own
     * code beside it (65 a refused state, 66 not opened, 69 it cannot say, 78 no conversation), and
     * its line names the organization's word.
     */
    ORGANIZATION_REFUSED(69),

    /** The task's record or the runtime's listing of it could not be read. */
    RECORD_UNREADABLE(69),

    /**
     * The message filter withheld a given file, so the start is refused before anything is made.
     */
    GIVEN_WITHHELD(65),

    /**
     * A given file could not be screened: the message filter could not judge it or could not be
     * reached, so the start is refused before anything is made.
     */
    GIVEN_UNSCREENED(69),

    /**
     * The message filter is being taken out of this machine, so no task starts whose messages it
     * would screen; nothing was made, and the start may be made again once the removal ended.
     */
    FILTER_BEING_TAKEN_OUT(75),

    /**
     * The host's forge is being taken out, so no task starts that would hold a forge token for it;
     * nothing was made, and the start may be made again once the removal ended.
     */
    FORGE_BEING_TAKEN_OUT(75),

    /**
     * gVisor is being taken out, so no task starts that runs under it; nothing was made, and the
     * start may be made again once the removal ended and gVisor is installed again.
     */
    GVISOR_BEING_TAKEN_OUT(75),

    /**
     * A part of the installation the task's conversation needs is being taken out, so the task was
     * not enrolled in it; the start may be made again once the removal ended.
     */
    CONVERSATION_BEING_TAKEN_OUT(75),

    /**
     * The checkout already has tasks of the project and nobody said which to go into, so nothing
     * was started; each is named, to be started or attached by name.
     */
    TASK_NOT_CHOSEN(75),

    /**
     * A start on a host under {@code --json} did not answer one started or refusal object alone, so
     * what it did cannot be told; its line names the host's exit code.
     */
    HOST_ANSWER_UNREADABLE(69),

    /** The host asked for a certificate this machine does not give, so nothing was certified. */
    HOST_NOT_CERTIFIED(65),

    /**
     * The host showed another ssh host key than the organization's card of it pins; nothing was
     * trusted and nothing started.
     */
    HOST_KEY_MISMATCH(77);

    private final int exitCode;

    StartRefusal(final int exitCode) {
        this.exitCode = exitCode;
    }

    /**
     * The exit code a start answers for this reason.
     *
     * @return The code, never {@code 0}.
     */
    public int exitCode() {
        return exitCode;
    }

    /**
     * The contract's word for this reason: its name in lower case.
     *
     * @return The word.
     */
    public String word() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
