package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.Enforced;
import org.fuin.porelo.shield.NftEgressEnforcement;

/**
 * The check a start and every resume make once the task's container runs, before anything that
 * serves its agent starts or a session is handed out: the egress rules loaded in the task's network
 * namespace are the ones Porelo prepared. Only what a start decides is compared, the chain, the
 * interfaces it stands on and the ports; the addresses a grant or a clearance answer adds while the
 * task runs are no difference.
 *
 * <p>It fails closed: a container not found running, a process that changed under the listing, a
 * record that cannot be read and a runtime that could not say which process the task runs each
 * refuse as a difference does, never as verified and never as an internal error. The caller stops
 * the task, keeps it, and says the lines answered; the differences go to the task's hooks log too.
 *
 * <p>What it catches is drift between the record and the namespace: the record lies in the host's
 * state directory, which no task mounts, so an agent cannot rewrite both.
 */
final class EgressRulesCheck {

    /** The log in the task's state directory the hooks write, and this check beside them. */
    static final String HOOKS_LOG = "hooks.log";

    private final EgressEnforcement enforcement;

    private final Path state;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param enforcement The task's block, which lists what is loaded.
     * @param state The task's state directory.
     * @param clock Stamps the lines in the hooks log.
     */
    EgressRulesCheck(final EgressEnforcement enforcement, final Path state, final Clock clock) {
        this.enforcement = enforcement;
        this.state = state;
        this.clock = clock;
    }

    /**
     * Returns the check of a machine's task.
     *
     * @param context The machine.
     * @param container The task.
     * @return The check.
     */
    static EgressRulesCheck of(final PoreloContext context, final String container) {
        return new EgressRulesCheck(
                context.enforcement(),
                context.paths().tasks().containerState(container),
                Clock.systemUTC());
    }

    /**
     * Compares the loaded rules with the ones a start just prepared.
     *
     * @param container The task, running.
     * @param rules The rules its start decided.
     * @return What refuses the start, one line each, the last naming what to do; empty when the
     *     loaded rules are the prepared ones.
     */
    List<String> refused(final String container, final EgressRules rules) {
        return refused(container, handle -> handle.verify(rules));
    }

    /**
     * Compares the loaded rules with the ones the task's start recorded in its state: what a
     * resume, which prepares no rules, compares with. A missing or unreadable record refuses.
     *
     * @param container The task, running.
     * @return What refuses the resume, one line each, the last naming what to do; empty when the
     *     loaded rules are the recorded ones.
     */
    List<String> refusedAgainstRecord(final String container) {
        final Path recorded = state.resolve(NftEgressEnforcement.RULES_FILE);
        return refused(container, handle -> handle.verify(recorded));
    }

    private List<String> refused(
            final String container, final Function<Enforced, List<String>> verify) {
        final List<String> lines = new ArrayList<>();
        try {
            final Optional<Enforced> handle = enforcement.enforced(container);
            if (handle.isEmpty()) {
                lines.add(
                        container
                                + " is not running, so its egress rules were not verified and"
                                + " nothing was handed on");
            } else {
                for (final String difference : verify.apply(handle.get())) {
                    lines.add("the egress rules loaded in " + container + " differ: " + difference);
                }
            }
        } catch (RuntimeException ex) {
            // Not verified is not verified: the process changed under the listing, the record
            // cannot be read, the listing itself failed, or the runtime could not say which
            // process the task runs. Each refuses here, so the caller stops the task rather than
            // leave it running behind an internal error.
            lines.add(
                    "the egress rules loaded in "
                            + container
                            + " could not be verified: "
                            + String.valueOf(ex.getMessage()));
        }
        if (lines.isEmpty()) {
            return List.of();
        }
        lines.forEach(this::log);
        lines.add(
                "check this machine with 'porelo doctor'; the same lines are in "
                        + state.resolve(HOOKS_LOG));
        return List.copyOf(lines);
    }

    /** Appends one line to the hooks log; a log that cannot be written refuses no less. */
    private void log(final String line) {
        try {
            Files.writeString(
                    Files.createDirectories(state).resolve(HOOKS_LOG),
                    clock.instant() + " egress verify " + line + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND);
            restrict(state.resolve(HOOKS_LOG));
        } catch (IOException | UncheckedIOException | UnsupportedOperationException ex) {
            // Said on the start's output all the same; the log is only where it is kept.
        }
    }

    /** Keeps the log the account's own, as the hooks write it. */
    private static void restrict(final Path log) throws IOException {
        Files.setPosixFilePermissions(log, PosixFilePermissions.fromString("rw-------"));
    }
}
