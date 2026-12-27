package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Where a task's approved work goes, as its start settled it.
 *
 * <p>Written once, at the start, outside everything the task can reach, with the task and with its
 * waiting work, so it outlives a removed task. Work without a record goes where its repository's
 * entry says.
 *
 * @param kind What it goes into.
 * @param address The checkout's top folder, or the central forge's address without a credential; ""
 *     for {@link Kind#SOURCES}, whose addresses stand in the task's sources.
 * @param branch The branch the start settled, or "" when it is worked out at the approval.
 */
public record WorkTarget(Kind kind, String address, String branch) {

    /** What approved work goes into. */
    public enum Kind {
        /** A local checkout, from which the person pushes on. */
        CHECKOUT,

        /** The central forge. */
        FORGE,

        /** The source of each directory, each at its own address. */
        SOURCES
    }

    /** Durable, host-owned start information. */
    public static final String FILE = "target.json";

    /** Refuses a target without the address its kind needs. */
    public WorkTarget {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(branch, "branch");
        if (kind == Kind.SOURCES != address.isEmpty()) {
            throw new IllegalArgumentException(
                    "a target names an address unless it is its sources");
        }
        if (kind == Kind.CHECKOUT && !Path.of(address).isAbsolute()) {
            throw new IllegalArgumentException("a checkout is named by its absolute path");
        }
    }

    /**
     * Settles where the work of a new task goes.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param branch The branch its work gets, or "".
     * @param makesCheckout Whether this start makes the checkout from its sources: the only start
     *     whose work goes to them.
     * @return The target, or {@code null} when approved work can go nowhere.
     */
    public static @Nullable WorkTarget ofStart(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String branch,
            final boolean makesCheckout) {
        return makesCheckout
                ? new WorkTarget(Kind.SOURCES, "", "")
                : ofEntry(context, project, repository, branch);
    }

    /**
     * Works the target out from a repository's entry, for a start and for work without a record.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param branch The branch, or "".
     * @return The target, or {@code null} when the project is offline or the repository has no
     *     address.
     */
    public static @Nullable WorkTarget ofEntry(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String branch) {
        final String upstream = repository.upstream();
        if (project.securityClass() == SecurityClass.OFFLINE
                || upstream == null
                || upstream.isBlank()) {
            return null;
        }
        return new WorkTarget(
                intoCheckout(context, project, repository) ? Kind.CHECKOUT : Kind.FORGE,
                upstream,
                branch);
    }

    /**
     * Tells whether a start on a repository is one in a local checkout, whose approved work comes
     * back into it.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @return Whether it is.
     */
    public static boolean intoCheckout(
            final PoreloContext context, final Project project, final Repository repository) {
        if (project.securityClass() != SecurityClass.GUARDED) {
            return false;
        }
        return repository.made()
                || DefaultProject.is(project.name())
                        && new DefaultProject(context)
                                .usableEntries().stream()
                                        .anyMatch(
                                                entry ->
                                                        entry.name().equals(repository.name())
                                                                && entry.source()
                                                                        == DefaultProject.Source
                                                                                .CHECKOUT);
    }

    /**
     * Returns where waiting work goes: its record, else what its repository's entry says.
     *
     * <p>A named project's file says where its forge is, so a central address that moved since the
     * start is the one used; a record of {@code default} holds as it is.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param push The push's name: its task's, or that of an agent's rescued work.
     * @return The target, or {@code null} when there is neither.
     * @throws ProjectException When there is a record that cannot be read: the work never goes to
     *     another place instead.
     */
    public static @Nullable WorkTarget ofWaiting(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String push) {
        final Path mirror = GateSupport.mirror(context, project, repository);
        final WorkTarget kept = waiting(mirror, push);
        if (kept == null) {
            // Work from before the target was recorded: in a checkout Porelo made, only its
            // sources tell the work of the start that made it.
            return repository.made() && sourced(mirror, push)
                    ? new WorkTarget(Kind.SOURCES, "", "")
                    : ofEntry(context, project, repository, "");
        }
        final String upstream = repository.upstream();
        return kept.kind() == Kind.FORGE
                        && !DefaultProject.is(project.name())
                        && upstream != null
                        && !upstream.isBlank()
                ? new WorkTarget(Kind.FORGE, upstream, kept.branch())
                : kept;
    }

    /**
     * Returns the record kept with waiting work.
     *
     * @param mirror The gate's mirror.
     * @param push The push's name.
     * @return It, or {@code null} when none is kept.
     */
    public static @Nullable WorkTarget waiting(final Path mirror, final String push) {
        final String task = taskOf(push);
        return task.matches(Project.TASK_NAME_PATTERN)
                ? readFrom(GatePaths.taskStart(mirror, task))
                : null;
    }

    /**
     * Returns the task whose work a push is.
     *
     * @param push The push's name: its task's, or that of an agent's rescued work.
     * @return The task's name.
     */
    public static String taskOf(final String push) {
        return push.endsWith(GitGate.RESCUED)
                ? push.substring(0, push.length() - GitGate.RESCUED.length())
                : push;
    }

    private static boolean sourced(final Path mirror, final String push) {
        return push.matches(Project.TASK_NAME_PATTERN)
                && !TaskSources.waiting(mirror, push).all().isEmpty();
    }

    /**
     * Refuses a checkout that is no longer the one the start took: moved, removed, or another one
     * behind a link of its name. The work never goes to another place instead.
     *
     * @param context The machine.
     * @throws GateException When it is not there.
     */
    public void requirePlace(final PoreloContext context) {
        if (kind != Kind.CHECKOUT) {
            return;
        }
        final Path place = Path.of(address);
        final Path top =
                Files.isDirectory(place)
                        ? LocalRepository.topLevel(UnattendedGit.runner(context), place)
                        : null;
        if (top == null || !top.toString().equals(address)) {
            throw new GateException(
                    "the checkout this work goes into is no longer at "
                            + address
                            + "; nothing moved, the work still waits at the gate");
        }
    }

    /** Writes the target where task state is saved for restart and later review. */
    public void writeTo(final Path state) {
        try {
            Files.writeString(
                    state.resolve(FILE),
                    Json.write(Map.of("kind", kind.name(), "address", address, "branch", branch)));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record where the task's work goes", ex);
        }
    }

    /** Keeps it with pending work, in place of what an earlier task of the name left. */
    public void writeForGate(final Path mirror, final String task) {
        if (!task.matches(Project.TASK_NAME_PATTERN)) {
            throw new ProjectException("the pending work must have a task name");
        }
        final Path record = GatePaths.taskStart(mirror, task);
        try {
            Directories.create(record);
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record where the pending work goes", ex);
        }
        writeTo(record);
    }

    /** Takes back what a start that did not happen kept with the gate. */
    public static void takeBackForGate(final Path mirror, final String task) {
        try {
            Files.deleteIfExists(GatePaths.taskStart(mirror, task).resolve(FILE));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not take back where the work goes", ex);
        }
    }

    /** Reads a record; none is {@code null}, and one that does not read is refused. */
    public static @Nullable WorkTarget readFrom(final Path state) {
        final Path file = state.resolve(FILE);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> doc
                    && doc.get("kind") instanceof String kind
                    && doc.get("address") instanceof String address
                    && doc.get("branch") instanceof String branch) {
                return new WorkTarget(Kind.valueOf(kind), address, branch);
            }
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not read where the task's work goes", ex);
        } catch (final JsonException | IllegalArgumentException ex) {
            throw unreadable();
        }
        throw unreadable();
    }

    private static ProjectException unreadable() {
        return new ProjectException("the record of where the task's work goes cannot be read");
    }
}
