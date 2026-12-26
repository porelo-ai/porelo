package org.fuin.porelo.app.project;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectRepositorySummary;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.UpstreamRecords;
import org.fuin.porelo.core.process.BoundedCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.UpstreamDistance;

/**
 * Measures, on a schedule, how far each project has fallen behind its upstream.
 *
 * <p><strong>Why a timer and not a reply field.</strong> An interface re-reads the project list
 * after anything that could have changed it - a task started, a push approved - so a field that
 * quietly fetched would turn ordinary use into network traffic nothing on screen accounts for, and
 * would make a list occasionally take thirty seconds for reasons nobody can see. An age can be
 * rendered. A hang cannot.
 *
 * <p><strong>Only in the real daemon.</strong> Started from {@code main}, never from the object
 * that builds the server, so nothing in a test reaches the network by existing.
 *
 * <p>Offline projects are never contacted: that is enforced in {@link UpstreamDistance}, where the
 * security class is, rather than here.
 */
public final class UpstreamWatch implements AutoCloseable {

    /** How often to look, when nothing says otherwise. */
    public static final Duration DEFAULT_INTERVAL = Duration.ofMinutes(15);

    /** Minutes between passes. {@code 0} turns the measuring off entirely. */
    public static final String INTERVAL_VARIABLE = "PORELO_UPSTREAM_MINUTES";

    private final PoreloContext context;

    private final Duration interval;

    private volatile boolean running = true;

    /** Where a host's files are; another place only in a test. */
    Path hostFiles = OrganizationProjects.HOST_FILES;

    /** Reads the host's central state, its files checked to be root's; another only in a test. */
    java.util.function.Supplier<HostCentral> central = HostCentral::published;

    /**
     * Constructor.
     *
     * @param context Where the paths and the projects come from.
     * @param interval How often to look. Zero or negative means never.
     */
    public UpstreamWatch(PoreloContext context, Duration interval) {
        this.context = context;
        this.interval = interval;
    }

    /**
     * Returns how often to look on this machine.
     *
     * <p>Overridable and switchable off, because a daemon that reaches the network on its own is
     * something an operator is entitled to refuse - on a metered connection, or on a machine that
     * is meant to be quiet.
     *
     * @param environment Reads an environment variable.
     * @return The interval, or {@link Duration#ZERO} when it is turned off.
     */
    public static Duration interval(java.util.function.UnaryOperator<String> environment) {
        final String said = environment.apply(INTERVAL_VARIABLE);
        if (said == null || said.isBlank()) {
            return DEFAULT_INTERVAL;
        }
        try {
            return Duration.ofMinutes(Long.parseLong(said.strip()));
        } catch (NumberFormatException ex) {
            // Not a reason to refuse to start a daemon. A misspelt variable falls back to the
            // default rather than turning a feature off silently, which is the failure that would
            // be discovered weeks later as "the number never updates".
            return DEFAULT_INTERVAL;
        }
    }

    /**
     * Measures every project once and records what it found.
     *
     * <p>Never throws: one upstream that is down, renamed or behind a credential nobody has must
     * not stop the others being measured.
     *
     * @return How many projects were looked at.
     */
    public int measureOnce() {

        final UpstreamRecords records =
                new UpstreamRecords(context.paths().projects().upstreamRecords());
        final ProjectInventory inventory = new ProjectInventory(context, hostFiles);
        final List<ProjectSummary> projects = inventory.projects();
        int looked = 0;

        for (final ProjectSummary summary : projects) {
            recordCentral(records, summary);
            if (summary.file() == null) {
                // Nothing to read a security class from. Left as it was rather than recorded as a
                // failure: it is not something anybody has to fix.
                continue;
            }
            for (final ProjectRepositorySummary repository : summary.repositories()) {
                if (repository.mirror().isEmpty()) {
                    // No mirror to compare. A repository that has never been used is not behind.
                    continue;
                }
                try {
                    // Once per repository, because each has its own mirror and its own upstream - a
                    // project's distance was never one number once it had a second repository, and
                    // reporting the first one's as the project's would be reporting a number that
                    // is right about one repository and shown against all of them.
                    final Project project =
                            GateSupport.project(context.projectReader(), Path.of(summary.file()));
                    records.putMeasured(
                            UpstreamRecords.key(summary.name(), repository.name()),
                            UpstreamDistance.measure(
                                    new BoundedCommandRunner(),
                                    Path.of(repository.mirror()),
                                    GateMode.of(project.securityClass()),
                                    GateSupport.credentials(
                                            context, summary.name(), repository.name()),
                                    context.limits()),
                            Path.of(repository.mirror()));
                    looked++;
                } catch (RuntimeException ex) {
                    // An unreadable project file, or a record that cannot be written. The next pass
                    // tries again, and the listing keeps whatever it had.
                    continue;
                }
            }
        }
        return looked;
    }

    /**
     * Asks the host once how its copies of a project stand against central, and records each
     * carried repository's answer. Off a host, or where the host's or the project's file does not
     * read, nothing is asked.
     */
    private void recordCentral(final UpstreamRecords records, final ProjectSummary summary) {
        final String file = summary.file();
        if (file == null) {
            return;
        }
        final OrganizationProjects.Placed host;
        final Project project;
        try {
            host = OrganizationProjects.host(hostFiles, summary.name());
            if (host == null) {
                return;
            }
            project = GateSupport.project(context.projectReader(), Path.of(file));
        } catch (final java.io.IOException | RuntimeException ex) {
            return;
        }
        // Every row with a central address, so an answer naming a copy the host's forge still
        // keeps after its file stopped naming it is no answer of a stranger; only the carried are
        // recorded. The project's own repository too, under a name no row can have: a host that
        // migrated it measures it beside the others, and it is never recorded.
        final java.util.Map<String, @org.jspecify.annotations.Nullable String> rows =
                new java.util.LinkedHashMap<>();
        rows.put("", HostCentral.copyName(project.name(), host.address()));
        final java.util.Set<String> carried = new java.util.HashSet<>();
        for (final org.fuin.porelo.core.project.Repository row : project.repositories()) {
            rows.put(row.name(), HostCentral.copyName(project.name(), row.central()));
            if (host.repositories().isEmpty() || host.repositories().contains(row.name())) {
                carried.add(row.name());
            }
        }
        if (carried.isEmpty()) {
            return;
        }
        for (final java.util.Map.Entry<String, HostCentral.Answer> each :
                central.get().ask(summary.name(), rows).entrySet()) {
            if (!carried.contains(each.getKey())) {
                continue;
            }
            final String key = UpstreamRecords.key(summary.name(), each.getKey());
            final HostCentral.Answer answer = each.getValue();
            try {
                final UpstreamDistance.Central earlier = records.get(key).central();
                records.putCentral(
                        key,
                        answer.keepsEarlier()
                                // Refused or not had: how far ahead stays what it was, with its
                                // age.
                                ? new UpstreamDistance.Central(
                                        answer.state(),
                                        earlier == null ? null : earlier.ahead(),
                                        earlier == null ? null : earlier.aheadMeasured(),
                                        answer.why())
                                // The follow's own reading time, not this call's.
                                : new UpstreamDistance.Central(
                                        answer.state(),
                                        answer.ahead(),
                                        answer.readAt(),
                                        answer.why()),
                        Path.of(file));
            } catch (RuntimeException ex) {
                // A record that cannot be written; the next pass asks again.
                continue;
            }
        }
    }

    /**
     * Starts looking, on a thread of its own.
     *
     * <p>The first pass waits one interval rather than running at start-up: a daemon that reached
     * the network the moment it came up would do so on every login, and nothing is waiting for the
     * answer that early.
     */
    public void start() {
        if (interval.isZero() || interval.isNegative()) {
            return;
        }
        BackgroundPass.start(
                "porelo-upstream",
                () -> {
                    while (running) {
                        try {
                            Thread.sleep(interval);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        if (running) {
                            measureOnce();
                        }
                    }
                });
    }

    @Override
    public void close() {
        running = false;
    }
}
