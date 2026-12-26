package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * The repositories of {@code default} that a project of the organization names, and taking one out.
 *
 * <p>A repository stays in {@code default} until the person takes it out. Once a project of the
 * organization names its upstream, that project takes the next start from a checkout, and the
 * repository is offered for removal from {@code default} - at a start in {@code default} and to an
 * interface. Nothing here removes anything the person did not ask to have removed.
 */
public final class DefaultNamed {

    /**
     * A repository of {@code default} that a project of the organization names.
     *
     * @param repository Its name in {@code default}, as {@code porelo project default remove} takes
     *     it.
     * @param upstream Where its history comes from and its approved work goes in {@code default}.
     * @param project The organization's project that names it.
     * @param projectRepository The repository's key in that project.
     */
    public record Named(
            String repository, String upstream, String project, String projectRepository) {

        /**
         * Returns the command that takes it out of {@code default}.
         *
         * @return The command, as a person types it.
         */
        public String removal() {
            return "porelo project default remove " + repository;
        }

        /**
         * Returns what a start in {@code default} on it says.
         *
         * @return One line.
         */
        public String said() {
            return "'"
                    + project
                    + "' names this repository as '"
                    + projectRepository
                    + "', and a start from its checkout goes there; '"
                    + removal()
                    + "' takes it out of '"
                    + DefaultProject.NAME
                    + "'";
        }
    }

    /** What taking a repository out of {@code default} came to. */
    public sealed interface Removal {

        /**
         * Taken out.
         *
         * @param entry What was in {@code default}.
         * @param named The organization's project that named it, or {@code null} when none did.
         * @param keys This machine's deploy keys forgotten with it.
         */
        record Removed(
                DefaultProject.Entry entry, @Nullable Named named, List<LeftDeployKeys.Key> keys)
                implements Removal {}

        /**
         * Refused: tasks of {@code default} still work on it, and it stays.
         *
         * @param repository Its name.
         * @param tasks The tasks, by container name.
         */
        record InUse(String repository, List<String> tasks) implements Removal {}

        /**
         * Refused: {@code default} has no repository of that name.
         *
         * @param repository The name asked for.
         */
        record NotThere(String repository) implements Removal {}
    }

    private DefaultNamed() {}

    /**
     * Returns the repositories of {@code default} that a project of the organization names, in the
     * order they were added.
     *
     * @param context This machine.
     * @return Each with the project and the repository key that name it; empty when none.
     */
    public static List<Named> all(final PoreloContext context) {
        final List<Named> named = new ArrayList<>();
        for (final DefaultProject.Entry entry : new DefaultProject(context).usableEntries()) {
            final Named one = naming(context, entry);
            if (one != null) {
                named.add(one);
            }
        }
        return List.copyOf(named);
    }

    /**
     * Returns the project of the organization that names a repository of {@code default}, or {@code
     * null}.
     *
     * @param context This machine.
     * @param repository Its name in {@code default}.
     * @return What names it, or {@code null} when nothing does or it is not in {@code default}.
     */
    public static @Nullable Named of(final PoreloContext context, final String repository) {
        for (final DefaultProject.Entry entry : new DefaultProject(context).usableEntries()) {
            if (entry.name().equals(repository)) {
                return naming(context, entry);
            }
        }
        return null;
    }

    /**
     * Takes a repository out of {@code default} through its own removal, unless a task of {@code
     * default} still works on it: that task would lose the repository it was started on.
     *
     * @param context This machine.
     * @param tasks The tasks this machine has.
     * @param repository Its name in {@code default}.
     * @return What was removed, or why nothing was.
     * @throws UncheckedIOException When what its files were allowed cannot be forgotten, after the
     *     repository is out.
     */
    public static Removal remove(
            final PoreloContext context,
            final List<TaskInventory.Task> tasks,
            final String repository) {
        final DefaultProject project = new DefaultProject(context);
        final DefaultProject.@Nullable Entry entry =
                project.entries().stream()
                        .filter(each -> each.name().equals(repository))
                        .findFirst()
                        .orElse(null);
        if (entry == null) {
            return new Removal.NotThere(repository);
        }
        final List<String> working =
                tasks.stream()
                        .filter(task -> DefaultProject.is(task.project()))
                        .filter(task -> repository.equals(task.repository()))
                        .map(TaskInventory.Task::name)
                        .toList();
        if (!working.isEmpty()) {
            return new Removal.InUse(repository, working);
        }
        final @Nullable Named named = naming(context, entry);
        final List<LeftDeployKeys.Key> keys = forget(context, repository);
        if (keys == null) {
            return new Removal.NotThere(repository);
        }
        forgetAllowance(context, repository);
        return new Removal.Removed(entry, named, keys);
    }

    /**
     * Takes a repository out of the built-in project. The mirror of its work stays, so nothing
     * reviewed or waiting is lost by it; this machine's deploy key for it goes, and is answered, so
     * whoever registered it at the forge removes it there. Where its subtrees come from is
     * forgotten too.
     *
     * @param context This machine.
     * @param name The repository.
     * @return The deploy keys forgotten, or {@code null} when it was not there.
     */
    public static @Nullable List<LeftDeployKeys.Key> forget(
            final PoreloContext context, final String name) {
        return new DefaultProject(context)
                .remove(
                        name,
                        entry ->
                                new SubtreeSources(context)
                                        .forgetAll(SubtreeSources.place(context, entry)),
                        (project, repository) ->
                                LeftDeployKeys.forget(context, project, repository));
    }

    /**
     * Returns whether a proposal is still to be offered for a repository: {@link
     * DefaultProject.Proposal#CONFIGURED} when it has a {@code porelo.yml} or {@code .porelo.yml}
     * where its image reads them ({@link RepositoryOwnSettings#ownFiles}), or a placed project
     * names it; else what is recorded.
     *
     * @param context This machine.
     * @param entry The repository.
     * @return Its state, worked out now.
     */
    public static DefaultProject.Proposal proposal(
            final PoreloContext context, final DefaultProject.Entry entry) {
        if (!RepositoryOwnSettings.ownFiles(context, entry).isEmpty()
                || WorkOrigin.placedNaming(context, entry.upstream()) != null) {
            return DefaultProject.Proposal.CONFIGURED;
        }
        return entry.proposal();
    }

    /**
     * What this machine allowed the repository's own files to add goes with it, so a repository
     * added later under the name is asked about as a first start would.
     */
    private static void forgetAllowance(final PoreloContext context, final String repository) {
        try {
            new RepositoryAllowance(context, DefaultProject.NAME).forget(repository);
        } catch (IOException ex) {
            throw new UncheckedIOException(
                    "'"
                            + repository
                            + "' is out of '"
                            + DefaultProject.NAME
                            + "', but what its files were allowed cannot be forgotten: "
                            + ex.getMessage(),
                    ex);
        }
    }

    /** The checkout's origin first, which is what a project names; then the upstream itself. */
    private static @Nullable Named naming(
            final PoreloContext context, final DefaultProject.Entry entry) {
        for (final String address : List.of(entry.remote(), entry.upstream())) {
            if (address.isBlank()) {
                continue;
            }
            final WorkOrigin.Choice placed = WorkOrigin.organizationNaming(context, address);
            if (placed != null) {
                return new Named(
                        entry.name(), entry.upstream(), placed.project(), placed.repository());
            }
        }
        return null;
    }
}
