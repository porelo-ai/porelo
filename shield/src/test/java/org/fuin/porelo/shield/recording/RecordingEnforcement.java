package org.fuin.porelo.shield.recording;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.Enforced;
import org.fuin.porelo.shield.EnforcementException;
import org.jspecify.annotations.Nullable;

/**
 * An enforcement that records each call as a line and answers what a test chose: a second
 * implementation of the interface, beside the nft one, for the callers' tests.
 */
public final class RecordingEnforcement implements EgressEnforcement {

    /** Each call, in order, as {@code <method> <container or destination>}. */
    public final List<String> calls = new ArrayList<>();

    /** What a probe answers, where {@link #probing} is not set. */
    public ProbeResult probe = new ProbeResult.Holds();

    /** What runs a probe instead, where a test needs it to tell its listeners. */
    public @Nullable TaskNetwork probing;

    /** Whether a task's container runs; a handle is rebuilt only for one that does. */
    public boolean running = true;

    /** Why rebuilding a handle fails, or {@code null} when it does not. */
    public @Nullable String lost;

    /**
     * What rebuilding a handle throws as the runtime's own failure, such as a container runtime
     * that could not answer, or {@code null} when it does not.
     */
    public @Nullable RuntimeException failing;

    /** What runs as a handle allows a destination, after it is recorded; may throw. */
    public @Nullable Runnable allowing;

    /** What runs as a handle takes a destination back, after it is recorded; may throw. */
    public @Nullable Runnable withdrawing;

    /** What {@link Enforced#verify} answers. */
    public List<String> differences = List.of();

    /** Why a handle's verify fails, or {@code null} when it answers {@link #differences}. */
    public @Nullable String unverifiable;

    /** How long a probe may run. */
    public Duration deadline = Duration.ofSeconds(6);

    private final Path states;

    /**
     * Constructor.
     *
     * @param states Where each container's state directory is, by its name.
     */
    public RecordingEnforcement(final Path states) {
        this.states = states;
    }

    /** What the enforcement requires of the machine. */
    public List<Requirement> requirements = List.of();

    @Override
    public List<Requirement> requirements() {
        calls.add("requirements");
        return requirements;
    }

    @Override
    public Prepared prepare(final Path state, final EgressRules rules) {
        calls.add("prepare " + state.getFileName());
        return new Prepared(state.resolve("ruleset.nft"), state.resolve("dns.conf"), rules);
    }

    /** Which runs go on, by their marks; a handle is rebuilt by a mark only for one that does. */
    public java.util.function.Predicate<RunMark> runs = run -> true;

    @Override
    public Optional<Enforced> enforced(final String container, final RunMark run) {
        calls.add("enforced " + container + " run " + run);
        if (!runs.test(run)) {
            return Optional.empty();
        }
        return handle(container);
    }

    @Override
    public Optional<Enforced> enforced(final String container) {
        calls.add("enforced " + container);
        return handle(container);
    }

    private Optional<Enforced> handle(final String container) {
        final String why = lost;
        if (why != null) {
            throw new EnforcementException(why);
        }
        final RuntimeException failure = failing;
        if (failure != null) {
            throw failure;
        }
        if (!running) {
            return Optional.empty();
        }
        return Optional.of(
                new Enforced() {
                    @Override
                    public String container() {
                        return container;
                    }

                    @Override
                    public void allow(final Destination destination) {
                        calls.add("allow " + destination.address());
                        final Runnable then = allowing;
                        if (then != null) {
                            then.run();
                        }
                    }

                    @Override
                    public void withdraw(final Destination destination) {
                        calls.add("withdraw " + destination.address());
                        final Runnable then = withdrawing;
                        if (then != null) {
                            then.run();
                        }
                    }

                    @Override
                    public List<String> verify(final EgressRules rules) {
                        calls.add("verify " + container);
                        return verified();
                    }

                    @Override
                    public List<String> verify(final Path recordedRules) {
                        calls.add("verify " + container + " " + recordedRules.getFileName());
                        return verified();
                    }
                });
    }

    /** What a handle's verify answers: {@link #differences}, or the failure a test chose. */
    private List<String> verified() {
        final String why = unverifiable;
        if (why != null) {
            throw new EnforcementException(why);
        }
        return differences;
    }

    @Override
    public Path blocked(final String container) {
        return states.resolve(container).resolve("events.jsonl");
    }

    @Override
    public ProbeResult probe(
            final String container,
            final TaskNetwork.Target target,
            final TaskNetwork.Listening listening) {
        calls.add("probe " + container);
        final TaskNetwork network = probing;
        return network == null ? probe : network.probe(container, target, listening);
    }

    @Override
    public Duration deadline() {
        return deadline;
    }
}
