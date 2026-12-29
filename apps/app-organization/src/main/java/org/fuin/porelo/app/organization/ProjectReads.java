package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationUnreachable.Cause;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Reads the projects' own repositories side by side, within one limit for all of them, so that one
 * forge that hangs costs its own project's number and no other.
 */
final class ProjectReads {

    /** How many are read at once. */
    private static final int AT_ONCE = 8;

    /** How long all the reads of one answer may take together. */
    static final Duration LIMIT = Duration.ofSeconds(20);

    /** How long a project is not read again, whatever came of its last read. */
    static final Duration AGE = Duration.ofMinutes(10);

    /** How long a read called off has to end its git and to clear its folder. */
    private static final Duration END = Duration.ofSeconds(2);

    private ProjectShowCommand.Files files = ProjectShowCommand.FORGE;

    private Duration limit = LIMIT;

    /**
     * Reads another way, for a test, which has no forge.
     *
     * @param other Reads a project's own file.
     * @param within How long all reads may take.
     */
    void through(final ProjectShowCommand.Files other, final Duration within) {
        files = other;
        limit = within;
    }

    /**
     * How long a project is not read again.
     *
     * @param limits The factors.
     * @return {@link #AGE} under {@code polling}.
     */
    static Duration age(final LimitFactors limits) {
        return limits.polling(AGE);
    }

    /** One project to read. */
    private record Wanted(
            String project,
            String address,
            List<OrganizationQuestions.SigningKey> keys,
            @Nullable Instant tried) {}

    /**
     * Reads every project that was not read lately, and keeps what came of it.
     *
     * @param machine The machine.
     * @param state The organization as it was checked just now: its keys judge what is read.
     * @throws IOException When the organization's address or the record cannot be read or written.
     */
    void read(final AccountContext machine, final OrganizationQuestions state) throws IOException {
        final long until = System.nanoTime() + machine.limits().services(limit).toNanos();
        // One at a time: a second one finds what the first has read, and asks no key again.
        FileLocks.holdingWithin(
                machine.paths().xdg().state().resolve("organization").resolve("project-reads.lock"),
                machine.limits().services(limit),
                machine.limits(),
                () -> {
                    if (until - System.nanoTime() > 0) {
                        read(machine, state, until);
                    }
                    return List.of();
                });
    }

    private void read(
            final AccountContext machine, final OrganizationQuestions state, final long until)
            throws IOException {
        final ProjectNumbers numbers = ProjectNumbers.of(machine);
        final List<Wanted> wanted = wanted(numbers.kept(), state, age(machine.limits()));
        final Map<String, String> reached = new LinkedHashMap<>();
        for (final Wanted each : wanted) {
            reached.put(each.project(), OrgAccess.reached(machine, each.address()));
        }
        final Map<String, ProjectNumbers.Outcome> came = new ConcurrentHashMap<>();
        final Map<String, Instant> began = new ConcurrentHashMap<>();
        final ExecutorService workers =
                Executors.newFixedThreadPool(
                        AT_ONCE,
                        RunningTelemetry.carrying(
                                Thread.ofPlatform()
                                        .daemon(true)
                                        .name("project-read-", 0)
                                        .factory()));
        boolean interrupted = false;
        try {
            for (final Wanted each : wanted) {
                workers.execute(
                        () -> {
                            final Instant now = Instant.now();
                            began.put(each.project(), now);
                            came.put(
                                    each.project(),
                                    outcome(
                                            machine,
                                            each,
                                            reached.getOrDefault(each.project(), each.address()),
                                            now));
                        });
            }
            workers.shutdown();
            workers.awaitTermination(until - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            interrupted = true;
        }
        // Taken before the rest is called off: a read that is only then ended did not answer.
        final Map<String, ProjectNumbers.Outcome> outcomes = new LinkedHashMap<>(came);
        workers.shutdownNow();
        for (final Wanted each : wanted) {
            final Instant start = began.get(each.project());
            if (start != null) {
                outcomes.putIfAbsent(
                        each.project(),
                        ProjectNumbers.Outcome.failed(each.address(), start, Cause.TIMEOUT));
            }
        }
        try {
            if (!interrupted) {
                workers.awaitTermination(END.toNanos(), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException ex) {
            interrupted = true;
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        numbers.keep(outcomes);
    }

    private ProjectNumbers.Outcome outcome(
            final AccountContext machine,
            final Wanted wanted,
            final String reached,
            final Instant began) {
        try {
            return ProjectNumbers.Outcome.of(
                    wanted.address(), began, files.read(machine, reached, wanted.keys()));
        } catch (IOException | RuntimeException ex) {
            return ProjectNumbers.Outcome.failed(wanted.address(), began, Cause.UNREACHABLE);
        }
    }

    /** Those never read first, then the longest ago: a limit that ends early leaves no one out. */
    private static List<Wanted> wanted(
            final ProjectNumbers.Kept kept, final OrganizationQuestions state, final Duration age) {
        final Instant now = Instant.now();
        final List<Wanted> wanted = new ArrayList<>();
        for (final OrganizationQuestions.Project each : state.getProjects()) {
            final String address = state.getProjectRepository(each.project()).orElse(null);
            if (!each.filed() || address == null) {
                continue;
            }
            final Instant tried = kept.tried(each.project(), address);
            // A time to come is of a clock set back since, and says nothing.
            if (tried == null || tried.isAfter(now) || !tried.plus(age).isAfter(now)) {
                wanted.add(
                        new Wanted(
                                each.project(), address, state.signingKeys(each.project()), tried));
            }
        }
        wanted.sort(
                Comparator.comparing(
                        Wanted::tried, Comparator.nullsFirst(Comparator.naturalOrder())));
        return wanted;
    }
}
