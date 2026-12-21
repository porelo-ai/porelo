package org.fuin.porelo.shield;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.wire.ReaderEvents;
import org.fuin.porelo.wire.SystemProgram;

/**
 * The block as nftables in the task's own network namespace enforces it: a ruleset the nft hook
 * loads as the container starts, a resolver that adds each address it answers to the allow sets,
 * and the reader hook's record of what the ruleset logged before it dropped it.
 *
 * <p>It alone holds the container's process id, asked of the runtime each time a handle is rebuilt
 * and checked against the instant that process started before every {@code nsenter} and again as
 * soon as each {@code nft} command returns: a process replaced meanwhile fails the change, which
 * may have reached the replacement's namespace.
 *
 * <p>Its allow sets hold addresses, each opened over TCP on every port the task's rules open: a
 * handle takes only a destination of {@link Destination#host} form, and refuses one with another
 * protocol or a port of its own, which the sets cannot express, before anything runs.
 */
public final class NftEgressEnforcement implements EgressEnforcement {

    /** The file the hook loads the firewall's rules from. */
    public static final String RULES_FILE = "ruleset.nft";

    /** The file the task's resolver reads. */
    public static final String RESOLVER_FILE = "dns.conf";

    private static final String TABLE = "table inet porelo {";

    private static final String CHAIN = "chain output {";

    private static final String PORTS = "set allowed_ports {";

    private final CommandRunner runner;

    private final Supplier<ContainerRuntime> runtime;

    private final Function<String, Path> states;

    private final Function<String, Path> programs;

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
        this(runner, runtime, states, SystemProgram::find);
    }

    NftEgressEnforcement(
            final CommandRunner runner,
            final Supplier<ContainerRuntime> runtime,
            final Function<String, Path> states,
            final Function<String, Path> programs) {
        this.runner = runner;
        this.runtime = runtime;
        this.states = states;
        this.programs = programs;
    }

    /**
     * Returns what this machine needs: a dnsmasq that fills the allow sets and {@code nft} for a
     * task's block to load, and {@code nsenter} to change a running task's block.
     *
     * @return The requirements, in the order a machine check reports them.
     */
    @Override
    public List<Requirement> requirements() {
        return List.of(
                new Requirement.ResolverSets(Requirement.Need.BLOCK, DnsmasqProbe::versionCommand),
                new Requirement.Program(
                        Requirement.Need.BLOCK,
                        "nft",
                        "nft",
                        "a container comes up with no firewall ruleset"),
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
        final Path resolver = rules.dns().writeTo(state.resolve(RESOLVER_FILE));
        return new Prepared(ruleset, resolver, rules);
    }

    @Override
    public Optional<Enforced> enforced(final String container) {
        // One runtime answers for the handle from here on, however the supplier builds it.
        final ContainerRuntime asked = runtime.get();
        final String id;
        try {
            id = asked.containers().idOf(container).orElse(container);
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            final EnforcementException failure =
                    new EnforcementException(
                            java.util.Objects.requireNonNullElse(
                                    ex.getMessage(), "runtime did not answer"));
            failure.initCause(ex);
            throw failure;
        }
        final Optional<TaskPid> process = asked.processes().processOf(id);
        if (process.isPresent()) {
            return Optional.of(new Handle(asked, id, process.get()));
        }
        if (!asked.containers().running(id)) {
            return Optional.empty();
        }
        throw new EnforcementException(
                "the process of "
                        + container
                        + " cannot be found though it runs, so its block cannot be changed");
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
        return runtime.get().network().probe(container, target, listening);
    }

    @Override
    public Duration deadline() {
        return runtime.get().network().deadline();
    }

    /**
     * Returns what the ruleset holds that a task's start decides: its output chain and the ports an
     * allowed address is opened on. The allowed addresses are left out, since they grow while the
     * task runs.
     *
     * @param listing A ruleset, as the hook loads it or as {@code nft list ruleset} shows it.
     * @return Its decided lines, or empty when it holds no table of Porelo's.
     */
    static List<String> decided(final String listing) {
        final List<String> table = block(lines(listing), TABLE);
        if (table.isEmpty()) {
            return List.of();
        }
        final List<String> decided = new ArrayList<>();
        block(table, PORTS).stream()
                .filter(line -> line.startsWith("elements"))
                .forEach(decided::add);
        decided.addAll(block(table, CHAIN));
        return List.copyOf(decided);
    }

    private static List<String> lines(final String text) {
        return text.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    /** The lines inside the block a line opens, without its opening and closing lines. */
    private static List<String> block(final List<String> lines, final String opening) {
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

    /** A running task's block, bound to the process its handle was made for. */
    private final class Handle implements Enforced {

        private final ContainerRuntime asked;

        private final String container;

        private final TaskPid process;

        private Handle(
                final ContainerRuntime asked, final String container, final TaskPid process) {
            this.asked = asked;
            this.container = container;
            this.process = process;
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
            return compared(decided(rules.ruleset()));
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
            final List<String> expected = decided(recorded);
            if (expected.isEmpty()) {
                // An empty or cut record is no decision: compared with an empty listing, it would
                // pass a namespace that holds no rules at all.
                throw new EnforcementException(
                        "the rules the start of "
                                + container
                                + " recorded at "
                                + recordedRules
                                + " hold no table of Porelo's, so its loaded rules cannot be"
                                + " compared with them");
            }
            return compared(expected);
        }

        /** Lists the loaded rules in the task's namespace and names how they differ. */
        private List<String> compared(final List<String> expected) {
            final List<String> loaded =
                    decided(
                            runner.runOrFail(
                                            Command.of(
                                                    NamespaceRunner.inNamespace(
                                                            checked(),
                                                            List.of(
                                                                    programs.apply("nft")
                                                                            .toString(),
                                                                    "list",
                                                                    "ruleset"),
                                                            programs)))
                                    .standardOutput());
            // What was listed is that process's only while it still runs.
            stillHeld();
            if (loaded.isEmpty()) {
                return List.of("no table of Porelo's is loaded in " + container);
            }
            final List<String> differences = new ArrayList<>();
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

        private EgressPolicy policy() {
            return new EgressPolicy(runner, checked(), programs);
        }

        /**
         * Fails a change once {@code nft} returned when the process is no longer the one this
         * handle has: the change may have reached the namespace of the one that took its place.
         */
        private void stillHeld() {
            if (!asked.processes().holds(process)) {
                throw new EnforcementException(
                        "the process of "
                                + container
                                + " is not the one that started at "
                                + process.started()
                                + " any more, so the change just made may have reached"
                                + " another process");
            }
        }

        /** The process id, once the runtime confirmed it is still the process this handle has. */
        private long checked() {
            if (!asked.processes().holds(process)) {
                throw new EnforcementException(
                        "the process of "
                                + container
                                + " is not the one that started at "
                                + process.started()
                                + " any more, so its block is not changed");
            }
            return process.pid();
        }
    }
}
