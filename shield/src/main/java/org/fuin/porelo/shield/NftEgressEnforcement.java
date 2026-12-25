package org.fuin.porelo.shield;

import static java.util.stream.Collectors.joining;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.wire.EgressInterfaces;
import org.fuin.porelo.wire.OwnAddresses;
import org.fuin.porelo.wire.ReaderEvents;
import org.fuin.porelo.wire.SystemProgram;
import org.jspecify.annotations.Nullable;

/**
 * The block as nftables in the task's own network namespace enforces it: a ruleset the nft hook
 * loads as the container starts, and the reader hook's record of what the ruleset logged before it
 * dropped it. Names are not its matter: a task's resolver and proxy decide them on this host, at
 * endpoints the ruleset opens.
 *
 * <p>A handle holds the {@link TaskEntry} of the run it was made for, asked of the runtime each
 * time a handle is rebuilt, and asks whether that run still goes on before every {@code nsenter}
 * and again as soon as each {@code nft} command returns: a run replaced meanwhile, or one the
 * runtime cannot answer for, fails the change, which may have reached the replacement's namespace.
 *
 * <p>Its allow sets hold addresses, each opened over TCP on every port the task's rules open: a
 * handle takes only a destination of {@link Destination#host} form, and refuses one with another
 * protocol or a port of its own, which the sets cannot express, before anything runs.
 */
public final class NftEgressEnforcement implements EgressEnforcement {

    /** The file the hook loads the firewall's rules from. */
    public static final String RULES_FILE = "ruleset.nft";

    private static final String TABLE = "table netdev porelo {";

    private static final String CHAIN = "chain egress {";

    /** Where the rules stand, as nft shows one interface and several. */
    private static final Pattern HOOKED =
            Pattern.compile(
                    "type filter hook egress (?:device (\\S+)|devices = \\{ ([^}]*) \\}) (.*)");

    /** The first kernel whose network interfaces have the hook the rules stand on. */
    private static final String KERNEL = "5.16";

    private static final String PORTS = "set allowed_ports {";

    private final CommandRunner runner;

    private final Supplier<ContainerRuntime> runtime;

    private final Function<String, Path> states;

    private final Function<String, Path> programs;

    /** Where the kernel shows its processes. */
    private final Path proc;

    /**
     * Constructor.
     *
     * @param runner Runs {@code nsenter} and {@code nft}.
     * @param runtime Answers for the task's container and probes it; asked for only when a task is
     *     acted on, so what the enforcement requires is answered without one.
     * @param states The state directory of each container.
     */
    public NftEgressEnforcement(
            final CommandRunner runner,
            final Supplier<ContainerRuntime> runtime,
            final Function<String, Path> states) {
        this(runner, runtime, states, SystemProgram::find, Path.of("/proc"));
    }

    NftEgressEnforcement(
            final CommandRunner runner,
            final Supplier<ContainerRuntime> runtime,
            final Function<String, Path> states,
            final Function<String, Path> programs,
            final Path proc) {
        this.runner = runner;
        this.runtime = runtime;
        this.states = states;
        this.programs = programs;
        this.proc = proc;
    }

    /**
     * Returns what this machine needs: {@code nft} for a task's block to load, and {@code nsenter}
     * to change a running task's block.
     *
     * @return The requirements, in the order a machine check reports them.
     */
    @Override
    public List<Requirement> requirements() {
        return List.of(
                new Requirement.Program(
                        Requirement.Need.BLOCK,
                        "nft",
                        "nft",
                        "a container comes up with no firewall ruleset",
                        KERNEL),
                new Requirement.Program(
                        Requirement.Need.CHANGE,
                        "nsenter",
                        "nsenter",
                        "nothing can enter a container's network namespace,"
                                + " so a clearance decision cannot be applied to a running task"));
    }

    @Override
    public Prepared prepare(final Path state, final EgressRules rules) throws IOException {
        final Path ruleset = state.resolve(RULES_FILE);
        Files.writeString(ruleset, rules.ruleset(), StandardCharsets.UTF_8);
        return new Prepared(ruleset, rules);
    }

    @Override
    public Optional<Enforced> enforced(final String container) {
        // One runtime answers for the handle from here on, however the supplier builds it.
        final ContainerRuntime asked = runtime.get();
        final TaskProcesses processes = processesOf(asked, container);
        final Optional<String> id;
        final Optional<TaskEntry> entry;
        try {
            id = asked.containers().idOf(container);
            // Confirmed absent, or a task name with no record: nothing of that name is asked again.
            entry =
                    id.isEmpty()
                            ? Optional.empty()
                            : TaskEntry.current(asked.containers(), processes, id.get());
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            // No "no block" for a task that may still run: a withdrawal would take a name out of
            // the records while the firewall still lets the task reach it.
            final EnforcementException failure =
                    new EnforcementException(
                            "whether "
                                    + container
                                    + " still runs could not be asked of the runtime, so its"
                                    + " block cannot be changed: "
                                    + java.util.Objects.requireNonNullElse(
                                            ex.getMessage(), "runtime did not answer"));
            failure.initCause(ex);
            throw failure;
        }
        if (id.isEmpty() || entry.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Handle(container, id.get(), entry.get()));
    }

    @Override
    public Optional<Enforced> enforced(final String container, final RunMark run) {
        final ContainerRuntime asked = runtime.get();
        final TaskEntry entry =
                TaskEntry.of(asked.containers(), processesOf(asked, container), run)
                        .orElseThrow(
                                () ->
                                        new EnforcementException(
                                                "the run of "
                                                        + container
                                                        + " is not one this runtime named, so its"
                                                        + " block cannot be changed"));
        return switch (entry.ask()) {
            case ENDED -> Optional.empty();
            case RUNS -> Optional.of(new Handle(container, container, entry));
            case UNANSWERED ->
                    throw new EnforcementException(
                            "whether the run of "
                                    + container
                                    + " still goes on could not be asked of the runtime, so its"
                                    + " block cannot be changed");
        };
    }

    /**
     * Returns the runtime's processes, through which a task's network is entered, or refuses the
     * change before anything is asked or run where the runtime tells none.
     */
    private static TaskProcesses processesOf(final ContainerRuntime asked, final String container) {
        return asked.processes()
                .orElseThrow(
                        () ->
                                new EnforcementException(
                                        "the block of "
                                                + container
                                                + " cannot be changed: this machine's container"
                                                + " runtime has no process role, so no task's"
                                                + " network can be entered"));
    }

    @Override
    public Path blocked(final String container) {
        return states.apply(container).resolve(ReaderEvents.FILE);
    }

    @Override
    public ProbeResult probe(
            final String container,
            final TaskNetwork.Target target,
            final TaskNetwork.Listening listening) {
        Handle handle = null;
        List<String> asked = List.of();
        RefusedQueries before = null;
        String uncounted = "the task does not run";
        try {
            handle = (Handle) enforced(container).orElse(null);
            if (handle != null) {
                // Read once the run is known: an earlier run's record names addresses of its own.
                final Set<String> own = OwnAddresses.read(states.apply(container));
                // A query to an address of the task's own never leaves the task, so nothing
                // refuses it.
                asked =
                        target.upstreams().stream()
                                .distinct()
                                .filter(each -> !own.contains(each))
                                .toList();
                before = asked.isEmpty() ? RefusedQueries.NONE : handle.counting(asked);
            }
        } catch (RuntimeException ex) {
            uncounted = String.valueOf(ex.getMessage());
        }
        // Also without the counts: what the task reached is said whatever they show.
        final ProbeResult result = runtime.get().network().probe(container, target, listening);
        if (!(result instanceof ProbeResult.Holds)) {
            return result;
        }
        if (handle == null || before == null) {
            return uncounted(uncounted);
        }
        final RefusedQueries after;
        try {
            if (asked.isEmpty()) {
                // Nothing to count, but what was probed must be the run whose addresses were read.
                handle.stillHeld();
                return result;
            }
            after = handle.counted();
        } catch (RuntimeException ex) {
            return uncounted(ex.getMessage());
        }
        final List<String> unshown = after.notRisen(before, asked);
        return unshown.isEmpty()
                ? result
                : new ProbeResult.Unreadable(
                        "the firewall counted no refused query to "
                                + String.join(", ", unshown)
                                + ", so it is not shown to be closed; run 'porelo doctor', and"
                                + " start again");
    }

    private static ProbeResult uncounted(final @Nullable String why) {
        return new ProbeResult.Unreadable(
                "the queries its firewall refuses could not be counted, so the upstream resolvers"
                        + " are not shown to be closed: "
                        + why);
    }

    @Override
    public Duration deadline() {
        return runtime.get().network().deadline();
    }

    /**
     * Returns what the ruleset holds that a task's start decides: its chain, the interfaces it
     * stands on and the ports an allowed address is opened on. The allowed addresses are left out,
     * since they grow while the task runs.
     *
     * @param listing A ruleset, as the hook loads it or as {@code nft list ruleset} shows it.
     * @return Its decided lines, or empty when it holds no table of Porelo's with its chain.
     */
    static List<String> decided(final String listing) {
        final List<String> table = block(lines(listing), TABLE);
        final List<String> chain = block(table, CHAIN);
        if (chain.isEmpty()) {
            // Ports alone open and close nothing.
            return List.of();
        }
        final List<String> decided = new ArrayList<>();
        block(table, PORTS).stream()
                .filter(line -> line.startsWith("elements"))
                .forEach(decided::add);
        chain.stream().map(NftEgressEnforcement::hooked).forEach(decided::add);
        return List.copyOf(decided);
    }

    /**
     * Writes the line that names the interfaces in one form, whatever their number and order, and
     * whether nft shows them in quotes.
     */
    private static String hooked(final String line) {
        final Matcher said = HOOKED.matcher(line);
        if (!said.matches()) {
            return line;
        }
        final String names = said.group(1) == null ? said.group(2) : said.group(1);
        return "type filter hook egress devices = { "
                + Stream.of(names.split(","))
                        .map(name -> '"' + name.strip().replace("\"", "") + '"')
                        .sorted()
                        .collect(joining(", "))
                + " } "
                + said.group(3);
    }

    static List<String> lines(final String text) {
        return text.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    /** The lines inside the block a line opens, without its opening and closing lines. */
    static List<String> block(final List<String> lines, final String opening) {
        final int start = lines.indexOf(opening);
        if (start < 0) {
            return List.of();
        }
        final List<String> inside = new ArrayList<>();
        int depth = 1;
        for (int i = start + 1; i < lines.size(); i++) {
            final String line = lines.get(i);
            depth += count(line, '{') - count(line, '}');
            if (depth <= 0) {
                return inside;
            }
            inside.add(line);
        }
        // An unclosed block is not a ruleset nft printed.
        return List.of();
    }

    private static int count(final String line, final char wanted) {
        return (int) line.chars().filter(c -> c == wanted).count();
    }

    /** A running task's block, bound to the run its handle was made for. */
    private final class Handle implements Enforced {

        /** The task as it was named, for what is said. */
        private final String named;

        private final String container;

        private final TaskEntry entry;

        private Handle(final String named, final String container, final TaskEntry entry) {
            this.named = named;
            this.container = container;
            this.entry = entry;
        }

        @Override
        public String container() {
            return container;
        }

        /**
         * {@inheritDoc}
         *
         * @throws EnforcementException Also for a destination of other than {@link
         *     Destination#host} form, before anything runs.
         */
        @Override
        public void allow(final Destination destination) {
            expressible(destination);
            policy().allow(destination);
            stillHeld();
        }

        /**
         * {@inheritDoc}
         *
         * @throws EnforcementException Also for a destination of other than {@link
         *     Destination#host} form, before anything runs.
         */
        @Override
        public void withdraw(final Destination destination) {
            expressible(destination);
            policy().withdraw(destination);
            stillHeld();
        }

        /** Refuses what the allow sets cannot hold: a protocol but TCP, or a port of its own. */
        private void expressible(final Destination destination) {
            if (destination.protocol() != Destination.Protocol.TCP) {
                throw new EnforcementException(
                        "the block of "
                                + container
                                + " opens addresses over TCP alone, so "
                                + destination.protocol()
                                + " to "
                                + destination.address()
                                + " cannot be changed");
            }
            if (destination.port() != Destination.EVERY_OPEN_PORT) {
                throw new EnforcementException(
                        "the block of "
                                + container
                                + " opens an address on every port its rules open, so port "
                                + destination.port()
                                + " of "
                                + destination.address()
                                + " alone cannot be changed");
            }
        }

        @Override
        public List<String> verify(final EgressRules rules) {
            return compared(rules.ruleset());
        }

        @Override
        public List<String> verify(final Path recordedRules) {
            final String recorded;
            try {
                recorded = Files.readString(recordedRules, StandardCharsets.UTF_8);
            } catch (IOException | java.io.UncheckedIOException ex) {
                throw new EnforcementException(
                        "the rules the start of "
                                + container
                                + " recorded cannot be read at "
                                + recordedRules
                                + ", so its loaded rules cannot be compared with them");
            }
            if (decided(recorded).isEmpty()) {
                // An empty or cut record is no decision: compared with an empty listing, it would
                // pass a namespace that holds no rules at all.
                throw new EnforcementException(
                        "the rules the start of "
                                + container
                                + " recorded at "
                                + recordedRules
                                + " hold no table of Porelo's with its chain, so its loaded"
                                + " rules cannot be compared with them");
            }
            return compared(recorded);
        }

        /**
         * Returns the interfaces the hook recorded as it loaded the rules on them.
         *
         * @throws EnforcementException If the record is missing, empty or holds anything but names,
         *     each once, so that nothing says which interfaces the rules have to stand on.
         */
        private List<String> recorded() {
            try {
                return EgressInterfaces.read(states.apply(named));
            } catch (IOException | java.io.UncheckedIOException ex) {
                throw new EnforcementException(
                        "the network interfaces the rules of "
                                + container
                                + " were loaded on cannot be read from their record, so its loaded"
                                + " rules cannot be compared: "
                                + ex.getMessage());
            }
        }

        /** Returns a prepared ruleset's decided lines, standing on these interfaces. */
        private List<String> standing(final String prepared, final List<String> interfaces) {
            try {
                return decided(EgressInterfaces.filled(prepared, interfaces));
            } catch (IOException ex) {
                throw new EnforcementException(
                        "the loaded rules of "
                                + container
                                + " cannot be compared: "
                                + ex.getMessage());
            }
        }

        /** Returns the interfaces the task has now, which the rules have to stand on, every one. */
        private List<String> present() {
            try {
                return EgressInterfaces.of(
                        EgressInterfaces.table(proc, entered(entry.enter(pid -> pid))));
            } catch (IOException ex) {
                throw new EnforcementException(
                        "the network interfaces "
                                + container
                                + " has cannot be read, so its loaded rules cannot be compared: "
                                + ex.getMessage());
            }
        }

        /**
         * Lists the loaded rules and the interfaces in the task's namespace and names how they
         * differ from a prepared ruleset on the recorded interfaces.
         */
        private List<String> compared(final String prepared) {
            final List<String> recorded = recorded();
            final List<String> expected = standing(prepared, recorded);
            final List<String> listing =
                    entered(
                            entry.inNetwork(
                                    List.of(programs.apply("nft").toString(), "list", "ruleset"),
                                    programs));
            final List<String> loaded =
                    decided(runner.runOrFail(Command.of(listing)).standardOutput());
            final List<String> present = present();
            // What was listed is that process's only while it still runs.
            stillHeld();
            if (loaded.isEmpty()) {
                return List.of("no table of Porelo's with its chain is loaded in " + container);
            }
            final List<String> differences = new ArrayList<>();
            if (!present.equals(recorded)) {
                // An interface that came after the rules were loaded has none of them.
                differences.add(
                        "the task's network interfaces are "
                                + String.join(", ", present)
                                + ", not "
                                + String.join(", ", recorded)
                                + " as its rules were loaded");
            }
            expected.stream()
                    .filter(line -> !loaded.contains(line))
                    .forEach(line -> differences.add("missing: " + line));
            loaded.stream()
                    .filter(line -> !expected.contains(line))
                    .forEach(line -> differences.add("not decided: " + line));
            if (differences.isEmpty() && !expected.equals(loaded)) {
                differences.add("the loaded rules are in another order");
            }
            return List.copyOf(differences);
        }

        /**
         * Has the queries to these resolvers counted from now on, and returns the counts so far: an
         * address counted before keeps its count.
         */
        private RefusedQueries counting(final List<String> resolvers) {
            nft(RefusedQueries.asking(resolvers));
            return counted();
        }

        /** Returns the counts of the refused queries as they stand. */
        private RefusedQueries counted() {
            final String listing = nft(List.of("list", "table", "netdev", "porelo"));
            // What was listed is that process's only while it still runs.
            stillHeld();
            return RefusedQueries.of(listing);
        }

        private String nft(final List<String> arguments) {
            final List<String> command = new ArrayList<>();
            command.add(programs.apply("nft").toString());
            command.addAll(arguments);
            return runner.runOrFail(
                            Command.of(entered(entry.inNetwork(List.copyOf(command), programs))))
                    .standardOutput();
        }

        private EgressPolicy policy() {
            return new EgressPolicy(
                    runner, command -> entered(entry.inNetwork(command, programs)), programs);
        }

        /**
         * Fails a change once {@code nft} returned when the run is no longer the one this handle
         * has, or the runtime cannot say it is: the change may have reached the namespace of
         * another run.
         */
        private void stillHeld() {
            if (entry.ask() != RunAnswer.RUNS) {
                throw new EnforcementException(
                        "the run of "
                                + named
                                + " this handle was made for has ended or cannot be confirmed any"
                                + " more, so the change just made may have reached another"
                                + " process");
            }
        }

        /** The way into the run, built once the runtime confirmed it is still the handle's. */
        private <T> T entered(final Optional<T> way) {
            return way.orElseThrow(
                    () ->
                            new EnforcementException(
                                    "the run of "
                                            + named
                                            + " this handle was made for has ended or"
                                            + " cannot be confirmed any more, so its block"
                                            + " is not changed"));
        }
    }
}
