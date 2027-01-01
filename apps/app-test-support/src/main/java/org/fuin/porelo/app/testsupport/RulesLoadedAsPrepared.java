package org.fuin.porelo.app.testsupport;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.Enforced;
import org.fuin.porelo.shield.EnforcementException;
import org.fuin.porelo.shield.NftEgressEnforcement;

/**
 * The enforcement of a test whose task starts or resumes with no network namespace to list: the
 * rules loaded in a task are always the ones prepared, the test's runtime alone answers the probe,
 * with no firewall that could count a query, and every other call is the nftables enforcement's
 * every context has.
 *
 * <p>Allowing or withdrawing a destination goes to the nftables enforcement's handle, and fails
 * with an {@link EnforcementException} for a task it finds no process of, as a stopped one: never
 * silently doing nothing, so a test that changes a task's block passes only where the change was
 * made.
 *
 * <p>For a test that is about something else than the check of the loaded rules: one about that
 * check hands its own enforcement, whose answer it chooses.
 */
public final class RulesLoadedAsPrepared implements EgressEnforcement {

    private final EgressEnforcement nft;

    private final PoreloContext context;

    private final java.util.function.Consumer<String> compared;

    private RulesLoadedAsPrepared(
            final PoreloContext context, final java.util.function.Consumer<String> compared) {
        this.context = context;
        this.compared = compared;
        this.nft =
                new NftEgressEnforcement(
                        context.runner(),
                        context::runtime,
                        context.paths().tasks()::containerState);
    }

    /**
     * Returns the context with this enforcement.
     *
     * @param context The test's context.
     * @return The same context, whose tasks' loaded rules are always the prepared ones.
     */
    public static PoreloContext on(final PoreloContext context) {
        return context.withEnforcement(RulesLoadedAsPrepared::of);
    }

    /**
     * Returns this enforcement for a context, as {@link PoreloContext#withEnforcement} asks it.
     *
     * @param context The context it is asked by.
     * @return The enforcement.
     */
    public static EgressEnforcement of(final PoreloContext context) {
        return of(context, container -> {});
    }

    /**
     * Returns this enforcement for a context, which tells each comparison of a task's loaded rules.
     *
     * @param context The context it is asked by.
     * @param compared Takes the task whose rules are compared.
     * @return The enforcement.
     */
    public static EgressEnforcement of(
            final PoreloContext context, final java.util.function.Consumer<String> compared) {
        return new RulesLoadedAsPrepared(context, compared);
    }

    @Override
    public List<Requirement> requirements() {
        return nft.requirements();
    }

    @Override
    public Prepared prepare(final Path state, final EgressRules rules) throws IOException {
        return nft.prepare(state, rules);
    }

    @Override
    public Optional<Enforced> enforced(final String container, final RunMark run) {
        return nft.enforced(container, run);
    }

    @Override
    public Optional<Enforced> enforced(final String container) {
        return Optional.of(
                new Enforced() {
                    @Override
                    public String container() {
                        return container;
                    }

                    @Override
                    public void allow(final Destination destination) {
                        running(container).allow(destination);
                    }

                    @Override
                    public void withdraw(final Destination destination) {
                        running(container).withdraw(destination);
                    }

                    @Override
                    public List<String> verify(final EgressRules rules) {
                        compared.accept(container);
                        return List.of();
                    }

                    @Override
                    public List<String> verify(final Path recordedRules) {
                        compared.accept(container);
                        return List.of();
                    }
                });
    }

    /**
     * Returns the nftables handle of a running task.
     *
     * @param container The task.
     * @return Its handle.
     * @throws EnforcementException If the task has no process, so no namespace whose block a change
     *     could reach.
     */
    private Enforced running(final String container) {
        return nft.enforced(container)
                .orElseThrow(
                        () ->
                                new EnforcementException(
                                        container
                                                + " is not running, so its block cannot be"
                                                + " changed"));
    }

    @Override
    public Path blocked(final String container) {
        return nft.blocked(container);
    }

    @Override
    public ProbeResult probe(
            final String container,
            final TaskNetwork.Target target,
            final TaskNetwork.Listening listening) {
        return context.runtime().network().probe(container, target, listening);
    }

    @Override
    public Duration deadline() {
        return nft.deadline();
    }
}
