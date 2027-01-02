package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Closes a repository of the local forge to every push, so that what it holds can be compared and
 * the repository deleted without losing one, and opens it again.
 *
 * <p>The forge closes a repository by archiving it, which an administrator does as well. A record
 * beside the project's read keys, written before the archiving, holds the forge's id of the
 * repository and says that it was this program. So a record met under the configuration's lock is
 * one a killed run left, and its repository is opened again or its deletion finished. An archived
 * repository without one, or with another id than its record's, is left as it is: the forge gives
 * no id twice.
 */
final class ProjectClosing {
    /** The record's name before its repository's: no repository, so no key, starts with a dot. */
    static final String RECORD = ".closed-";

    /**
     * How long a push that began before the closing may still run: a member's line sets its pace.
     */
    private static final Duration RUNNING_PUSHES = Duration.ofSeconds(60);

    /** The pause between two looks for a running push. */
    private static final Duration LOOK = Duration.ofSeconds(1);

    private final ProjectFiles files;
    private final ProjectRuntime runtime;
    private final LongSupplier ticks;
    private final HostPool.Pause pause;

    ProjectClosing(ProjectFiles files, ProjectRuntime runtime) {
        this(files, runtime, System::nanoTime, () -> Thread.sleep(runtime.limits().polling(LOOK)));
    }

    ProjectClosing(
            ProjectFiles files, ProjectRuntime runtime, LongSupplier ticks, HostPool.Pause pause) {
        this.files = files;
        this.runtime = runtime;
        this.ticks = ticks;
        this.pause = pause;
    }

    private static Path directory(ProjectFiles files, String project) {
        return files.etc.resolve("organization/read/projects/" + project);
    }

    private static Path record(ProjectFiles files, String project, String repository) {
        return directory(files, project).resolve(RECORD + ProjectReadKeys.lower(repository));
    }

    private static String route(String project, String repository) {
        return "/repos/" + project + "/" + repository;
    }

    /**
     * Closes a repository the forge holds to every push, and returns once those that began before
     * have ended and the forge has dealt with them. What is read of it from then on stays true.
     *
     * <p>A failure may leave it closed. Whoever calls this therefore ends in one of two ways,
     * whatever happens: {@link #forget} once the repository is deleted, or {@link #openAfter}.
     *
     * @throws HostRefusal When a push still runs at the time limit, or nobody can say whether one
     *     does.
     * @throws LocalForge.Refusal When the forge does not archive the repository.
     */
    void close(LocalForge forge, String account, String project, String repository)
            throws IOException {
        final String route = route(project, repository);
        final Object held = forge.request("GET", route, null, 200);
        final long id = id(held, project, repository);
        final Path record = record(files, project, repository);
        if (archived(held)) {
            if (files.exists(record) && recorded(record, project, repository) != id) {
                files.delete(record);
            }
        } else {
            final Path directory = directory(files, project);
            final Path projects = ProjectFiles.parent(directory);
            for (Path path : List.of(ProjectFiles.parent(projects), projects, directory)) {
                files.mkdir(path, 0700);
            }
            files.publish(record, ".repositories-", id + "\n");
            if (!archived(
                    forge.request("PATCH", route, ProjectRecords.object("archived", true), 200))) {
                throw new HostRefusal(
                        69, "the local forge did not close " + project + "/" + repository);
            }
        }
        awaitPushes(account, project, repository);
        runtime.settleForge(account);
    }

    private static boolean archived(@org.jspecify.annotations.Nullable Object repository) {
        return repository instanceof Map<?, ?> held && Boolean.TRUE.equals(held.get("archived"));
    }

    private static long id(
            @org.jspecify.annotations.Nullable Object repository, String project, String name) {
        if (repository instanceof Map<?, ?> held && held.get("id") instanceof Long id && id > 0) {
            return id;
        }
        throw new HostRefusal(69, "the local forge names no id of " + project + "/" + name);
    }

    /** The forge's id of the repository a record was written for. */
    private long recorded(Path record, String project, String repository) throws IOException {
        final String id = files.text(record, true).strip();
        if (!id.matches("[1-9][0-9]{0,17}")) {
            throw new HostRefusal(
                    69,
                    record
                            + " does not say which repository was closed; leaving "
                            + project
                            + "/"
                            + repository
                            + " as it is");
        }
        return Long.parseLong(id);
    }

    /** The forge lets a push end that it let in before the closing, and tells its sender so. */
    private void awaitPushes(String account, String project, String repository) {
        final Duration limit = runtime.limits().services(RUNNING_PUSHES);
        final long start = ticks.getAsLong();
        // One let in just before the closing starts its process a moment later, so one look that
        // finds none is not enough.
        int none = 0;
        while (true) {
            none = runtime.takesPush(account, project, repository) ? 0 : none + 1;
            if (none == 2) {
                return;
            }
            if (ticks.getAsLong() - start >= limit.toNanos()) {
                throw new HostRefusal(
                        69,
                        "a push into "
                                + project
                                + "/"
                                + repository
                                + " still runs after "
                                + limit.toSeconds()
                                + " seconds; keeping it");
            }
            try {
                pause.sleep();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new HostRefusal(
                        69,
                        "interrupted while waiting for the pushes into "
                                + project
                                + "/"
                                + repository);
            }
        }
    }

    /**
     * Opens a repository again that this program closed; one without a record stays as it is, and a
     * record whose repository is gone is only dropped. It runs outside the caller's deadline, since
     * it must happen after that ran out too.
     *
     * @throws HostRefusal When the repository stays closed, or its record does not read.
     */
    void open(String project, String repository) throws IOException {
        final Path record = record(files, project, repository);
        if (!files.exists(record)) {
            return;
        }
        final long id = recorded(record, project, repository);
        // An interrupted thread can ask the forge nothing.
        final boolean interrupted = Thread.interrupted();
        try {
            final ProjectRecords records = new ProjectRecords(files);
            try (var session =
                    runtime.unbudgeted()
                            .projectSession(records.values(records.conf(), 69), records.conf())) {
                final String route = route(project, repository);
                final Object held = session.forge().request("GET", route, null, 200, 404);
                // One that is gone was deleted by a run that did not get to drop its record, and
                // whatever has its name now is not what was closed.
                if (held != null && id(held, project, repository) == id) {
                    session.forge()
                            .request("PATCH", route, ProjectRecords.object("archived", false), 200);
                }
            }
            files.delete(record);
        } catch (HostRefusal | LocalForge.Refusal | IOException ex) {
            final HostRefusal closed =
                    new HostRefusal(
                            69,
                            project
                                    + "/"
                                    + repository
                                    + " stays closed to pushes until the next follow: "
                                    + (ex instanceof IOException
                                            ? ex.getClass().getSimpleName()
                                            : ex.getMessage()));
            closed.addSuppressed(ex);
            throw closed;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Opens every repository of a project that this program closed, whichever run it was. */
    void openLeft(String project) throws IOException {
        final Path directory = directory(files, project);
        if (!files.exists(directory)) {
            return;
        }
        files.directory(directory, true, false);
        final List<String> errors = new ArrayList<>();
        for (Path path : files.list(directory)) {
            final String name = path.getFileName().toString();
            if (isRecord(name)) {
                HostFollow.attempt(errors, () -> open(project, name.substring(RECORD.length())));
            }
        }
        refuse(errors);
    }

    /** Opens what a killed run left closed, in every project. */
    void openLeft() throws IOException {
        final Path projects = files.etc.resolve("organization/read/projects");
        if (!files.exists(projects)) {
            return;
        }
        files.directory(projects, true, false);
        final List<String> errors = new ArrayList<>();
        for (Path path : files.list(projects)) {
            final String project = path.getFileName().toString();
            if (project.matches(ProjectRecords.PROJECT)) {
                HostFollow.attempt(errors, () -> openLeft(project));
            }
        }
        refuse(errors);
    }

    private static void refuse(List<String> errors) {
        if (!errors.isEmpty()) {
            throw new HostRefusal(69, String.join("; ", errors));
        }
    }

    /**
     * Opens every closed repository of a project after a failure, which the caller throws on.
     *
     * @param cause Why the repositories stay.
     * @throws HostRefusal With the cause's exit code and words, naming what stays closed too.
     * @throws ProjectReadKeys.Unpushed The same, for a cause that names commits.
     */
    void openAfter(String project, Exception cause) {
        try {
            openLeft(project);
        } catch (HostRefusal | IOException failed) {
            final boolean known =
                    cause instanceof HostRefusal
                            || cause instanceof LocalForge.Refusal
                            || cause instanceof ProjectReadKeys.Unpushed;
            final String words =
                    (known ? cause.getMessage() : cause.getClass().getSimpleName())
                            + "; "
                            + (failed instanceof HostRefusal
                                    ? failed.getMessage()
                                    : "the closed repositories of "
                                            + project
                                            + " could not be looked for");
            final RuntimeException both =
                    cause instanceof ProjectReadKeys.Unpushed unpushed
                            ? new ProjectReadKeys.Unpushed(words, unpushed.commits)
                            : new HostRefusal(
                                    cause instanceof HostRefusal refusal
                                            ? refusal.exitCode()
                                            : cause instanceof LocalForge.Refusal refusal
                                                    ? refusal.exitCode()
                                                    : 69,
                                    words);
            both.addSuppressed(cause);
            both.addSuppressed(failed);
            throw both;
        }
    }

    /** Drops the record of a repository the local forge no longer holds. */
    static void forget(ProjectFiles files, String project, String repository) throws IOException {
        files.delete(record(files, project, repository));
    }

    /** Whether a file beside a project's read keys says that one of its repositories is closed. */
    static boolean isRecord(String name) {
        return name.startsWith(RECORD)
                && name.substring(RECORD.length()).matches(ProjectRecords.REPOSITORY);
    }
}
