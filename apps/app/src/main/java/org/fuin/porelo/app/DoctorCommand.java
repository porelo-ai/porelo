package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.PoreloVersion;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.hardening.ProcessHardening;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Reports what the binary can see of its own environment.
 *
 * <p>Of hardening it says what the running daemon has, since that process holds the vault's
 * secrets; the downcalls themselves are reached by the broker and the ssh agent, which call them
 * before reading a secret, and checked by the build's FFM check.
 */
@Command(
        name = "doctor",
        mixinStandardHelpOptions = true,
        description =
                "Reports paths, the daemon's hardening, what it offers and protects a task with,"
                        + " and whether a task can run here.")
public class DoctorCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    private static final String PRIVATE_FILES = "private files";

    /** Where the running processes are. */
    private static final java.nio.file.Path PROC = java.nio.file.Path.of("/proc");

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @picocli.CommandLine.Option(
            names = "--json",
            description =
                    "Every finding as one JSON object, from the same checks as the text, for a"
                            + " program to read.")
    private boolean json;

    @picocli.CommandLine.Option(
            names = "--color",
            paramLabel = "<when>",
            description =
                    "auto, always or never. Default: ${DEFAULT-VALUE} - colour on a terminal unless"
                            + " NO_COLOR is set.")
    private String color = "auto";

    /** Whether this report is coloured, decided once per run. */
    private boolean colour;

    /**
     * Asks the daemon at a socket what it offers and protects a task with; throws when none
     * answers.
     */
    private final java.util.function.Function<java.nio.file.Path, MachineReadiness.Described>
            describing;

    /** Asks the daemon at its socket over the wire. */
    public DoctorCommand() {
        this(MachineReadiness::describedAt);
    }

    /**
     * Asks the daemon as given.
     *
     * @param describing Asks the daemon at a socket what it offers and protects a task with; throws
     *     when none answers.
     */
    DoctorCommand(
            final java.util.function.Function<java.nio.file.Path, MachineReadiness.Described>
                    describing) {
        this.describing = describing;
    }

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Returns whether the report is coloured: as the command says, else on a terminal unless {@code
     * NO_COLOR} is set.
     *
     * @param mode {@code auto}, {@code always} or {@code never}.
     * @param terminal Whether standard output is a terminal.
     * @param noColor {@code NO_COLOR}, or {@code null} when it is not set; set at all, even empty,
     *     it means none.
     * @return Whether to colour.
     */
    static boolean colours(
            final String mode,
            final boolean terminal,
            final @org.jspecify.annotations.Nullable String noColor) {
        return switch (mode) {
            case "always" -> true;
            case "never" -> false;
            default -> terminal && noColor == null;
        };
    }

    /**
     * Returns a line's start in its state's colour: a failure red, a warning yellow, what is fine
     * green. Only the colour is added; the words are what a reader without colour reads.
     *
     * @param text What to colour.
     * @param state What the probe found.
     * @param colour Whether this report is coloured.
     * @return The text, coloured or as it was.
     */
    static String painted(final String text, final Probe.State state, final boolean colour) {
        if (!colour) {
            return text;
        }
        final String code =
                switch (state) {
                    case MISSING -> "31";
                    case DEGRADED, UNKNOWN -> "33";
                    case OK -> "32";
                };
        return "\u001b[" + code + "m" + text + "\u001b[0m";
    }

    static Probe messages(
            final PoreloContext context, final java.util.function.Predicate<String> answers) {
        return MachineReadiness.messages(context, answers);
    }

    static boolean answersAt(final String reach) {
        return MachineReadiness.answersAt(reach);
    }

    /** Public for the tests that use it, which live in another package. */
    public static String repositories(final ProjectSummary project) {
        return MachineReadiness.repositories(project);
    }

    static Probe privateFiles(final LooseFiles looseFiles) {
        return MachineReadiness.privateFiles(looseFiles);
    }

    static Probe holds(final java.nio.file.Path root) {
        return MachineReadiness.holds(root);
    }

    static Probe forges(final java.util.List<ForgeAdapters.Described> forges) {
        return MachineReadiness.forges(forges);
    }

    static Probe appArmor(
            final org.fuin.porelo.wire.AppArmorProfile.State state, final String label) {
        return MachineReadiness.appArmor(state, label);
    }

    private java.util.List<java.nio.file.Path> agentLocations() {
        return new MachineReadiness(context).agentLocations();
    }

    /**
     * Reports binaries that are installed and never run, naming what hides each one.
     *
     * <p>Both halves are the finding. "This copy is unused" sends an operator looking for the one
     * that is used; found on a real machine as yesterday's build in the data directory, silently
     * winning over the packaged one. Nothing is printed when nothing is shadowed - a line that is
     * always there is a line nobody reads.
     *
     * @param out Where to write.
     */
    private void printShadowed(PrintWriter out) {
        final java.util.List<String[]> notes = shadowed();
        if (notes.isEmpty()) {
            return;
        }
        out.println();
        for (final String[] note : notes) {
            out.println(painted(note[0], Probe.State.DEGRADED, colour) + " " + note[1]);
            out.println("         " + note[2]);
        }
    }

    private java.util.List<String[]> shadowed() {
        return new MachineReadiness(context).shadowed();
    }

    static Probe daemon(
            java.nio.file.Path socket,
            String own,
            java.util.function.Function<java.nio.file.Path, String> versionOf) {
        return MachineReadiness.daemon(socket, own, versionOf);
    }

    static String versionAt(java.nio.file.Path socket) {
        return MachineReadiness.versionAt(socket);
    }

    java.util.List<Probe> probes() {
        return new MachineReadiness(context).probes();
    }

    java.util.List<Probe> reported() {
        final java.util.List<Probe> quick = new java.util.ArrayList<>();
        try (Beside<Probe> proving = proving()) {
            quick(quick::add, proving::start);
            return MachineReadiness.reported(quick, proving.found());
        }
    }

    /** The proof beside the other checks, not started yet. */
    private Beside<Probe> proving() {
        return new Beside<>("porelo-doctor-proof", this::proof);
    }

    void quick(final java.util.function.Consumer<Probe> finished, final Runnable listed) {
        new MachineReadiness(context).quick(finished, listed);
    }

    Probe proof() {
        return new MachineReadiness(context).proof();
    }

    /** Public for the tests that use it, which live in another package. */
    public static java.util.List<Probe> within(
            final java.util.concurrent.Callable<java.util.List<Probe>> question,
            final java.time.Duration limit) {
        return MachineReadiness.within(question, limit);
    }

    static @org.jspecify.annotations.Nullable Probe messagesWaiting(final PoreloContext context) {
        return MachineReadiness.messagesWaiting(context);
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        if (json) {
            return json(out);
        }
        // A terminal only: piped or written to a file, the report carries no escape codes.
        final java.io.Console console = System.console();
        colour = colours(color, console != null && console.isTerminal(), System.getenv("NO_COLOR"));
        final XdgPaths paths = context.paths().xdg();
        out.println("config   " + paths.config());
        out.println("data     " + paths.data());
        out.println("state    " + paths.state());
        // Only when there is something in it. A line naming an empty log on every healthy machine
        // teaches people to skip the line, and then it says nothing on the day it matters.
        if (java.nio.file.Files.isRegularFile(context.paths().failureLog())) {
            out.println(
                    painted("failures", Probe.State.DEGRADED, colour)
                            + " "
                            + context.paths().failureLog()
                            + " - a command failed unexpectedly");
        }
        out.println("runtime  " + paths.runtime());

        out.println();
        out.println("hooks    " + context.paths().binaryDirectory());
        for (final java.nio.file.Path location : agentLocations()) {
            out.println("agents   " + location);
        }
        printShadowed(out);

        out.println();
        final java.util.List<Probe> probes = new java.util.ArrayList<>();
        try (Beside<Probe> proving = proving()) {
            quick(
                    probe -> {
                        probes.add(probe);
                        printProbe(out, probe);
                        out.flush();
                    },
                    proving::start);
            out.printf("%-19s proving: starting a throwaway task%n", NetworkBlockProof.NAME);
            out.flush();
            final Probe proof = proving.found();
            printProbe(out, proof);
            probes.add(proof);
        }

        out.println();
        // The daemon holds the vault's secrets; this process holds none, and nothing hardens it.
        out.println(
                "daemon dumpable     "
                        + DaemonHardening.read(context.runner(), PROC, SetupCommand.DAEMON).said());
        out.println(
                "hardening covers    "
                        + (ProcessHardening.appliesToWholeProcess()
                                ? "the whole process"
                                : "this thread only"));
        // The daemon alone knows what it registered, so its answer is printed as it gave it.
        final java.nio.file.Path socket = context.paths().daemonSocket();
        try {
            final MachineReadiness.Described described = describing.apply(socket);
            out.println("functions           " + listed(described.functions()));
            out.println("protections         " + listed(described.protections()));
        } catch (final RuntimeException ex) {
            out.println(
                    "functions           not known: no answer from the daemon at "
                            + org.fuin.porelo.app.cli.TerminalText.line(socket.toString())
                            + " ("
                            + org.fuin.porelo.app.cli.TerminalText.line(
                                    String.valueOf(ex.getMessage()))
                            + ")");
        }

        out.flush();

        return exit(probes);
    }

    /** The daemon's words on one line, each made printable: they come from another process. */
    private static String listed(final java.util.List<String> words) {
        return words.isEmpty()
                ? "none"
                : words.stream()
                        .map(org.fuin.porelo.app.cli.TerminalText::line)
                        .collect(java.util.stream.Collectors.joining(", "));
    }

    private void printProbe(final PrintWriter out, final Probe probe) {
        out.printf(
                "%s %s%s%n",
                painted(String.format("%-19s", probe.name()), probe.state(), colour),
                probe.healthy() ? "" : painted(probe.state().name(), probe.state(), colour) + " - ",
                probe.detail());
        if (!probe.healthy()) {
            // Indented under the finding so the next action stays beside the failure.
            out.println("                    -> " + probe.action());
        }
    }

    /**
     * Returns the exit code for a report, the same for the text and the JSON.
     *
     * @param probes The findings.
     * @return 69 when anything is missing, 1 when hardening covers one thread only or a file is
     *     readable by others, 0 otherwise.
     */
    private static int exit(final java.util.List<Probe> probes) {
        return exit(probes, ProcessHardening.appliesToWholeProcess());
    }

    /**
     * Says the exit code.
     *
     * @param probes The findings.
     * @param wholeProcess Whether hardening covers the whole process.
     * @return The code.
     */
    static int exit(final java.util.List<Probe> probes, final boolean wholeProcess) {
        // Anything missing means a task will fail, or run without something it needs and say
        // nothing - hooks that never load a firewall being the worst of them. Degraded and unknown
        // do not fail the command: the machine works, and the report says how well.
        if (!MachineReadiness.ready(probes)) {
            return 69;
        }

        // On a JVM this is a warning, in the shipped binary it must never appear.
        // A machine that can run tasks, and whose files others can read: not "not ready", which the
        // daemon says too, and not fine.
        final boolean loose =
                probes.stream()
                        .anyMatch(
                                probe ->
                                        PRIVATE_FILES.equals(probe.name())
                                                && probe.state() == Probe.State.DEGRADED);
        return wholeProcess && !loose ? 0 : 1;
    }

    /**
     * Writes the report as one JSON object: the same probes as the text, with the proof after the
     * machine's checks, the notes beneath them, the paths and the process's hardening. No colour,
     * whatever {@code --color} says: a program reads it.
     *
     * @param out Where to write.
     * @return The exit code, the text's.
     */
    private int json(final PrintWriter out) {
        final XdgPaths paths = context.paths().xdg();
        final java.util.Map<String, Object> report = new java.util.LinkedHashMap<>();
        report.put("version", PoreloVersion.version());
        // Before the checks, as the text says it: a line this run logs is not an earlier failure.
        final boolean failures = java.nio.file.Files.isRegularFile(context.paths().failureLog());
        final java.util.List<Probe> probes = reported();
        report.put(
                "findings",
                probes.stream()
                        .map(
                                probe -> {
                                    final java.util.Map<String, Object> finding =
                                            new java.util.LinkedHashMap<>();
                                    finding.put("check", probe.name());
                                    finding.put("state", probe.state().name());
                                    finding.put("detail", probe.detail());
                                    finding.put("remedy", probe.healthy() ? null : probe.action());
                                    return (Object) finding;
                                })
                        .toList());
        final java.util.List<Object> notes = new java.util.ArrayList<>();
        if (failures) {
            notes.add(
                    java.util.Map.of(
                            "kind",
                            "failures",
                            "file",
                            context.paths().failureLog().toString(),
                            "detail",
                            "a command failed unexpectedly"));
        }
        for (final String[] note : shadowed()) {
            notes.add(java.util.Map.of("kind", note[0], "file", note[1], "detail", note[2]));
        }
        report.put("notes", notes);
        final java.util.Map<String, Object> where = new java.util.LinkedHashMap<>();
        where.put("config", paths.config().toString());
        where.put("data", paths.data().toString());
        where.put("state", paths.state().toString());
        where.put("runtime", paths.runtime().toString());
        where.put("hooks", context.paths().binaryDirectory().toString());
        where.put("agents", agentLocations().stream().map(java.nio.file.Path::toString).toList());
        report.put("paths", where);
        final java.util.Map<String, Object> process = new java.util.LinkedHashMap<>();
        final DaemonHardening daemon =
                DaemonHardening.read(context.runner(), PROC, SetupCommand.DAEMON);
        final java.util.Map<String, Object> daemonState = new java.util.LinkedHashMap<>();
        daemonState.put("pid", daemon.pid());
        daemonState.put("dumpable", daemon.state().name().toLowerCase(java.util.Locale.ROOT));
        process.put("daemon", daemonState);
        process.put("wholeProcess", ProcessHardening.appliesToWholeProcess());
        report.put("process", process);
        // Left out where no daemon answers: a list would say what is offered, and nothing was.
        try {
            final MachineReadiness.Described described =
                    describing.apply(context.paths().daemonSocket());
            report.put("functions", described.functions());
            report.put("protections", described.protections());
        } catch (final RuntimeException ex) {
            // Said in the text's line; the JSON carries neither key.
        }
        out.println(org.fuin.porelo.contracts.base.Json.write(report));
        out.flush();
        return exit(probes);
    }
}
