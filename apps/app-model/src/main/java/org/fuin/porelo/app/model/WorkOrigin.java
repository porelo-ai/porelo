package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.RemoteAddress;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Says which project and repository a task started in a checkout belongs to, when no project is
 * named.
 *
 * <p><strong>It is always {@code default}</strong>: a project counts only when a person names it.
 * The checkout goes into {@code default} as a repository of its own: its history comes from the
 * checkout and the approved work goes back into it, and its {@code origin} - if it has one - is the
 * person's own to pull and push. Two checkouts are two repositories.
 */
public final class WorkOrigin {

    /**
     * Where the work goes.
     *
     * @param project The project.
     * @param repository The repository in it.
     * @param said What to tell the person about how it was decided.
     */
    public record Choice(String project, String repository, String said) {}

    private WorkOrigin() {}

    /**
     * Decides from a checkout.
     *
     * @param context This machine.
     * @param directory Where the person stands.
     * @return The project and repository.
     * @throws ProjectException If the directory is in no checkout, the checkout holds no commit, or
     *     the repository cannot be added to {@code default}.
     */
    public static Choice fromCheckout(final PoreloContext context, final Path directory) {
        final Path top = LocalRepository.topLevel(context.runner(), directory);
        if (top == null) {
            throw new ProjectException(
                    "no project named, and "
                            + directory.toAbsolutePath()
                            + " is in no git"
                            + " checkout. Start in a checked-out repository, or name a project with -p.");
        }
        // A checkout cloned with a token names it in its origin. Neither kept nor printed.
        final RemoteAddress given = LocalGit.origin(context.runner(), top);
        final String origin = LocalGit.plain(given);
        final String removed =
                origin.equals(given.address())
                        ? ""
                        : "; its origin's address carried a credential, which Porelo"
                                + " leaves out of everything it keeps or shows";
        // The checkout is the source, both ways: its committed history goes in, the
        // approved work comes back into it, and its remote is the person's own to pull from and
        // push to.
        final String path = top.toString();
        refuseWithoutCommit(context, top);
        RepositoryOwnSettings.refuseClass(top);
        final DefaultProject fallback = new DefaultProject(context);
        final DefaultProject.Entry kept = fallback.withUpstream(path);
        try {
            final DefaultProject.Entry entry = fallback.add(path, null, path, origin);
            // Named from the entry the task works on, whose upstream is where its gate forwards:
            // the line and the forward have one source and cannot name two places.
            return new Choice(
                    DefaultProject.NAME,
                    entry.name(),
                    (kept == null ? "added to '" : "in '")
                            + DefaultProject.NAME
                            + "' as '"
                            + entry.name()
                            + "': its history comes from "
                            + entry.upstream()
                            + ", and approved work goes back there as porelo/<task>; Porelo never reaches "
                            + (origin.isEmpty() ? "a remote" : origin)
                            + removed);
        } catch (DefaultProject.Refused ex) {
            throw new ProjectException(String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Returns where a task that is there already works, when it was started in the checkout a
     * person stands in: a start naming it brings it back on the entry it recorded, and chooses
     * none.
     *
     * @param context This machine.
     * @param directory Where the person stands.
     * @param task The task's name.
     * @return The choice, or {@code null} when no such task was started there.
     */
    public static @Nullable Choice startedHere(
            final PoreloContext context, final Path directory, final String task) {
        final java.util.List<TaskTarget.CheckoutTask> started =
                TaskTarget.tasksOfCheckout(context, directory);
        if (started == null) {
            return null;
        }
        return started.stream()
                .filter(each -> each.task().equals(task) || each.container().equals(task))
                .findFirst()
                .map(
                        each ->
                                new Choice(
                                        each.project(),
                                        each.repository(),
                                        each.project() + " - that of the task " + each.container()))
                .orElse(null);
    }

    /**
     * Refuses a checkout that holds no commit yet: a task starts from committed history, so with
     * none nothing is added to {@code default} or mirrored.
     *
     * @param context This machine.
     * @param top The checkout's top directory.
     * @throws ProjectException If it holds no commit, saying to commit first.
     */
    public static void refuseWithoutCommit(final PoreloContext context, final Path top) {
        if (!committed(context, top)) {
            throw new ProjectException(
                    top + " holds no commit yet: commit your work (git commit) and start again");
        }
    }

    /**
     * Tells whether a checkout holds a commit.
     *
     * @param context This machine.
     * @param top The checkout's top directory.
     * @return Whether it does.
     */
    public static boolean committed(final PoreloContext context, final Path top) {
        return context.runner()
                .run(
                        Command.of(
                                "git",
                                "-C",
                                top.toString(),
                                "rev-parse",
                                "--verify",
                                "--quiet",
                                "HEAD^{commit}"))
                .successful();
    }

    /**
     * Returns the project that names a repository of {@code default}, by the checkout's {@code
     * origin} first, which is what a project names, then by its own address. It is told as
     * information: a start in {@code default} stays there.
     *
     * @param context This machine.
     * @param entry The repository.
     * @return The project and repository, or {@code null}.
     */
    public static @Nullable Choice placedNaming(
            final PoreloContext context, final DefaultProject.Entry entry) {
        for (final String address : java.util.List.of(entry.remote(), entry.upstream())) {
            final Choice placed = address.isBlank() ? null : placedNaming(context, address);
            if (placed != null) {
                return placed;
            }
        }
        return null;
    }

    /**
     * Returns the project and repository whose upstream is this one, or {@code null}: an
     * organization's project first, then one this machine approved, as long as its file is still
     * what was approved.
     *
     * @param context This machine.
     * @param upstream The address.
     * @return The choice, or {@code null}.
     */
    public static @Nullable Choice placedNaming(
            final PoreloContext context, final String upstream) {
        final Choice placed = organizationNaming(context, upstream);
        return placed != null ? placed : new ProjectApprovals(context).naming(upstream);
    }

    /**
     * Returns the organization's project and repository whose upstream is this one, or {@code
     * null}.
     *
     * @param context This machine.
     * @param upstream A repository's address.
     * @return Where it belongs, or {@code null}.
     */
    public static @Nullable Choice organizationNaming(
            final PoreloContext context, final String upstream) {
        final java.util.List<String> placed;
        try {
            placed = OrganizationProjects.of(context).names();
        } catch (IOException ex) {
            return null;
        }
        for (final String one : placed) {
            final Path file = ProjectSource.resolve(context, one).file();
            if (file == null) {
                continue;
            }
            final Project project;
            try {
                project = context.projectReader().read(file);
            } catch (ProjectException ex) {
                continue;
            }
            for (final Repository repository : project.allRepositories()) {
                if (RepositoryAddress.same(repository.upstream(), upstream)) {
                    return new Choice(
                            project.name(),
                            repository.name(),
                            "'"
                                    + project.name()
                                    + "' names this"
                                    + " repository as '"
                                    + repository.name()
                                    + "'");
                }
            }
        }
        return null;
    }
}
