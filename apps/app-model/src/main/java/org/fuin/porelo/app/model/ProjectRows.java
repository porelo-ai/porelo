package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProjectRegistry;
import org.jspecify.annotations.Nullable;

/**
 * Gathers the rows of {@link ProjectInventory#projects()} before they are filled in: one per
 * project that the follow records, the host's files, the mirrors, the tasks or the registry name,
 * each with its file, mirror, pending pushes and task counts.
 */
final class ProjectRows {

    /**
     * The rows as gathered, with what filling them in reads again.
     *
     * @param organization This account's projects, as the rows were read from them.
     * @param found Each project's row, by name.
     * @param untaken The projects a host carries that are not placed here yet.
     * @param hosted The host projects this person knows, by name; filled in further while the rows
     *     are.
     * @param perRepository Per project and repository, its tasks and the running ones among them.
     */
    record Gathered(
            OrganizationProjects organization,
            Map<String, ProjectSummary> found,
            java.util.Set<String> untaken,
            Map<String, OrganizationProjects.HostRead> hosted,
            Map<String, Map<String, int[]>> perRepository) {}

    private final PoreloContext context;
    private final ProjectUsage usage;
    private final Path hostFiles;

    /**
     * Constructor with what the rows are read from.
     *
     * @param context The machine.
     * @param usage The projects' mirrors and their pending pushes.
     * @param hostFiles Where a host's files are.
     */
    ProjectRows(final PoreloContext context, final ProjectUsage usage, final Path hostFiles) {
        this.context = context;
        this.usage = usage;
        this.hostFiles = hostFiles;
    }

    /**
     * Gathers one row per project, unsorted and not filled in.
     *
     * @return The rows and what filling them in needs.
     */
    Gathered gather() {
        // Read first, because a placed project is in this list from its first start on, whatever
        // else exists of it.
        final OrganizationProjects organization = organization();
        final List<String> placed = new java.util.ArrayList<>();
        try {
            placed.addAll(organization.names());
        } catch (final java.io.IOException ex) {
            // A listing is not the place to fail over a directory.
            placed.clear();
        }

        final Map<String, String> files =
                new LinkedHashMap<>(
                        new ProjectRegistry(context.paths().projects().projectRegistry()).all());
        ProjectSource.writtenNames(context).forEach(name -> files.putIfAbsent(name, ""));
        final Map<String, ProjectSummary> found = new LinkedHashMap<>();

        // Always there, even with no repository in it: it is where work goes that no placed
        // project names. Counted for every project, not only one with a mirror of its own: the work
        // of every other repository - all of 'default''s - waits in a mirror below the project's
        // name.
        found.put(
                DefaultProject.NAME,
                ProjectSummary.builder()
                        .name(DefaultProject.NAME)
                        .securityClass("guarded")
                        .file(fileOf(DefaultProject.NAME))
                        .mirror(null)
                        .pending(usage.pendingIn(DefaultProject.NAME))
                        .tasks(0)
                        .running(0)
                        .build());
        for (final String name : placed) {
            found.put(
                    name,
                    ProjectSummary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(fileOf(name))
                            .mirror(null)
                            .pending(usage.pendingIn(name))
                            .tasks(0)
                            .running(0)
                            .build());
        }
        final Map<String, OrganizationProjects.HostRead> hosted = hosted(organization);
        final java.util.Set<String> untaken = new java.util.LinkedHashSet<>();
        hosted.values().stream()
                .filter(each -> each.placed() != null)
                .forEach(each -> untaken.add(each.project()));
        untaken.removeAll(placed);
        for (final String name : hosted.keySet()) {
            found.putIfAbsent(
                    name,
                    ProjectSummary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(null)
                            .mirror(null)
                            .pending(0)
                            .tasks(0)
                            .running(0)
                            .build());
        }
        for (final String name : usage.mirroredNames()) {
            found.put(
                    name,
                    ProjectSummary.builder()
                            .name(name)
                            .securityClass(null)
                            .file(fileOf(name))
                            .mirror(usage.mirrorOf(name).toString())
                            .pending(usage.pendingIn(name))
                            .tasks(0)
                            .running(0)
                            .build());
        }
        final Map<String, Map<String, int[]>> perRepository = new java.util.HashMap<>();
        for (final TaskInventory.Task task : new TaskInventory(context).tasks()) {
            if (task.project() == null) {
                continue;
            }
            count(perRepository, task);
            final ProjectSummary known = found.get(task.project());
            // A class recorded by a task wins over nothing, and the task count grows per task.
            found.put(
                    task.project(),
                    ProjectSummary.builder()
                            .name(task.project())
                            .securityClass(
                                    task.securityClass() == null && known != null
                                            ? known.securityClass()
                                            : task.securityClass())
                            .file(fileOf(task.project()))
                            .mirror(known == null ? null : known.mirror())
                            .pending(
                                    known == null
                                            ? usage.pendingIn(task.project())
                                            : known.pending())
                            .tasks((known == null ? 0 : known.tasks()) + 1)
                            .running(
                                    (known == null ? 0 : known.running())
                                            + (task.running() ? 1 : 0))
                            .build());
        }
        // A project whose file was recorded but that has neither a mirror nor a task: it ran once
        // and everything was removed. Still worth showing - the file is what an interface acts on.
        files.keySet().stream()
                .filter(name -> !found.containsKey(name))
                .forEach(
                        name ->
                                found.put(
                                        name,
                                        ProjectSummary.builder()
                                                .name(name)
                                                .securityClass(null)
                                                .file(fileOf(name))
                                                .mirror(null)
                                                .pending(usage.pendingIn(name))
                                                .tasks(0)
                                                .running(0)
                                                .build()));
        return new Gathered(organization, found, untaken, hosted, perRepository);
    }

    /**
     * The host projects this person knows, before a first start too. A single project's failed read
     * stays in its row. A person's own list that does not read names no host project here, and
     * every project of this machine is still listed: {@code porelo project list} is where it is
     * said.
     */
    private Map<String, OrganizationProjects.HostRead> hosted(
            final OrganizationProjects organization) {
        final Map<String, OrganizationProjects.HostRead> rows = new LinkedHashMap<>();
        try {
            for (final OrganizationProjects.HostRead each :
                    organization.hostedRows(System.getProperty("user.name"))) {
                rows.put(each.project(), each);
            }
        } catch (final IOException ex) {
            rows.clear();
        }
        return rows;
    }

    /** This account's projects, with the host's files read from where this inventory reads them. */
    private OrganizationProjects organization() {
        return new OrganizationProjects(
                context.paths().projects().organizationProjects(), hostFiles);
    }

    /**
     * Counts a task on its repository; one that names none works on the project's own, as a task
     * started before repositories were labelled did.
     */
    private static void count(
            final Map<String, Map<String, int[]>> perRepository, final TaskInventory.Task task) {
        final String project = java.util.Objects.requireNonNull(task.project(), "a task's project");
        final String repository =
                task.repository() == null || task.repository().isBlank()
                        ? project
                        : task.repository();
        final int[] counted =
                perRepository
                        .computeIfAbsent(project, ignored -> new java.util.HashMap<>())
                        .computeIfAbsent(repository, ignored -> new int[2]);
        counted[0]++;
        if (task.running()) {
            counted[1]++;
        }
    }

    /**
     * Returns the path of a project's file, when there is one and it is still there.
     *
     * <p>Asked of {@link ProjectSource}, which is the single answer to where a project's file comes
     * from: a placed project's verified clone beats whatever a task last recorded, and a followed
     * project with nothing in force has no file at all rather than a stale one. A file that has
     * moved is reported as absent rather than as a path nothing can read - an interface that called
     * a gate method with it would be refused for a reason that looks like a bug in the daemon.
     */
    @Nullable
    private String fileOf(final String name) {
        final Path file = ProjectSource.resolve(context, name).file();
        return file == null ? null : file.toString();
    }
}
