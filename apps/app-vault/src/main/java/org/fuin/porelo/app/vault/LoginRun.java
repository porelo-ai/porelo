package org.fuin.porelo.app.vault;

import static org.fuin.porelo.app.vault.AgentLogin.AGENT_HOME;
import static org.fuin.porelo.app.vault.AgentLogin.AGENT_LABEL;
import static org.fuin.porelo.app.vault.AgentLogin.containerFile;
import static org.fuin.porelo.app.vault.AgentLogin.failed;
import static org.fuin.porelo.app.vault.AgentLogin.loginProject;
import static org.fuin.porelo.app.vault.LoginStore.exitOf;
import static org.fuin.porelo.app.vault.LoginStore.settle;
import static org.fuin.porelo.app.vault.LoginStore.teardown;
import static org.fuin.porelo.app.vault.LoginSweeps.COPIES;
import static org.fuin.porelo.app.vault.LoginSweeps.HELD;
import static org.fuin.porelo.app.vault.LoginSweeps.copiesBase;
import static org.fuin.porelo.app.vault.LoginSweeps.deleteTree;
import static org.fuin.porelo.app.vault.LoginSweeps.waited;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.agent.api.LoginFlow;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ShellSeconds;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.vault.AgentLogin.Detached;
import org.fuin.porelo.app.vault.AgentLogin.Outcome;
import org.fuin.porelo.app.vault.AgentLogin.Result;
import org.fuin.porelo.app.vault.AgentLogin.Signing;
import org.fuin.porelo.app.vault.LoginStore.Ending;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/** Builds and runs a throwaway login container, watching it before its memory is removed. */
final class LoginRun {

    private final PoreloContext context;

    private final AgentLogin.Parts parts;

    /**
     * Constructor with what a sign-in is made of.
     *
     * @param context The machine.
     * @param parts The sign-in's parts: its runtime, acquired at the start of the container run.
     */
    LoginRun(final PoreloContext context, final AgentLogin.Parts parts) {
        this.context = java.util.Objects.requireNonNull(context, "context");
        this.parts = java.util.Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the lines that say how the sign-in reaches the person, by the flow the agent
     * declares.
     *
     * @param flow The declared flow, or {@code null} when the agent does not say.
     * @param host This machine's name, for the forward.
     * @return The lines; none for a loopback sign-in, which runs only where the browser is.
     */
    static List<String> hint(@Nullable LoginFlow flow, String host) {
        if (flow == LoginFlow.PASTE_CODE) {
            return List.of(
                    "  * Open the sign-in page in your browser, then paste the returned code"
                            + " here.");
        }
        if (flow == LoginFlow.DEVICE_CODE) {
            return List.of(
                    "  * Open the sign-in page in your browser and enter the device code shown"
                            + " here.");
        }
        if (flow == null) {
            // An agent that does not say how it signs in keeps the advice it always had.
            return List.of(
                    "  * If that machine is not this one, a redirect back to 'localhost' will not"
                            + " reach you. Open a second terminal and forward the port the URL names:",
                    "",
                    "        ssh -L <port>:localhost:<port> " + host,
                    "",
                    "    The container shares this machine's network, so the callback lands"
                            + " here and the forward carries it to your browser.");
        }
        return List.of();
    }

    static boolean loopbackOverSsh(PoreloContext context, AgentDefinition definition) {
        return definition.loginFlow() == LoginFlow.LOOPBACK
                && context.environment().apply("SSH_CONNECTION") != null;
    }

    /**
     * Builds the login image, runs the agent's login in a container of it, and stores what the
     * login made with the opener taken before it started.
     *
     * @param agent The agent.
     * @param command The agent's login command.
     * @param configDirectory Where the agent keeps its sign-in, as it declares it.
     * @param opener What opens the vault, taken before the login started.
     * @param note What a window's terminal is told before the login, or {@code null}; this terminal
     *     was told already.
     * @param detached How it runs detached, or {@code null} to run it in this terminal.
     * @param out Where progress goes.
     * @return What happened.
     */
    Result run(
            Signing agent,
            List<String> command,
            String configDirectory,
            org.fuin.porelo.vault.VaultFile.Opener opener,
            @Nullable String note,
            @Nullable Detached detached,
            PrintWriter out) {

        // Asked at the login's entry already, and again here before anything is built or made: the
        // login builds its image and runs its container on this machine's terminal. Asked of the
        // machine's runtime, so the sign-in's own is still acquired only once its image is built.
        final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> held =
                context.images();
        final java.util.Optional<org.fuin.porelo.runtime.container.RuntimeHost> hosted =
                context.host();
        final String lacking = AgentLogin.lackingRole(held, hosted);
        if (lacking != null) {
            return failed(Outcome.FAILED, lacking);
        }
        final org.fuin.porelo.runtime.container.TaskImages images = held.orElseThrow();
        final org.fuin.porelo.runtime.container.RuntimeHost host = hosted.orElseThrow();
        final Project project = loginProject();

        org.fuin.porelo.runtime.ImageLayers layers = org.fuin.porelo.runtime.ImageLayers.none();
        layers = layers.and(browserShim(), java.util.List.of());
        // The definition's own layers, so each artifact is fetched on its owner's side of the
        // user switch.
        final org.fuin.porelo.agent.api.ImageLayer own = agent.definition().imageLayer();
        layers = layers.and(own.asRoot(), own.asAgent());

        try {
            if (!images.has(project.baseImage())) {
                out.println("loading   " + project.baseImage());
                out.flush();
            }
            // The build below runs on the terminal without a limit, so what it needs is here first.
            images.load(project, layers);
        } catch (final RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        }
        out.println("building  the login image - minutes the first time, seconds afterwards");
        out.println();
        out.flush();
        final String image = project.imageName();
        try {
            // On this terminal rather than through the runner, which collects the output and hands
            // it over at the end. A build says a great deal while it works and none of it reached
            // anybody: one line, then silence long enough to look like a hang.
            final int built =
                    images.building(
                                    project,
                                    context.paths().tasks().buildContext("porelo-login"),
                                    layers,
                                    org.fuin.porelo.runtime.container.Rebuild.CACHED)
                            .run(context.exec());
            if (built != 0) {
                return failed(
                        Outcome.FAILED,
                        "the login image could not be built - podman exited with " + built);
            }
        } catch (RuntimeException ex) {
            return failed(Outcome.FAILED, "the login image could not be built: " + ex.getMessage());
        }
        out.println();

        // One directory for every copy the login makes, held by its own lock while it runs: a
        // sweep tells what a killed login left from what a running one uses by that lock alone.
        final Path copies;
        try {
            // In $XDG_RUNTIME_DIR, a tmpfs: the copies hold the sign-in in plaintext for their
            // moment, and the system's temporary directory may be on a disk.
            final Path base = copiesBase(context);
            org.fuin.porelo.wire.Directories.create(base);
            copies = Files.createTempDirectory(base, COPIES + "-");
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED,
                    "the login's temporary directory could not be made: " + ex.getMessage());
        }
        try {
            return FileLocks.holding(
                    copies.resolve(HELD),
                    () ->
                            runIn(
                                    agent,
                                    command,
                                    configDirectory,
                                    opener,
                                    note,
                                    detached,
                                    out,
                                    image,
                                    copies,
                                    host));
        } catch (java.io.IOException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        } finally {
            deleteTree(copies);
        }
    }

    /**
     * The detach key a login's terminal carries: named, so no {@code containers.conf} changes it.
     * One key, not the same key twice: podman misses a repeated key whose presses arrive in one
     * read, and a person pressing it twice quickly could then not end the login at all.
     */
    static final String DETACH_KEYS = "ctrl-]";

    /** Runs the login container from the image, holding the login's temporary directory. */
    private Result runIn(
            final Signing agent,
            final List<String> command,
            final String configDirectory,
            final org.fuin.porelo.vault.VaultFile.Opener opener,
            final @Nullable String note,
            final @Nullable Detached detached,
            final PrintWriter out,
            final String image,
            final Path copies,
            final org.fuin.porelo.runtime.container.RuntimeHost host) {
        final org.fuin.porelo.runtime.container.ContainerRuntime podman = parts.runtime().get();
        final LoginStore store = new LoginStore(context, parts);
        final String container = org.fuin.porelo.core.project.ContainerName.login();
        final Path named = containerFile(context, agent.name());
        final Path collected = copies.resolve("collected");
        final Path watched = copies.resolve("watch");
        Thread watcher = null;
        final java.util.concurrent.atomic.AtomicBoolean ended =
                new java.util.concurrent.atomic.AtomicBoolean();
        // The finally below covers every ending except the usual one: a login somebody gives up on
        // is a Ctrl-C, and the signal reaches this process before the finally does. Reported as
        // containers left behind after an abandoned login.
        try {
            // Made before the teardown is armed, so a signal finds both to delete.
            Files.createDirectories(collected);
            Files.createDirectories(watched);
        } catch (java.io.IOException ex) {
            return failed(
                    Outcome.FAILED,
                    "the login's temporary directory could not be made: " + ex.getMessage());
        }
        try (Teardown teardown = Teardown.arm(teardown(podman, container, copies))) {
            org.fuin.porelo.wire.Directories.create(named.getParent());
            if (detached == null) {
                // Said beside the lock as the container starts, so a second sign-in names it.
                Files.writeString(named, container);
            }
            final List<String> arguments =
                    commandFor(
                            context,
                            agent,
                            command,
                            configDirectory,
                            detached == null ? null : note,
                            detached,
                            image,
                            container);
            if (detached == null) {
                out.println();
                out.println(
                        "What follows is "
                                + agent.name()
                                + "'s own login, not Porelo's - it will"
                                + " ask you things, and Porelo takes over again when it exits.");
                out.println();
                out.println("Two things about doing it in here:");
                out.println();
                out.println(
                        "  * There is no browser in this container. Anything the agent tries to"
                                + " open prints the URL instead, marked with '=== Open this ... ==='."
                                + " Open it on whatever machine you are sitting at.");
                out.println(
                        "  * Nothing is stored unless the login finishes. Ctrl-] ends the"
                                + " login from here, and the container is removed either way.");
                hint(agent.definition().loginFlow(), hostname()).forEach(out::println);
                out.println();
                out.flush();
            }
            // WATCHED WHILE IT RUNS, not collected after it stops. The token is written the moment
            // the login succeeds; everything after that - the agent's own session, how somebody
            // leaves it, whether the terminal is closed on it - is none of this command's business
            // and must not be able to lose it. The operator's point, and it covers a case the exit
            // code never could: an ssh session that dies takes this process with it, and a
            // credential collected only at the end dies with it too.
            final java.util.concurrent.atomic.AtomicReference<Credential> early =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<Result> storedEarly =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final Ending ending = new Ending();
            final Path into = watched;
            final java.util.concurrent.atomic.AtomicReference<Integer> exited =
                    new java.util.concurrent.atomic.AtomicReference<>();
            watcher =
                    Thread.ofVirtual()
                            .start(
                                    RunningTelemetry.carried(
                                            () ->
                                                    store.watchFor(
                                                            podman,
                                                            agent,
                                                            container,
                                                            configDirectory,
                                                            into,
                                                            early,
                                                            storedEarly,
                                                            ended,
                                                            ending,
                                                            opener,
                                                            copies.resolve("exit"),
                                                            exited)));

            final int ran;
            LoginSweeps.Waited waited = LoginSweeps.Waited.ENDED;
            if (detached == null) {
                ran = context.exec().applyAsInt(host.commandLine(arguments));
            } else {
                final int up = context.exec().applyAsInt(host.commandLine(arguments));
                if (up != 0) {
                    return failed(
                            Outcome.FAILED,
                            "the login container could not be started - podman exited with " + up);
                }
                // Named once it runs, so a second start is given a container it can attach to.
                Files.writeString(named, container);
                detached.started().accept(container);
                waited = waited(context, podman, host, container, detached);
                ran = 0;
            }
            // A login still running when 'podman run' returned was left with the detach key. Seen
            // and recorded here, before the watch is told to stop: from this moment the watch takes
            // nothing it finds, so a look it began before the detach stores nothing behind it. A
            // watch that took the credential first stopped the container itself, and 'podman run'
            // returned for that.
            // A login that has exited is held for its last look, and a detach key pressed in that
            // moment is a person leaving a finished login: the look below takes what it wrote.
            final @Nullable Integer finished =
                    detached == null
                            ? exitOf(podman, container, copies.resolve("exit-seen"))
                            : null;
            if (finished != null) {
                exited.compareAndSet(null, finished);
            }
            final LoginStore.Ending.Left left =
                    detached == null && finished == null
                            ? ending.detach(() -> podman.containers().runs(container))
                            : LoginStore.Ending.Left.STAYED;

            // Let the watch finish before looking ourselves: a watch still asking the agent for the
            // credential while this asks it too made the second call fail now and then ("Call to
            // ... ExtractCredential failed", the suite, 2026-10-04), and a watch that found it a
            // moment late is a login stored all the same.
            ended.set(true);
            settle(watcher, context.limits());
            if (waited == LoginSweeps.Waited.CLOSED) {
                // The last look below decides alone: a watch that hangs stores nothing behind it.
                ending.close();
            }
            // The login's own exit, as the holding process recorded it: 'podman run' ends with
            // the stop that followed.
            final int code = exited.get() != null ? exited.get() : ran;

            // What the agent wrote is not copied out - the person ended the login. The terminal is
            // given back first: a full-screen login page detached from leaves its own screen on,
            // and the line that says it was cancelled was lost in it.
            if (left != LoginStore.Ending.Left.STAYED) {
                podman.containers().remove(container);
                out.print(TERMINAL_RESET);
                out.flush();
                // A runtime that cannot say whether the login still ran stores nothing, as if the
                // person had left, but is no ending of theirs.
                return left == LoginStore.Ending.Left.LEFT
                        ? failed(
                                Outcome.CANCELLED,
                                "the login was ended from this terminal; its container is removed"
                                        + " and nothing was stored")
                        : failed(
                                Outcome.FAILED,
                                "whether the login still ran could not be asked of the runtime;"
                                        + " its container is removed and nothing was stored");
            }

            return store.collected(
                    podman,
                    agent,
                    container,
                    configDirectory,
                    opener,
                    detached,
                    out,
                    collected,
                    early,
                    storedEarly,
                    code,
                    waited);

        } catch (java.io.IOException | RuntimeException ex) {
            return failed(Outcome.FAILED, String.valueOf(ex.getMessage()));
        } finally {
            // The credential was in the copies, and so was every copy the watch made: the agent's
            // whole config directory. Left in /tmp, one directory per login stayed behind with it
            // (found on the test machine, 2026-10-04). The watch is let finish first, so it copies
            // nothing in after.
            ended.set(true);
            if (watcher != null) {
                settle(watcher, context.limits());
            }
            deleteTree(copies);
            try {
                Files.deleteIfExists(named);
            } catch (java.io.IOException ex) {
                // Read only while the lock is held, which ends with this login.
            }
        }
    }

    /**
     * What gives the terminal back after an agent's full-screen login: the main screen, the cursor,
     * plain text, the whole scroll region, line wrapping, no mouse reporting, and a cleared screen.
     */
    static final String TERMINAL_RESET =
            "\033[?1049l\033[?25h\033[0m\033[r\033[?7h\033[?1000l\033[?1002l\033[?1003l\033[?1006l"
                    + "\033[H\033[2J";

    /**
     * Where the login container's holding process says how the login exited: not a secret, so in
     * the container's own layer.
     */
    static final String EXIT_MARKER = "/tmp/porelo-login-exit";

    /**
     * How long a login container holds its memory after the login ended, should nothing collect it:
     * the watch stops it at once, and a watch that failed must not keep it for ever.
     */
    static final java.time.Duration HOLDING = java.time.Duration.ofMinutes(5);

    /**
     * Runs the login and keeps the container, and the tmpfs its sign-in lies in, until it is
     * collected: a tmpfs is gone with its container, so the last look must come before the stop.
     * The login stays the foreground of the terminal; its exit code goes to {@link #EXIT_MARKER}. A
     * stop after the login ended ends the wait at once.
     *
     * @param command The login.
     * @param note What the attached terminal is told before the login, or {@code null}.
     * @param limits The factors how long it holds follows.
     * @return The container's command.
     */
    static List<String> holding(
            final List<String> command,
            final @Nullable String note,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final List<String> wrapped = new ArrayList<>();
        wrapped.add("/bin/sh");
        wrapped.add("-c");
        wrapped.add(
                (note == null ? "" : saying(limits))
                        + "\"$@\"; code=$?; printf '%s\\n' \"$code\" > "
                        + EXIT_MARKER
                        + "; trap 'exit 0' TERM; "
                        + ShellSeconds.sleep(limits.machines(HOLDING))
                        + " & wait");
        wrapped.add("porelo-login");
        if (note != null) {
            wrapped.add(note);
        }
        wrapped.addAll(command);
        return wrapped;
    }

    /** How long a note waits for the terminal it is meant for before it is said all the same. */
    static final java.time.Duration ATTACHING = java.time.Duration.ofSeconds(30);

    /**
     * Shell that says its first argument once a terminal is attached, and drops it: what a detached
     * container prints before that is shown to nobody. A pseudo-terminal nobody attached to has no
     * size.
     *
     * @param limits The factors how long it waits follows.
     * @return The shell, ending in a separator.
     */
    static String saying(final org.fuin.porelo.wire.LimitFactors limits) {
        return "n=0; while [ \"$n\" -lt "
                + ShellSeconds.whole(limits.machines(ATTACHING))
                + " ] && [ \"$(stty size 2>/dev/null || echo '0 0')\" = '0 0' ]; do n=$((n+1));"
                + " sleep 1; done; printf '%s\\n\\n' \"$1\"; shift; ";
    }

    /**
     * The tmpfs a login's config directory is: owner-only, owned by the agent's user, with what the
     * image put there copied in.
     *
     * @param configDirectory As the agent declares it.
     * @return The {@code --mount} value.
     */
    static String inMemory(final String configDirectory) {
        return "type=tmpfs,destination=" + inContainer(configDirectory) + ",tmpfs-mode=0700,chown";
    }

    /**
     * Returns a declared config directory as it is inside the container.
     *
     * <p><strong>Not {@code VaultImportCommand.expand}.</strong> That resolves {@code ~} against
     * this machine's home, which is right when reading a directory on the node and wrong here by
     * one user: the agent runs as {@code agent} inside the image, so {@code ~/.agent-a} is {@code
     * /home/agent/.agent-a} there and {@code /home/somebody/.agent-a} on the node. Copying from the
     * second would find nothing and report a login that produced no credential.
     *
     * @param declared The directory as the agent's manifest writes it.
     * @return The absolute path inside the container.
     */
    static String inContainer(String declared) {
        return declared.startsWith("~") ? AGENT_HOME + declared.substring(1) : declared;
    }

    /**
     * Returns what to hand {@code podman cp} so the config directory's CONTENTS are copied.
     *
     * <p><strong>This is why a login has never stored anything.</strong> {@code podman cp
     * container:/home/agent/.agent-a target} copies the directory itself, leaving {@code
     * target/.agent-a/.credentials.json} - while the extractor is handed {@code target} and looks
     * for {@code target/.credentials.json}, one level up from where the file is. So every login
     * found nothing, said "it may have been cancelled", and was believed.
     *
     * <p>The trailing {@code /.} is the difference, measured against podman rather than read: with
     * it, the contents land directly in the target. Nobody had measured a login end to end - It was
     * said of the agent's side, and it was true of Porelo's.
     *
     * @param declared What the agent declares as its config directory.
     * @return The source for a copy, whose contents land in the target.
     */
    static String contentsOf(String declared) {
        return inContainer(declared) + "/.";
    }

    /**
     * Returns image lines installing something for the agent to "open a browser" with.
     *
     * <p><strong>Without this the login stops dead.</strong> An agent asked to authenticate tries
     * to open a browser - through {@code xdg-open}, {@code sensible-browser} or {@code $BROWSER} -
     * and a container has none of them and no display. Measured: the attempt neither succeeds nor
     * reports anything, so the person is left at a prompt that never continues, in a container they
     * did not know how to leave.
     *
     * <p>The shim is not a browser and does not pretend to be one. It prints the URL, loudly, which
     * is exactly what somebody sitting at a different machine needs - and the same trick works for
     * any agent, because all three names are the standard ones.
     *
     * <p>{@code BROWSER} is left unset because it can change the agent's chosen sign-in flow. An
     * agent calling one of the standard browser commands still gets its URL printed.
     *
     * @return Lines to run as root while the login image is built.
     */
    static java.util.List<String> browserShim() {
        final java.util.List<String> script =
                java.util.List.of(
                        "#!/bin/sh",
                        "# Opens nothing. Writes the address where the person can see it, and says"
                                + " which",
                        "# port the login will answer on, so their own machine can forward it.",
                        "url=$1",
                        "rest=${url#*localhost%3A}",
                        "if [ \"$rest\" = \"$url\" ]; then rest=${url#*localhost:}; fi",
                        "if [ \"$rest\" = \"$url\" ]; then port=; else port=${rest%%[!0-9]*}; fi",
                        "printf \"\\n=== Open this in a browser on your own machine: ===\\n\"",
                        "# OSC 8, so a terminal that renders hyperlinks offers it with a press. The"
                                + " plain",
                        "# text is printed too, for a terminal that does not.",
                        "# BEL rather than ESC-backslash to close them: both are valid, the first"
                                + " needs",
                        "# no backslash at all, and a backslash through a shell inside a RUN line"
                                + " inside",
                        "# a Java string is where this went wrong the first time - it printed a"
                                + " literal",
                        "# n where a newline belonged.",
                        "# id=porelo-login marks it as OURS. A program may print links of its own -"
                                + " an",
                        "# agent that also offers a code flow prints one - and a client that cannot"
                                + " tell",
                        "# them apart can only guess which to put first. The mark says this is the"
                                + " page",
                        "# the login is waiting on, the same way the forward marker says the port.",
                        "printf \"\\033]8;id=porelo-login;%s\\007%s\\033]8;;\\007\\n"
                                + "\" \"$url\" \"$url\"",
                        "# And the port, said rather than left to be read out of the query string.",
                        "if [ -n \"$port\" ]; then printf \"\\033]5379;forward;%s\\007\" \"$port\";"
                                + " fi",
                        "if [ -n \"$port\" ]; then",
                        "  printf \"    it will answer on localhost:%s of the machine\\n"
                                + "\\n"
                                + "\" \"$port\"",
                        "fi");
        final String encoded =
                java.util.Base64.getEncoder()
                        .encodeToString(
                                String.join("\n", script)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        final java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("# There is no browser in here and no display. Anything trying to open one gets");
        lines.add("# this instead. It is written base64 because the quoting of the escape");
        lines.add("# sequences through a RUN line is unreadable either way, and a blob with the");
        lines.add("# script printed above it is honest about what it is. Line by line:");
        for (final String line : script) {
            lines.add("#   " + line);
        }
        lines.add("RUN echo " + encoded + " | base64 -d > /usr/local/bin/xdg-open \\");
        lines.add("    && chmod 0755 /usr/local/bin/xdg-open \\");
        lines.add("    && ln -sf /usr/local/bin/xdg-open /usr/local/bin/sensible-browser \\");
        lines.add("    && ln -sf /usr/local/bin/xdg-open /usr/local/bin/www-browser");
        return java.util.List.copyOf(lines);
    }

    /**
     * Returns this machine's name, for the forward somebody may have to set up.
     *
     * <p>Printed rather than left as {@code <this machine>}: whoever needs the command is already
     * doing something fiddly, and a line they can edit beats one they have to compose.
     *
     * @return The host name, or a placeholder when it cannot be read.
     */
    private static String hostname() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.net.UnknownHostException ex) {
            return "<this machine>";
        }
    }

    /** Makes the login command before its watch starts, with the declared config held in memory. */
    private static List<String> commandFor(
            final PoreloContext context,
            final Signing agent,
            final List<String> command,
            final String configDirectory,
            final @Nullable String note,
            final @Nullable Detached detached,
            final String image,
            final String container) {
        // The node's own network, so a login that redirects to a port on localhost reaches
        // something. That is more access than a task ever gets, and it is why this container is
        // removed rather than kept: it exists for the seconds a login takes.
        final List<String> arguments = new ArrayList<>(List.of("run"));
        if (detached != null) {
            // Killed when it is stopped: the shell that holds it takes no other signal while the
            // login runs, and an abandoned one then stayed for the whole wait of a stop. What the
            // login wrote is collected before.
            arguments.addAll(List.of("--detach", "--stop-signal", "KILL"));
        } else {
            // Porelo's own way out of a login screen that ignores Ctrl-C: ends 'podman run'
            // and leaves the container running, which is how a detach is told apart below.
            arguments.addAll(List.of("--detach-keys", DETACH_KEYS));
        }
        arguments.addAll(
                List.of(
                        "--interactive",
                        "--tty",
                        // Its terminal shows the code a person pastes and the account's name, and
                        // podman would write all of it to the journal.
                        "--log-driver",
                        "none",
                        "--network",
                        "host",
                        "--label",
                        AGENT_LABEL + "=" + agent.name(),
                        "--name",
                        container,
                        // The sign-in is written to memory, not to the container's layer.
                        "--mount",
                        inMemory(configDirectory),
                        image));
        arguments.addAll(holding(command, note, context.limits()));
        return arguments;
    }
}
