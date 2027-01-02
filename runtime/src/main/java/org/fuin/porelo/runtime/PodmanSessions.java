package org.fuin.porelo.runtime;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.Screen;
import org.fuin.porelo.runtime.container.SessionState;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.fuin.porelo.runtime.container.Terminal;
import org.jspecify.annotations.Nullable;

/**
 * The agent's session in a task, through podman and Porelo's tmux server.
 *
 * <p>Public for its scripts alone: what a session's start runs in the container, which tests
 * outside the runtime read, and the tmux command a script run in the container spells. Made only by
 * {@link Podman#sessions()}.
 */
public final class PodmanSessions implements TaskSessions {

    private final PodmanSettings settings;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanSessions(final PodmanSettings settings) {
        this.settings = settings;
    }

    /**
     * A shell function, {@code porelo_owned}, that refuses every path it is given that is a link,
     * not owned by root, or writable by anyone but its owner, naming the first such path.
     *
     * <p>What the session's root server reads and runs must be root's alone: a file, or a directory
     * on its path, that the agent could write would let it set what the next server starts with.
     */
    public static final String ROOT_ALONE =
            String.join(
                    "\n",
                    "porelo_owned() {",
                    "  for f do",
                    "    if [ -L \"$f\" ]; then echo \"porelo: $f is a link, refused\" >&2; return 1; fi",
                    "    m=$(stat -c '%u %a' \"$f\") || return 1",
                    "    if [ \"${m%% *}\" != 0 ] || [ $((0${m#* } & 022)) -ne 0 ]; then",
                    "      echo \"porelo: $f is not root's alone, refused\" >&2; return 1",
                    "    fi",
                    "  done",
                    "}");

    /**
     * What a start runs in the container, as its root, to reach the task's session: join it where
     * it is live, and otherwise end the server it would be on before making it anew.
     *
     * <p><strong>The server runs as root</strong>, on {@link Containerfile#TMUX_SOCKET} in a
     * directory only root reaches, and every pane leaves root through {@link
     * Containerfile#AS_AGENT}. Before it starts, everything it reads or runs is checked to be
     * root's alone ({@link #ROOT_ALONE}), and refused otherwise. tmux reads Porelo's configuration
     * and takes podman's environment only when a server starts, so a start that finds no session
     * ends the server first, and nothing set on it reaches the new one. A live session is joined
     * and its server kept, or attaching would end the task's work.
     *
     * <p>What the session's first window runs, if anything, is {@code "$@"}, never text this shell
     * reads.
     */
    public static final String SESSION_START = sessionStart("-A");

    /**
     * Returns {@link #SESSION_START} with the given flags of {@code tmux new-session}.
     *
     * @param flags {@code -A} to join a live session, {@code -d -A} to start one with no terminal.
     * @return The script.
     */
    private static String sessionStart(final String flags) {
        return String.join(
                "\n",
                ROOT_ALONE,
                "mkdir -p "
                        + Containerfile.TMUX_DIRECTORY
                        + " && chmod 0700 "
                        + Containerfile.TMUX_DIRECTORY
                        + " || exit 1",
                "read=\""
                        + Containerfile.TMUX_CONF
                        + " "
                        + Containerfile.REQUIRED_TMUX_CONF
                        + " "
                        + Containerfile.AS_AGENT
                        + "\"",
                "[ ! -e "
                        + Containerfile.ACCOUNT_TMUX_CONF
                        + " ] || read=\"$read "
                        + Containerfile.ACCOUNT_TMUX_CONF
                        + "\"",
                "porelo_owned / /etc /etc/porelo $read /run "
                        + Containerfile.TMUX_DIRECTORY
                        + " || exit 1",
                // Without the lock, two that find no session end each other's: held by the one
                // that makes it until it stands or its maker, this shell's own process, is gone.
                "live() { tmux -S "
                        + Containerfile.TMUX_SOCKET
                        + " has-session -t "
                        + Containerfile.SESSION
                        + " 2>/dev/null; }",
                "exec 9>" + Containerfile.TMUX_DIRECTORY + "/start.lock || exit 1",
                "flock 9 2>/dev/null || :",
                "if ! live; then",
                "  tmux -S " + Containerfile.TMUX_SOCKET + " kill-server 2>/dev/null || :",
                "  (until live || ! kill -0 $$ 2>/dev/null; do sleep 0.1; done)"
                        + " </dev/null >/dev/null 2>&1 &",
                "fi",
                "exec 9>&-",
                "[ $# -eq 0 ] || set -- " + Containerfile.AS_AGENT + " \"$@\"",
                "exec tmux -S "
                        + Containerfile.TMUX_SOCKET
                        + " -f "
                        + Containerfile.TMUX_CONF
                        + " new-session "
                        + flags
                        + " -s "
                        + Containerfile.SESSION
                        + " \"$@\"");
    }

    /**
     * What an agent's start runs through where a task profile holds: the shell asks the kernel for
     * the profile named in {@code $0} on its next {@code exec}, then becomes the command.
     *
     * <p>The profile is an argument and the command is {@code "$@"}, so neither is ever text this
     * shell reads. The {@code &&} is the lock: where the kernel refuses the profile, the command
     * does not run outside it. One {@code printf}, so the kernel reads the attribute as one write.
     */
    public static final String ENTER =
            "printf 'exec %s' \"$0\" > /proc/self/attr/apparmor/exec && exec \"$@\"";

    /** As many lines as a session keeps, and so the most a screen can show. */
    public static final int SCREEN_LINES = Integer.parseInt(Containerfile.SCROLLBACK);

    /** How long tmux is given to say whether a session lives. */
    static final Duration SESSION_PROBE = Duration.ofSeconds(10);

    /** What a terminal that cannot do anything calls itself; never worth passing on. */
    private static final String NOTHING = "dumb";

    /** The safe 256-colour entry, present wherever ncurses' base terminfo set is. */
    static final String FALLBACK_TERMINAL = "xterm-256color";

    /** Resolved once per container: attaching twice must not ask twice. */
    private final Map<String, List<String>> terminalEnvironment = new ConcurrentHashMap<>();

    /**
     * Returns a tmux command against Porelo's own server, {@link Containerfile#TMUX_SOCKET}, to be
     * run as the container's root.
     *
     * @param arguments What to ask it.
     * @return Program and arguments.
     */
    public static List<String> tmux(final String... arguments) {
        final List<String> command =
                new ArrayList<>(List.of("tmux", "-S", Containerfile.TMUX_SOCKET));
        command.addAll(List.of(arguments));
        return List.copyOf(command);
    }

    /**
     * Returns a start of the agent as it is to be run in the container.
     *
     * @param profile The AppArmor profile the start enters, or {@code null} for none.
     * @param command Program and arguments.
     * @return The command, through {@link #ENTER} where a task profile holds.
     */
    static List<String> entering(final @Nullable String profile, final List<String> command) {
        if (profile == null) {
            return command;
        }
        final List<String> wrapped = new ArrayList<>(List.of("sh", "-c", ENTER, profile));
        wrapped.addAll(command);
        return wrapped;
    }

    @Override
    public Terminal open(
            final String container, final @Nullable String script, final List<String> environment) {
        return Terminal.of(
                sessionArguments(container, script, attachEnvironment(container, environment)));
    }

    /**
     * Asks Porelo's tmux server whether the task's session lives.
     *
     * <p>Read from {@code tmux has-session}'s exit code:
     *
     * <ul>
     *   <li>{@code 0}: {@link SessionState#ALIVE}.
     *   <li>{@code 1}: {@link SessionState#GONE} - tmux's own "can't find session" and "no server
     *       running" alike.
     *   <li>any other code, among them podman exec's {@code 125}, {@code 126} and {@code 127}:
     *       {@link SessionState#UNKNOWN}.
     *   <li>a run that throws, a timeout of a wedged tmux among them: {@link SessionState#UNKNOWN}.
     * </ul>
     */
    @Override
    public SessionState state(final String container) {
        final int code;
        try {
            // Bounded: a wedged tmux would otherwise hold the end of an attach for the runner's
            // whole limit, and its answer would be UNKNOWN anyway.
            code =
                    settings.runner()
                            .run(
                                    podman(
                                                    sessionCall(
                                                            settings.target(container),
                                                            "has-session",
                                                            "-t",
                                                            Containerfile.SESSION))
                                            .withTimeout(SESSION_PROBE))
                            .exitCode();
        } catch (final RuntimeException ex) {
            return SessionState.UNKNOWN;
        }
        return switch (code) {
            case 0 -> SessionState.ALIVE;
            case 1 -> SessionState.GONE;
            default -> SessionState.UNKNOWN;
        };
    }

    /**
     * Says whether the session ended: its window's shell returned and no window of it lives.
     *
     * <p>This is how leaving a window is told from finishing the work. Nothing observable from
     * outside distinguishes them - both end the command that was attached - so the shell says so
     * itself, into {@link Containerfile#SESSION_ENDED} inside the container, and the host reads it.
     * The marker says only that one window's shell returned; tmux is then asked whether the session
     * survived, and a live one vetoes the end, as a second window keeps it. {@link
     * Containerfile#SESSION_ENDED} says why tmux alone does not decide.
     *
     * <p><strong>Only both mean "ended".</strong> A killed session, a crashed container or a
     * container that cannot be asked leave no marker; a live session, or one tmux cannot answer
     * for, vetoes it. All of them keep the task.
     */
    @Override
    public boolean ended(final String container) {
        final boolean marked;
        try {
            marked =
                    settings.runner()
                                    .run(
                                            podman(
                                                    settings.exec(
                                                            Podman.AGENT_USER,
                                                            List.of(),
                                                            settings.target(container),
                                                            List.of(
                                                                    "test",
                                                                    "-f",
                                                                    Containerfile.SESSION_ENDED))))
                                    .exitCode()
                            == 0;
        } catch (final RuntimeException ex) {
            // A container that cannot be asked has not told us it finished, and "not finished"
            // keeps the task. Never discard work because a question could not be put.
            return false;
        }
        // The marker first: it is cheap, and without it tmux need not be asked.
        return marked && state(container) == SessionState.GONE;
    }

    /** Reads what {@link #agentEnded} wrote, bounded: the file is the agent's to replace. */
    @Override
    public @Nullable AgentExit agentExit(final String container) {
        final CommandResult result;
        try {
            result =
                    settings.runner()
                            .run(
                                    podman(
                                                    settings.exec(
                                                            Podman.AGENT_USER,
                                                            List.of(),
                                                            settings.target(container),
                                                            List.of(
                                                                    "head",
                                                                    "-c",
                                                                    "64",
                                                                    Containerfile.AGENT_ENDED)))
                                            .withTimeout(SESSION_PROBE));
        } catch (final RuntimeException ex) {
            return null;
        }
        final String[] words = result.trimmedOutput().split(" ", -1);
        if (!result.successful() || words.length != 2 || !words[0].matches("[0-9]{1,3}")) {
            return null;
        }
        Instant at;
        try {
            at = Instant.parse(words[1]);
        } catch (final DateTimeParseException ex) {
            at = null;
        }
        return new AgentExit(Integer.parseInt(words[0]), at);
    }

    /**
     * Reads the last lines of a task's terminal session, as tmux keeps them, without attaching to
     * it.
     *
     * <p>For a console showing what runs there: nobody attached sees anything happen, and the
     * screen is read as it is, a snapshot a client asks for again rather than a stream. At most
     * {@link #SCREEN_LINES} lines.
     */
    @Override
    public Screen screen(final String container, final int last, final boolean escapes) {
        final int lines = Math.max(1, Math.min(last, SCREEN_LINES));
        final CommandResult result;
        try {
            final List<String> capture = new ArrayList<>(tmux("capture-pane", "-p", "-J"));
            if (escapes) {
                capture.add("-e");
            }
            capture.addAll(List.of("-S", "-" + lines, "-t", Containerfile.SESSION));
            result =
                    settings.runner()
                            .run(
                                    podman(
                                            settings.exec(
                                                    Podman.ROOT_USER,
                                                    List.of(),
                                                    settings.target(container),
                                                    capture)));
        } catch (final RuntimeException ex) {
            return new Screen(List.of(), false);
        }
        if (result.exitCode() != 0) {
            return new Screen(List.of(), false);
        }
        final List<String> shown =
                new ArrayList<>(List.of(result.standardOutput().split("\n", -1)));
        while (!shown.isEmpty()
                && shown.get(shown.size() - 1).replaceAll("\u001b\\[[0-9;]*m", "").isBlank()) {
            shown.remove(shown.size() - 1);
        }
        return new Screen(
                List.copyOf(shown.subList(Math.max(0, shown.size() - lines), shown.size())), true);
    }

    @Override
    public @Nullable String shown(final String container) {
        final CommandResult drawn;
        try {
            drawn = askSession(container, "capture-pane", "-p", "-J", "-t", Containerfile.SESSION);
        } catch (final RuntimeException ex) {
            return null;
        }
        // A non-zero exit: no session yet, or one that ended, so nothing is drawn to read.
        return drawn.exitCode() == 0 ? drawn.standardOutput() : null;
    }

    /**
     * Types one line into a task's terminal session, then Enter, as a person at its keyboard would.
     *
     * <p>Only ever a line of Porelo's own, never anything somebody wrote: what arrives for an agent
     * reaches it as a file the host checked, and a line typed here is read as the person's.
     */
    @Override
    public boolean type(final String container, final String line) {
        try {
            final String id = settings.target(container);
            return keys(id, "-l", line) && keys(id, "Enter");
        } catch (final RuntimeException ex) {
            return false;
        }
    }

    /**
     * Presses Enter in a task's terminal session, once, and types nothing: for a line of Porelo's
     * own that stood in the agent's input box because the agent took the first Enter while it drew
     * something.
     */
    @Override
    public boolean enter(final String container) {
        try {
            return keys(settings.target(container), "Enter");
        } catch (final RuntimeException ex) {
            return false;
        }
    }

    /**
     * Sends keys to the session, as the container's root.
     *
     * @param id What the settings' target gave for the task.
     * @param keys What {@code send-keys} is given after the session.
     * @return Whether they reached it.
     */
    private boolean keys(final String id, final String... keys) {
        final List<String> call =
                new ArrayList<>(List.of("send-keys", "-t", Containerfile.SESSION));
        call.addAll(List.of(keys));
        return settings.runner()
                        .run(podman(sessionCall(id, call.toArray(String[]::new))))
                        .exitCode()
                == 0;
    }

    /**
     * Joins the task's session, made anew where it is gone with a window that runs the command
     * first, puts the terminal back, then leaves the shell whose prompt names the label.
     *
     * <p>Inside the task's one session rather than beside it: a plain exec ran the agent as a child
     * of the person's terminal, so closing the window took the agent with it, and attaching from
     * anywhere else showed a bare shell.
     */
    @Override
    public Terminal attach(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label,
            final List<String> environment) {
        return Terminal.of(
                sessionArguments(
                        container,
                        attachScript(shell, command, label),
                        attachEnvironment(container, environment)));
    }

    /**
     * Starts the task's session as {@link #attach(String, String, String, String, List)} makes it
     * anew, detached: no terminal, so nothing waits on it.
     */
    @Override
    public int start(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label) {
        final List<String> arguments =
                settings.exec(
                        Podman.ROOT_USER,
                        Podman.NO_START_FILES,
                        settings.target(container),
                        Podman.firstToGo(
                                List.of(),
                                entering(
                                        GvisorContainer.taskProfile(
                                                settings, settings.target(container)),
                                        List.of(
                                                "sh",
                                                "-c",
                                                sessionStart("-d -A"),
                                                "porelo-session",
                                                attachScript(shell, command, label)))));
        return settings.runner().run(podman(arguments)).exitCode();
    }

    @Override
    public Terminal attach(
            final String container, final List<String> command, final List<String> environment) {
        return Terminal.of(
                attachArguments(container, command, attachEnvironment(container, environment)));
    }

    /**
     * Returns the {@code exec} options an attach of the person's terminal is given: the terminal
     * the container can resolve, then each variable asked for.
     *
     * @param container Container about to be attached to.
     * @param environment Extra variables, each {@code NAME=value}.
     * @return Options for {@code exec}, before the container name.
     */
    private List<String> attachEnvironment(final String container, final List<String> environment) {
        final List<String> options = new ArrayList<>(terminalFor(container));
        for (final String variable : environment) {
            options.add("--env");
            options.add(variable);
        }
        return List.copyOf(options);
    }

    /**
     * Asks Porelo's tmux server something, as the container's root: the only user that reaches it.
     *
     * @param container Container name.
     * @param arguments What to ask tmux, after the socket.
     * @return The result, successful or not.
     */
    CommandResult askSession(final String container, final String... arguments) {
        return settings.runner().run(podman(sessionCall(settings.target(container), arguments)));
    }

    /**
     * Returns the {@code --env} arguments that tell a container what terminal it is on.
     *
     * <p><strong>podman passes no environment through, and invents {@code TERM=xterm}.</strong>
     * Measured: {@code podman exec -t} sets that and nothing else, whatever the operator's own
     * terminal is. Everything inside then renders in eight colours, and an agent's interface is the
     * thing that suffers most.
     *
     * <p><strong>The operator's own value is passed only when the container can resolve
     * it.</strong> The base image carries the ncurses base set - {@code xterm-256color}, {@code
     * screen-256color} and {@code tmux-256color} are there - and nothing else: no {@code
     * alacritty}, no {@code xterm-kitty}, no {@code foot}. Sending one of those names to a
     * container that has never heard of it is worse than saying nothing, because a program that
     * cannot look its terminal up falls back further than {@code xterm} would have. So the
     * container is asked first, and {@link #FALLBACK_TERMINAL} is what an unknown name becomes - a
     * superset for colour, and compatible in practice with every terminal that would have reported
     * one.
     *
     * <p>{@code COLORTERM} rides along when it is set. It names no terminfo entry, so nothing can
     * fail to resolve it, and it is how a program decides it may emit 24-bit colour at all.
     *
     * <p><strong>This asks the container, so it is not part of building an argument list.</strong>
     * The builders below are pure on purpose, and a builder that ran a command would make every
     * caller pay for a round trip whether a person's terminal was on the far end or not. Only
     * {@link #open} and {@link #attach}, which hand the person's terminal over, ask.
     *
     * @param container Container about to be attached to.
     * @return Arguments to insert, possibly empty.
     */
    List<String> terminalFor(final String container) {
        return terminalEnvironment.computeIfAbsent(
                container,
                name -> {
                    final List<String> arguments = new ArrayList<>();
                    final String wanted = settings.environment().apply("TERM");
                    if (wanted != null && !wanted.isBlank() && !NOTHING.equals(wanted)) {
                        final String usable =
                                knows(name, wanted)
                                        ? wanted
                                        : knows(name, FALLBACK_TERMINAL) ? FALLBACK_TERMINAL : null;
                        if (usable != null) {
                            arguments.add("--env");
                            arguments.add("TERM=" + usable);
                        }
                    }
                    final String colour = settings.environment().apply("COLORTERM");
                    if (colour != null && !colour.isBlank()) {
                        arguments.add("--env");
                        arguments.add("COLORTERM=" + colour);
                    }
                    return List.copyOf(arguments);
                });
    }

    /**
     * Asks a container whether it can look a terminal name up.
     *
     * @param container Container name.
     * @param terminal Terminal name.
     * @return Whether {@code infocmp} resolves it there.
     */
    private boolean knows(final String container, final String terminal) {
        try {
            return settings.runner()
                            .run(
                                    podman(
                                            settings.exec(
                                                    Podman.AGENT_USER,
                                                    List.of(),
                                                    settings.target(container),
                                                    List.of("infocmp", terminal))))
                            .exitCode()
                    == 0;
        } catch (final RuntimeException ex) {
            // A container that cannot be asked is one that cannot be attached to either, and the
            // attach itself is about to say so far better than this could.
            return false;
        }
    }

    /**
     * Returns the arguments that join a task's session, creating it if it is not there.
     *
     * <p><strong>One session per task, whichever command reaches it.</strong> {@code new-session
     * -A} attaches when the session exists and creates it when it does not, so starting a task and
     * attaching to one are the same operation against the same name - which is what makes leaving a
     * window and coming back find what was left.
     *
     * <p>The command goes in as a single argument on purpose: tmux joins several into one string
     * with spaces, which would take a script apart at its quoting.
     *
     * @param container Container name.
     * @param script What the session's first window runs, or {@code null} to leave tmux's default.
     * @param environment Extra arguments for {@code exec}, before the container name.
     * @return Arguments.
     */
    List<String> sessionArguments(
            final String container, final @Nullable String script, final List<String> environment) {
        final List<String> session =
                new ArrayList<>(List.of("sh", "-c", SESSION_START, "porelo-session"));
        if (script != null) {
            session.add(script);
        }
        return attachArguments(Podman.ROOT_USER, container, List.copyOf(session), environment);
    }

    /**
     * Returns the argument list that attaches an interactive shell to a running container.
     *
     * @param container Container name or id.
     * @param shell Shell to run.
     * @return Full argument list, starting with the podman executable.
     */
    List<String> attachArguments(final String container, final String shell) {
        return attachArguments(container, List.of(shell));
    }

    /**
     * Returns the arguments that attach a terminal to a program in a running container.
     *
     * <p>The program and its arguments stay separate: joining them into one string would have
     * podman look for an executable whose name contains spaces.
     *
     * @param container Container name.
     * @param command Program and arguments to run inside it.
     * @return Arguments.
     */
    List<String> attachArguments(final String container, final List<String> command) {
        return attachArguments(container, command, List.of());
    }

    /**
     * Returns the arguments that attach to a container, with extra arguments for {@code exec}.
     *
     * <p>Pure: nothing here runs anything. {@code environment} is what {@link #terminalFor(String)}
     * returned, resolved apart because resolving it costs a round trip into the container.
     *
     * @param container Container name.
     * @param command Program and arguments to run inside it.
     * @param environment Extra arguments for {@code exec}, before the container name.
     * @return Arguments.
     */
    List<String> attachArguments(
            final String container, final List<String> command, final List<String> environment) {
        return attachArguments(Podman.AGENT_USER, container, command, environment);
    }

    /**
     * Returns the arguments that run a command, then leave a shell whose prompt names the task.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command Command to run first, or {@code null} to go straight to the shell.
     * @param label Text for the prompt, or {@code null} to leave the shell's own.
     * @return Arguments.
     */
    List<String> attachArguments(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label) {
        return attachArguments(container, shell, command, label, List.of());
    }

    /**
     * Returns the arguments that run a command, leave a shell, and say what terminal it is on.
     *
     * <p>The shell outlives the command on purpose: when the command ends - finished, failed, or
     * refused a credential - the workspace is still there to look at and its work can still be
     * pushed by hand. Attaching to the command alone would take the container down with it.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command Command to run first, or {@code null} to go straight to the shell.
     * @param label Text for the prompt, or {@code null} to leave the shell's own.
     * @param environment Extra arguments for {@code exec}, from {@link #terminalFor(String)}.
     * @return Arguments.
     */
    List<String> attachArguments(
            final String container,
            final String shell,
            final @Nullable String command,
            final @Nullable String label,
            final List<String> environment) {
        // Not a login shell: that reads ~/.profile, which the agent owns, before the agent starts.
        // The terminal and the locale come from the exec and the image, not from a start file.
        return attachArguments(
                container, List.of(shell, "-c", attachScript(shell, command, label)), environment);
    }

    /**
     * Returns the arguments that attach a terminal to a program run as a given user.
     *
     * @param user {@link Podman#AGENT_USER}, or {@link Podman#ROOT_USER} for the session's start.
     * @param container Container name.
     * @param command Program and arguments to run inside it.
     * @param environment Extra arguments for {@code exec}, before the container name.
     * @return Arguments.
     */
    private List<String> attachArguments(
            final String user,
            final String container,
            final List<String> command,
            final List<String> environment) {
        final List<String> arguments = new ArrayList<>(List.of(settings.executable()));
        final List<String> options = new ArrayList<>(List.of("--interactive", "--tty"));
        options.addAll(environment);
        options.addAll(Podman.NO_START_FILES);
        arguments.addAll(
                settings.exec(
                        user,
                        options,
                        settings.target(container),
                        Podman.firstToGo(
                                // Each variable's NAME=value, the options between them no
                                // variables.
                                environment.stream()
                                        .filter(word -> !"--env".equals(word))
                                        .map(word -> word.split("=", 2)[0])
                                        .toList(),
                                entering(
                                        GvisorContainer.taskProfile(
                                                settings, settings.target(container)),
                                        command))));
        return List.copyOf(arguments);
    }

    /**
     * Returns what a session's script runs to say how its agent ended, for {@link #agentExit}.
     *
     * <p>A small image's {@code date} knows no fraction of a second and prints its letters, or
     * nothing at all: there the moment is written in whole seconds.
     *
     * @param code What the shell reads the agent's exit code from.
     * @return The command.
     */
    public static String agentEnded(final String code) {
        return "printf '%s %s' \""
                + code
                + "\" \"$(at=$(date -u +%Y-%m-%dT%H:%M:%S.%NZ); case \"$at\" in (*.[0-9]*Z) ;;"
                + " (*) at=$(date -u +%Y-%m-%dT%H:%M:%SZ) ;; esac; printf %s \"$at\")\" > "
                + Containerfile.AGENT_ENDED;
    }

    /**
     * Builds what a task's window runs: the command, the terminal put back, then a shell.
     *
     * <p>Separate from the argument list because the same script is run two ways - directly by a
     * shell, and as a session's first window - and a second copy of it would drift.
     *
     * @param shell Shell to leave behind.
     * @param command Command to run first, or {@code null} to go straight to the shell.
     * @param label Text for the prompt, or {@code null} to leave the shell's own.
     * @return The script.
     */
    static String attachScript(
            final String shell, final @Nullable String command, final @Nullable String label) {

        final StringBuilder script = new StringBuilder();
        // Cleared first: a marker left by an earlier session would say this one had already ended
        // before it began.
        script.append("rm -f ")
                .append(Containerfile.SESSION_ENDED)
                .append(' ')
                .append(Containerfile.AGENT_ENDED)
                .append("; ");
        if (command != null) {
            // The agent starts at the top of the terminal, not wherever the launch report left the
            // cursor. Starting a task prints two dozen lines - the token, the gate, every reachable
            // host - and the agent then drew its own full-screen interface into the middle of them,
            // which reads as two programs sharing one screen.
            //
            // ESC[H puts the cursor home and ESC[2J erases the screen. ESC[3J - which erases the
            // SCROLLBACK, and which is what 'clear' sends on a modern terminfo - is deliberately
            // NOT here: the report carries the gate URL and what the container may reach, and
            // scrolling back to it is the only way to read it once the agent owns the screen.
            script.append("printf '\\033[H\\033[2J'; ");
            // Git pages through less where it is there, and an agent has nobody to press a key.
            script.append("[ -n \"${GIT_PAGER+set}\" ] || export GIT_PAGER=cat PORELO_PAGER=1; ");
            script.append(command).append("; ").append(agentEnded("$?")).append("; ");
            script.append("[ -z \"${PORELO_PAGER-}\" ] || unset GIT_PAGER PORELO_PAGER; ");
            // The agent draws a full-screen interface, and what it leaves behind is inherited by
            // the shell that follows. Four things have to be undone, and only the first two were:
            //
            //   [?1049l  leave the alternate screen
            //   [?25h    show the cursor again
            //   [r       reset the scrolling region - a full-screen app sets one, and a terminal
            //            that keeps it confines every later line to that band. This is what made
            //            a session look hung: the shell WAS there, in a strip, with the cursor
            //            somewhere else entirely.
            //   [?7h     autowrap back on, so long lines wrap instead of overwriting themselves
            //
            // Mouse reporting goes too: an agent that enabled it and did not turn it off leaves a
            // shell where clicking types escape sequences.
            //
            // Then the screen is cleared. Resetting the modes is not enough on its own: leaving the
            // alternate screen restores the cursor position saved when it was ENTERED, and an agent
            // that never entered it - as the stub does not - restores a stale one. The result reads
            // as a hung session: the last output at the bottom, the cursor at the top, and a shell
            // that is running and does not look like it.
            //
            // Erased rather than the cursor moved, because what is on the screen belongs to the
            // agent that just ended - and erased as at the start, the screen only: 'clear' on a
            // current terminfo erases the scrollback too, where the conversation is kept for anyone
            // who wants to read back.
            script.append(
                    "printf '\\033[?1049l\\033[?25h\\033[0m\\033[r\\033[?7h"
                            + "\\033[?1000l\\033[?1002l\\033[?1003l\\033[?1006l'; stty sane; ");
            script.append("printf '\\033[H\\033[2J'; ");
        }
        if (label != null) {
            // A container hostname says nothing about which task it is, and an operator with
            // several open shells has no other way to tell them apart. Quoted as a word, not put
            // between quotes as it came: a quote in it would end the string.
            script.append("export PORELO_PROMPT=")
                    .append(ShellWords.quote(List.of(label)))
                    .append("; ");
            script.append("export PROMPT_COMMAND=\"PS1='porelo[\\$PORELO_PROMPT] \\w\\$ '\"; ");
        }
        // NOT 'exec', and that is the whole mechanism. 'exec' replaces this process with the shell,
        // so nothing can run after the shell returns - and something has to, because the shell
        // returning is the only unambiguous evidence that the person finished rather than detached.
        // As a child it returns here, and the next statement says so.
        script.append(shell).append(" -l; : > ").append(Containerfile.SESSION_ENDED);
        return script.toString();
    }

    /**
     * Returns an exec of a tmux call against Porelo's server, as the container's root.
     *
     * @param container What the settings' target gave for the task.
     * @param arguments What to ask tmux, after the socket.
     * @return The arguments, without the executable.
     */
    private List<String> sessionCall(final String container, final String... arguments) {
        return settings.exec(Podman.ROOT_USER, List.of(), container, tmux(arguments));
    }

    private Command podman(final List<String> arguments) {
        return settings.podman(arguments.toArray(String[]::new));
    }
}
