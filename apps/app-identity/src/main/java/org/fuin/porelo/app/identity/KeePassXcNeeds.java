package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.WindowsFolders;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;

/**
 * What making a key into KeePassXC needs, read without changing anything and before any password is
 * asked. Nothing here opens a database or asks KeePassXC to do anything.
 */
public final class KeePassXcNeeds {

    /** The name of the need that says whether KeePassXC is installed with its agent extension. */
    static final String EXTENSION = "keepassxc-extension";

    /** The name of the need that says whether an agent answers. */
    static final String AGENT = "ssh-agent";

    /** How {@code keepassxc-cli.exe} ends where Windows finds a library of it nowhere. */
    static final int NO_LIBRARY = -1073741515;

    /** What an administrator does about an agent of Windows that is switched off. */
    static final String SERVICE =
            "an administrator switches on the Windows service OpenSSH Authentication Agent";

    private static final String ABSENT = " is not installed";

    private static final String OWN_AGENT = ", or keep your key in an ssh-agent of your own";

    /** How a need stands. */
    public enum State {
        /** It is met. */
        READY,
        /** It is not met, and making a key cannot work. */
        MISSING,
        /** Nothing can say; making a key goes on, and this is said. */
        CANNOT_TELL
    }

    /**
     * One need.
     *
     * @param name What it is called.
     * @param state How it stands.
     * @param detail What was found.
     * @param next What a person does about it.
     */
    public record Need(String name, State state, String detail, String next) {

        /**
         * This need as {@code doctor} shows it, which never makes a machine not ready: a person
         * with an agent of their own and no KeePassXC can run tasks.
         *
         * @return The probe.
         */
        public Probe probe() {
            if (absent()) {
                return Probe.ok(name, detail + ", which only --keepassxc needs");
            }
            return switch (state) {
                case READY -> Probe.ok(name, detail);
                case MISSING -> Probe.degraded(name, detail, next);
                case CANNOT_TELL -> Probe.unknown(name, detail, next);
            };
        }

        /**
         * Tells whether this says KeePassXC is not installed at all.
         *
         * @return Whether it does.
         */
        boolean absent() {
            return EXTENSION.equals(name) && state == State.MISSING && detail.endsWith(ABSENT);
        }
    }

    private KeePassXcNeeds() {}

    /**
     * Reads the needs on this machine.
     *
     * @param context The machine.
     * @return The needs in the order a person meets them; without KeePassXC, only that it is not
     *     there.
     */
    public static List<Need> read(final AccountContext context) {
        return read(context, KeePassXcPrograms.here(), KeePassXcNeeds::runs);
    }

    /**
     * Reads them.
     *
     * @param context The machine.
     * @param programs KeePassXC's programs.
     * @param running Whether KeePassXC runs.
     * @return The needs in the order a person meets them; without KeePassXC, only that it is not
     *     there.
     */
    static List<Need> read(
            final AccountContext context,
            final KeePassXcPrograms programs,
            final Function<AccountContext, State> running) {
        final List<Need> needs = new ArrayList<>();
        final Need extension = extension(context, programs);
        needs.add(extension);
        if (extension.absent()) {
            return List.copyOf(needs);
        }
        needs.add(settings(context, programs.system()));
        needs.add(
                switch (running.apply(context)) {
                    case READY -> new Need("keepassxc-running", State.READY, "it runs", "");
                    case MISSING ->
                            new Need(
                                    "keepassxc-running",
                                    State.MISSING,
                                    "KeePassXC is not running",
                                    "start it" + OWN_AGENT);
                    case CANNOT_TELL ->
                            new Need(
                                    "keepassxc-running",
                                    State.CANNOT_TELL,
                                    "cannot tell whether KeePassXC runs",
                                    "see that it does");
                });
        needs.add(agent(context, context.environment().apply("SSH_AUTH_SOCK"), programs.system()));
        return List.copyOf(needs);
    }

    /**
     * Tells whether a KeePassXC of this account runs, by its process's name alone. Its own answer
     * would lock its databases, and it keeps other processes from reading where its program lies.
     *
     * @param context The machine.
     * @return How it stands.
     */
    static State runs(final AccountContext context) {
        if (HostSystem.current() != HostSystem.WINDOWS) {
            return listed(context);
        }
        try {
            return tasks(context, WindowsFolders.system().resolve("tasklist.exe"));
        } catch (IOException ex) {
            return State.CANNOT_TELL;
        }
    }

    /**
     * Asks Windows' own {@code tasklist}, which names a process by its program's name: Java names
     * it by the program's place, which KeePassXC keeps back.
     *
     * @param context The machine.
     * @param program The whole path of {@code tasklist}.
     * @return How it stands.
     */
    static State tasks(final AccountContext context, final Path program) {
        final CommandResult listed;
        try {
            listed = context.runner().run(Command.of(program.toString(), "/FO", "CSV", "/NH"));
        } catch (CommandException ex) {
            return State.CANNOT_TELL;
        }
        // The first field of a line is the program's name; a line of words has no quotes.
        return listed.successful()
                ? among(
                        listed.standardOutput()
                                .lines()
                                .filter(line -> line.indexOf('"') == 0 && line.indexOf('"', 1) > 0)
                                .map(line -> line.substring(1, line.indexOf('"', 1)))
                                .toList())
                : State.CANNOT_TELL;
    }

    /** Asks {@code ps}, which every other system has. */
    static State listed(final AccountContext context) {
        final CommandResult listed;
        try {
            listed =
                    context.runner()
                            .run(
                                    Command.of("ps", "-x", "-o", "comm=")
                                            .withEnvironment(Map.of("LC_ALL", "C")));
        } catch (CommandException ex) {
            return State.CANNOT_TELL;
        }
        return listed.successful()
                ? among(listed.standardOutput().lines().toList())
                : State.CANNOT_TELL;
    }

    /** Looks for KeePassXC among the programs that run; a list of none was no answer. */
    static State among(final List<String> programs) {
        if (programs.stream().allMatch(String::isEmpty)) {
            return State.CANNOT_TELL;
        }
        return programs.stream().anyMatch(KeePassXcNeeds::isKeePassXc)
                ? State.READY
                : State.MISSING;
    }

    /**
     * Tells KeePassXC by the name of its process, under a wrapper's name too, from its tools.
     *
     * @param command The name, or the program.
     * @return Whether it is KeePassXC itself, which macOS and Windows write with capitals.
     */
    static boolean isKeePassXc(final String command) {
        final String whole = command.strip().toLowerCase(Locale.ROOT);
        final String name =
                whole.substring(Math.max(whole.lastIndexOf('/'), whole.lastIndexOf('\\')) + 1);
        return name.contains("keepassxc") && !name.contains("-cli") && !name.contains("-proxy");
    }

    private static Need extension(final AccountContext context, final KeePassXcPrograms programs) {
        final Path missing = programs.missing();
        if (missing != null) {
            return notInstalled(missing, programs.system());
        }
        final String refused = programs.refusal();
        if (refused != null) {
            return new Need(
                    EXTENSION,
                    State.MISSING,
                    "KeePassXC is not started, since it would get your master password: "
                            + AnswerText.printable(refused),
                    "put that right" + OWN_AGENT);
        }
        final String tell = "cannot tell whether KeePassXC has its SSH agent extension";
        final CommandResult said;
        try {
            said = context.runner().run(programs.call(context, programs.cli(), "--debug-info"));
        } catch (CommandException ex) {
            return notInstalled(programs.cli(), programs.system());
        }
        if (said.exitCode() == 126 || said.exitCode() == 127) {
            return notInstalled(programs.cli(), programs.system());
        }
        if (said.exitCode() == NO_LIBRARY) {
            return new Need(
                    EXTENSION,
                    State.MISSING,
                    "keepassxc-cli does not start, a Windows library is missing",
                    "install Microsoft's Visual C++ runtime, vc_redist.x64.exe in KeePassXC's"
                            + " folder");
        }
        final String words = said.standardOutput() + said.standardError();
        // KeePassXC's own language setting outranks the locale, and only the list's lines stay
        // alike.
        if (said.successful() && words.lines().anyMatch(KeePassXcNeeds::namesTheAgent)) {
            return new Need(EXTENSION, State.READY, "it has its SSH agent extension", "");
        }
        if (!said.successful() || !words.contains("Enabled extensions:")) {
            return new Need(EXTENSION, State.CANNOT_TELL, tell, "look in KeePassXC's own About");
        }
        return new Need(
                EXTENSION,
                State.MISSING,
                "this KeePassXC has no SSH agent extension",
                install(programs.system()) + OWN_AGENT);
    }

    private static boolean namesTheAgent(final String line) {
        return line.startsWith("- ") && line.toUpperCase(Locale.ROOT).contains("SSH");
    }

    private static Need notInstalled(final Path program, final HostSystem system) {
        return new Need(
                EXTENSION,
                State.MISSING,
                AnswerText.printable(program.toString()) + ABSENT,
                install(system)
                        + ", since one that lies elsewhere is not used, or give --key with a key"
                        + " your ssh agent serves already");
    }

    private static String install(final HostSystem system) {
        return switch (system) {
            case LINUX -> "install KeePassXC from the package keepassxc-full";
            case MACOS -> "install KeePassXC into /Applications";
            case WINDOWS -> "install KeePassXC with its installer, for every account";
        };
    }

    /** KeePassXC's own settings; other install forms keep them elsewhere, so absent is unknown. */
    private static Need settings(final AccountContext context, final HostSystem system) {
        final String name = "keepassxc-settings";
        final String turnOn = "in KeePassXC: Settings, SSH Agent, Enable SSH Agent integration";
        final @Nullable Path file = settingsFile(context.environment(), system);
        final List<String> lines;
        try {
            lines =
                    file == null || !Files.isRegularFile(file)
                            ? List.of()
                            : Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return cannotTell(name, turnOn);
        }
        if (lines.isEmpty()) {
            return cannotTell(name, turnOn);
        }
        if (!chosen(lines, "Enabled", false)) {
            return new Need(name, State.MISSING, "KeePassXC's agent integration is off", turnOn);
        }
        if (system == HostSystem.WINDOWS) {
            final String choose =
                    "in KeePassXC: Settings, SSH Agent, choose Use OpenSSH and not Use Pageant";
            if (!chosen(lines, "UseOpenSSH", false)) {
                return new Need(
                        name,
                        State.MISSING,
                        "KeePassXC does not give its keys to Windows' own agent, since Use"
                                + " OpenSSH is not chosen",
                        choose);
            }
            if (chosen(lines, "UsePageant", true)) {
                return new Need(
                        name,
                        State.MISSING,
                        "KeePassXC gives its keys to Pageant, since Use Pageant is chosen",
                        choose);
            }
        }
        return new Need(name, State.READY, "KeePassXC's agent integration is on", "");
    }

    private static Need cannotTell(final String name, final String turnOn) {
        return new Need(
                name,
                State.CANNOT_TELL,
                "cannot tell whether KeePassXC's agent integration is on: its settings were not"
                        + " found here",
                "see that it is on, " + turnOn);
    }

    /** Where KeePassXC keeps its settings on a system; {@code null} without the folder's name. */
    static @Nullable Path settingsFile(
            final Function<String, @Nullable String> environment, final HostSystem system) {
        final String ini = "keepassxc.ini";
        if (system == HostSystem.WINDOWS) {
            final String roaming = environment.apply("APPDATA");
            return roaming == null || roaming.isBlank() ? null : Path.of(roaming, "KeePassXC", ini);
        }
        final String home = environment.apply("HOME");
        final Path account = home != null && home.startsWith("/") ? Path.of(home) : null;
        if (system == HostSystem.MACOS) {
            return account == null
                    ? null
                    : account.resolve(Path.of("Library", "Application Support", "KeePassXC", ini));
        }
        final String config = environment.apply("XDG_CONFIG_HOME");
        if (config != null && config.startsWith("/")) {
            return Path.of(config, "keepassxc", ini);
        }
        return account == null ? null : account.resolve(Path.of(".config", "keepassxc", ini));
    }

    /** One choice of the agent's section; KeePassXC writes no line for what it holds by itself. */
    private static boolean chosen(
            final List<String> lines, final String choice, final boolean unwritten) {
        boolean inside = false;
        for (final String line : lines) {
            final String kept = line.strip();
            if (kept.startsWith("[")) {
                inside = kept.equals("[SSHAgent]");
            } else if (inside && kept.startsWith(choice + "=")) {
                return kept.substring(choice.length() + 1).equals("true");
            }
        }
        return unwritten;
    }

    private static Need agent(
            final AccountContext context, final @Nullable String socket, final HostSystem system) {
        if (system == HostSystem.WINDOWS) {
            return socket != null && KeePassXcKey.answers(context, socket)
                    ? new Need(AGENT, State.READY, "Windows' own ssh agent answers", "")
                    : new Need(
                            AGENT,
                            State.MISSING,
                            "Windows' own ssh agent does not answer",
                            SERVICE);
        }
        final String start = "start an ssh-agent, and name it in SSH_AUTH_SOCK";
        if (socket == null || socket.isEmpty()) {
            return new Need(AGENT, State.MISSING, "SSH_AUTH_SOCK names no agent", start);
        }
        return KeePassXcKey.answers(context, socket)
                ? new Need(AGENT, State.READY, "an agent answers at SSH_AUTH_SOCK", "")
                : new Need(AGENT, State.MISSING, "no agent answers at SSH_AUTH_SOCK", start);
    }
}
