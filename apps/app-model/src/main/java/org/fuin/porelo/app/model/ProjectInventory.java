package org.fuin.porelo.app.model;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * What projects this machine knows about, from four sources that each know part of it.
 *
 * <p>The CLI renders this and the daemon serializes it, so "what projects are there" is answered
 * once. Nothing here is a store of its own: a project is not something Porelo creates, it is
 * somebody's directory with a {@code project.yml} in it, and this reports what has been seen of one
 * rather than pretending to own it.
 *
 * <ul>
 *   <li>The <strong>follow records</strong> say which projects this machine follows. A project
 *       exists here by being followed, so this is the only source that can name one on a machine
 *       where nothing has run yet - which is every machine on its first day.
 *   <li>The <strong>mirrors directory</strong> holds one repository per project that has ever used
 *       the gate. It outlives every task and is the only durable list of names there is.
 *   <li>The <strong>tasks</strong> that exist say which project each belongs to and how it is
 *       classified, which is how a project with no mirror yet still appears.
 *   <li>The <strong>registry</strong> says where each project's file is, recorded when a task was
 *       started with it - the one thing a remote client cannot work out for itself and needs for
 *       every gate call.
 * </ul>
 */
public final class ProjectInventory {

    private final PoreloContext context;

    /** The projects' last uses, mirrors and pending pushes. */
    private final ProjectUsage usage;

    /** Where a host's files are; another place only in a test. */
    Path hostFiles = OrganizationProjects.HOST_FILES;

    /** Where the host publishes its follow state; another place only in a test. */
    Path centralFiles = HostCentral.DIRECTORY;

    /** Reads root ownership and mode; another reader only in a test. */
    org.fuin.porelo.wire.RootOwnedFile.Attributes centralAttributes = HostCentral.ATTRIBUTES;

    /** Reads the follow process identity; another reader only in a test. */
    org.fuin.porelo.core.process.LinuxProcesses followProcesses =
            new org.fuin.porelo.core.process.LinuxProcesses();

    /**
     * Constructor with the context to read from.
     *
     * @param context Where the paths and the runtime come from.
     */
    public ProjectInventory(PoreloContext context) {
        this.context = context;
        this.usage = new ProjectUsage(context);
    }

    /**
     * Constructor with the context to read from and where a host's files are, for a reader that was
     * itself given another place.
     *
     * @param context Where the paths and the runtime come from.
     * @param hostFiles Where a host's files are.
     */
    public ProjectInventory(PoreloContext context, Path hostFiles) {
        this.context = context;
        this.usage = new ProjectUsage(context);
        this.hostFiles = hostFiles;
    }

    /**
     * Returns every project this machine knows about, alphabetically.
     *
     * <p><strong>Every project, not only the busy ones.</strong> A project with nothing running is
     * the ordinary case - between tasks, or after a run was stopped and can still be resumed - and
     * an interface that only listed active ones would show an empty screen on a machine with a
     * dozen projects on it. Which are active is a number in each row rather than a filter here.
     *
     * @return The projects, empty when none has ever run a task or used the gate.
     */
    public List<ProjectSummary> projects() {
        final ProjectRows.Gathered rows = new ProjectRows(context, usage, hostFiles).gather();
        final OrganizationProjects organization = rows.organization();
        final Map<String, ProjectSummary> found = rows.found();
        final java.util.Set<String> untaken = rows.untaken();
        final Map<String, OrganizationProjects.HostRead> hosted = rows.hosted();
        final Map<String, Map<String, int[]>> perRepository = rows.perRepository();

        // Asked once for every project rather than once per project: 'podman image exists' is a
        // subprocess, and this list is re-read after every task start and every approval.
        final java.util.Set<String> images = context.images().list();
        // Read, never measured: measuring reaches the network, and this list is re-read after every
        // task start and every approval. What is read here was measured on a timer and carries the
        // moment it was taken.
        final UpstreamRecords upstream =
                new UpstreamRecords(context.paths().projects().upstreamRecords());
        final Map<String, Instant> used = usage.lastUses();
        return found.values().stream()
                .sorted(java.util.Comparator.comparing(ProjectSummary::name))
                .map(row -> untaken.contains(row.name()) ? row.asCarried() : row)
                .map(
                        summary -> {
                            final boolean built = images.contains("porelo/" + summary.name());
                            final OrganizationProjects.HostRead read =
                                    hosted.computeIfAbsent(summary.name(), organization::readHost);
                            final OrganizationProjects.Placed host = read.placed();
                            final HostCentral.Status status =
                                    host == null
                                            ? null
                                            : new HostCentral(
                                                            centralFiles,
                                                            centralAttributes,
                                                            followProcesses)
                                                    .status(summary.name());
                            // The class of the file in force, which a new task starts with; a
                            // task's only where no file is read.
                            final ProjectRead file = readProject(summary.file());
                            return summary.classed(classOf(summary.file()))
                                    .prepared(
                                            built,
                                            readiness(
                                                    context,
                                                    summary.name(),
                                                    summary.file() == null
                                                            ? null
                                                            : java.nio.file.Path.of(summary.file()),
                                                    built))
                                    .behind(upstream.get(summary.name()))
                                    .fileError(file.error())
                                    .repositories(
                                            repositoriesOf(
                                                    summary,
                                                    file.project(),
                                                    upstream,
                                                    host,
                                                    perRepository.getOrDefault(
                                                            summary.name(), Map.of())))
                                    .lastUsed(
                                            used.containsKey(summary.name())
                                                    ? used.get(summary.name()).toString()
                                                    : "")
                                    .hostStatus(status)
                                    .hostFileError(read.error())
                                    .hostedHere(read.placed() != null || read.error() != null);
                        })
                .toList();
    }

    /** A project file as read: the project, or why it does not read. */
    private record ProjectRead(
            org.fuin.porelo.core.project.@Nullable Project project, @Nullable String error) {}

    /** Reads a project file once, so the reader's message is kept rather than dropped. */
    private static ProjectRead readProject(final @Nullable String file) {
        if (file == null) {
            return new ProjectRead(null, null);
        }
        try {
            return new ProjectRead(GateSupport.project(java.nio.file.Path.of(file)), null);
        } catch (final RuntimeException ex) {
            final String message = ex.getMessage();
            return new ProjectRead(
                    null,
                    message == null || message.isBlank() ? ex.getClass().getSimpleName() : message);
        }
    }

    /**
     * Returns the repositories a project names, its own first.
     *
     * @param summary The project, which may have no readable file.
     * @return The names, empty when the file cannot be read - which is not the same as a project
     *     with one repository, and is why an unreadable file yields nothing rather than a guess at
     *     the project's own name.
     */
    private List<ProjectRepositorySummary> repositoriesOf(
            final ProjectSummary summary,
            final org.fuin.porelo.core.project.@Nullable Project read,
            final UpstreamRecords upstream,
            final OrganizationProjects.@Nullable Placed host,
            final Map<String, int[]> counts) {
        if (summary.file() == null) {
            // A taken project whose file is gone lists none: empty says the file does not read.
            return summary.carried() && host != null
                    ? carriedBeforeTaken(summary.name(), host, counts)
                    : List.of();
        }
        if (read == null) {
            return List.of();
        }
        final org.fuin.porelo.core.project.Project project = read;
        final List<ProjectRepositorySummary> found = new java.util.ArrayList<>();
        for (final org.fuin.porelo.core.project.Repository repository : project.allRepositories()) {
            if (DefaultProject.is(project.name()) && repository.name().equals(project.name())) {
                // 'default' has no repository of its own: every model has one, and there it would
                // be a phantom with nowhere to send work, offered as if it were a place to start
                // one.
                continue;
            }
            final Path mirror = GateSupport.mirror(context, project, repository);
            final int[] counted = counts.getOrDefault(repository.name(), new int[2]);
            found.add(
                    new ProjectRepositorySummary(
                            repository.name(),
                            repository.name().equals(project.name()),
                            repository.upstream() == null ? "" : repository.upstream(),
                            MirrorFile.present(mirror) ? mirror.toString() : "",
                            usage.pendingInMirror(mirror),
                            upstream.get(UpstreamRecords.key(project.name(), repository.name())),
                            grantsOf(project, repository),
                            limitsOf(project, repository),
                            repository.agent() == null ? "" : repository.agent(),
                            repository.nickname() == null ? "" : repository.nickname(),
                            repository.goesBy(),
                            carriedHere(project, repository, host),
                            counted[0],
                            counted[1]));
        }
        return List.copyOf(found);
    }

    /**
     * Says whether this host carries a repository, as {@link OrganizationProjects.Placed#carries}
     * says.
     *
     * @return The answer, or {@code null} where the host's file says nothing of the project.
     */
    private static @Nullable Boolean carriedHere(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository,
            final OrganizationProjects.@Nullable Placed host) {
        return host == null ? null : host.carries(project, repository);
    }

    /**
     * Returns the repositories a host's file names of a project not taken here yet: there is no
     * file to read them from, and nothing of them has been mirrored.
     */
    private static List<ProjectRepositorySummary> carriedBeforeTaken(
            final String project,
            final OrganizationProjects.Placed host,
            final Map<String, int[]> counts) {
        final List<ProjectRepositorySummary> rows = new java.util.ArrayList<>();
        for (final String name : host.repositories()) {
            final int[] counted = counts.getOrDefault(name, new int[2]);
            rows.add(
                    new ProjectRepositorySummary(
                            name,
                            name.equals(project),
                            "",
                            "",
                            0,
                            // Nothing is measured or asked before a take; a record there is
                            // an earlier take's, of a mirror that is gone.
                            org.fuin.porelo.gate.UpstreamDistance.Distance.neverChecked(),
                            List.of(),
                            new ResolvedLimits("", "", 0, "", "", ""),
                            "",
                            "",
                            new org.fuin.porelo.core.project.Repository(name, null).goesBy(),
                            true,
                            counted[0],
                            counted[1]));
        }
        return List.copyOf(rows);
    }

    /**
     * Returns everything a task on one repository may reach, each saying which block granted it.
     *
     * @param project The project.
     * @param repository One of its repositories.
     * @return The grants, the project's first.
     */
    private static List<ProjectGrant> grantsOf(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        // What a task may reach is the project's alone, whichever repository it works on.
        final List<ProjectGrant> grants = new java.util.ArrayList<>();
        for (final String set : project.egress().sets()) {
            grants.add(new ProjectGrant(set, "set", "project"));
        }
        for (final String domain : project.egress().domains()) {
            grants.add(new ProjectGrant(domain, "domain", "project"));
        }
        return List.copyOf(grants);
    }

    /**
     * Returns what a task on one repository may consume, and where each key came from.
     *
     * @param project The project.
     * @param repository One of its repositories.
     * @return The limits in force for it.
     */
    private static ResolvedLimits limitsOf(
            final org.fuin.porelo.core.project.Project project,
            final org.fuin.porelo.core.project.Repository repository) {
        // What a task may consume is the project's alone, whichever repository it works on.
        final org.fuin.porelo.core.project.Limits limits = project.limits();
        return new ResolvedLimits(
                limits.memory() == null ? "" : limits.memory(),
                limits.cpus() == null ? "" : limits.cpus(),
                limits.pids(),
                "project",
                "project",
                "project");
    }

    /**
     * Says what this project's image is, for a project whose file can still be read.
     *
     * @param context The machine.
     * @param name Project name.
     * @param file The project file, or {@code null} when it is not there any more.
     * @param exists Whether an image for it exists at all.
     * @return What an interface can say.
     */
    static Readiness readiness(
            PoreloContext context, String name, java.nio.file.@Nullable Path file, boolean exists) {
        if (!exists) {
            return Readiness.ABSENT;
        }
        if (file == null) {
            // The image is there and the file that would say whether it is current is not.
            return Readiness.UNKNOWN;
        }
        final java.util.Optional<String> recorded = context.images().recipe("porelo/" + name);
        if (recorded.isEmpty()) {
            return Readiness.UNKNOWN;
        }
        try {
            final org.fuin.porelo.core.project.Project project =
                    org.fuin.porelo.core.project.file.ProjectReader.read(file);
            return recorded.get()
                            .equals(
                                    org.fuin.porelo.runtime.Containerfile.fingerprint(
                                            project, context.limits()))
                    ? Readiness.READY
                    : Readiness.STALE;
        } catch (RuntimeException ex) {
            // A file that cannot be read cannot say the image is out of date.
            return Readiness.UNKNOWN;
        }
    }

    /**
     * A project file's class as the listing spells it; {@code null} when there is no file or it
     * cannot be read.
     */
    private static @Nullable String classOf(final @Nullable String file) {
        if (file == null) {
            return null;
        }
        try {
            return org.fuin.porelo.core.project.file.ProjectReader.read(java.nio.file.Path.of(file))
                    .securityClass()
                    .name()
                    .toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
