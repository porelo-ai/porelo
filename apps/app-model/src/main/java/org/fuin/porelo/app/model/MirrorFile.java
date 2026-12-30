package org.fuin.porelo.app.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SnippetFiles;
import org.jspecify.annotations.Nullable;

/**
 * Reads a file from a repository's mirror, at its default branch: reviewed work only.
 *
 * <p><strong>Never a branch a task pushed.</strong> A task's work lands on {@code porelo/<task>}
 * and reaches the default branch only once a person approved it, so a file read here cannot be one
 * the task wrote for itself. A mirror whose HEAD names such a branch is read as having none.
 */
public final class MirrorFile {

    /** Where a task's own work lands, and which is never read here. */
    private static final String TASK_BRANCHES = "refs/heads/porelo/";

    private MirrorFile() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** The states that determine whether reviewed files can be read from a mirror. */
    sealed interface DefaultBranch
            permits Found, NoMirror, Empty, Missing, Detached, TaskBranch, NotARepository {}

    /**
     * A default branch holding reviewed commits, as it stood when it was asked for.
     *
     * <p>A push may move the branch at any moment. Whatever is judged and whatever is read is
     * therefore taken from the commit, never from the ref again, which only names it to a person.
     *
     * @param ref Its full ref.
     * @param commit The commit it stood at.
     */
    public record Found(String ref, String commit) implements DefaultBranch {}

    /** The mirror has not been made yet. */
    record NoMirror() implements DefaultBranch {}

    /**
     * HEAD names an unborn branch and the mirror has no reviewed branches.
     *
     * @param ref The ref HEAD names.
     */
    record Empty(String ref) implements DefaultBranch {}

    /**
     * HEAD names a branch without a commit while other reviewed branches exist.
     *
     * @param ref The ref HEAD names.
     * @param branches One to five other branches, sorted, without task branches.
     */
    record Missing(String ref, List<String> branches) implements DefaultBranch {
        /**
         * Keeps the branch list immutable.
         *
         * @param ref The ref HEAD names.
         * @param branches The other branches.
         */
        public Missing {
            branches = List.copyOf(branches);
        }
    }

    /**
     * The mirror's place holds files but no repository: something to move aside, never to delete.
     *
     * @param mirror Where the mirror belongs on this machine.
     */
    record NotARepository(Path mirror) implements DefaultBranch {}

    /**
     * Returns whether a mirror is there: a directory holding a git object store.
     *
     * @param mirror Where the mirror belongs.
     * @return Whether it holds a repository.
     */
    static boolean present(Path mirror) {
        return Files.isDirectory(mirror.resolve("objects"));
    }

    /**
     * HEAD does not name a branch symbolically.
     *
     * @param mirror Where the mirror lies on this machine.
     */
    record Detached(Path mirror) implements DefaultBranch {}

    /**
     * HEAD names work a task pushed, which cannot choose its own image.
     *
     * @param ref The task branch's full ref.
     */
    record TaskBranch(String ref) implements DefaultBranch {}

    /**
     * Returns whether the mirror has a default branch holding reviewed commits.
     *
     * @param runner Runs git.
     * @param mirror The bare mirror.
     * @return The branch, or why none can be read.
     */
    public static DefaultBranch defaultBranch(CommandRunner runner, Path mirror) {
        // A directory holding no repository - empty, or never finished - is no mirror: it is made
        // anew, as an absent one is, and never read as a detached HEAD the upstream must fix.
        if (!present(mirror)) {
            return empty(mirror) ? new NoMirror() : new NotARepository(mirror);
        }
        final CommandResult head =
                runner.run(
                        Command.of(
                                "git", "-C", mirror.toString(), "symbolic-ref", "--quiet", "HEAD"));
        final String ref = head.standardOutput().strip();
        if (!head.successful() || !ref.startsWith("refs/heads/")) {
            return new Detached(mirror);
        }
        if (ref.startsWith(TASK_BRANCHES)) {
            return new TaskBranch(ref);
        }
        final CommandResult exists =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                mirror.toString(),
                                "rev-parse",
                                "--verify",
                                "--quiet",
                                ref + "^{commit}"));
        if (exists.successful()) {
            return new Found(ref, exists.standardOutput().strip());
        }
        final CommandResult listed =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                mirror.toString(),
                                "for-each-ref",
                                "--format=%(refname)",
                                "--sort=refname",
                                "refs/heads/"));
        if (!listed.successful()) {
            throw new ProjectException(
                    "Cannot list branches in " + mirror + ": " + listed.standardError().strip());
        }
        final List<String> branches =
                listed.standardOutput()
                        .lines()
                        .filter(branch -> !branch.startsWith(TASK_BRANCHES))
                        .sorted()
                        .limit(5)
                        .toList();
        return branches.isEmpty() ? new Empty(ref) : new Missing(ref, branches);
    }

    /**
     * Explains why a mirror cannot choose a repository's image, with its upstream fix.
     *
     * @param branch The mirror's default branch state.
     * @param repository The repository it mirrors.
     * @return The refusal, or {@code null} when the mirror is absent, empty or readable.
     */
    static @Nullable String refusal(DefaultBranch branch, Repository repository) {
        final String problem =
                switch (branch) {
                    case Found _, NoMirror _, Empty _ -> null;
                    case Missing missing ->
                            "names "
                                    + missing.ref()
                                    + " as its default branch, which does not exist "
                                    + branchSummary(missing.branches());
                    case Detached _ -> "has a detached HEAD instead of a default branch";
                    case NotARepository other ->
                            "has its place at "
                                    + other.mirror()
                                    + " taken by a directory that holds no git repository";
                    case TaskBranch task ->
                            "names "
                                    + task.ref()
                                    + " as its default branch, which is a task branch";
                };
        if (problem == null) {
            return null;
        }
        if (branch instanceof NotARepository) {
            // Not the forge's to fix: the place is this machine's, and what lies there is kept.
            return "the mirror of "
                    + repository.name()
                    + " "
                    + problem
                    + "; move it aside, and the next start makes the mirror anew";
        }
        final String upstream =
                repository.upstream() == null
                        ? null
                        : AddressCredential.without(repository.upstream());
        return "the mirror of "
                + repository.name()
                + (branch instanceof Detached detached ? " at " + detached.mirror() : "")
                + " "
                + problem
                + ", so its porelo.yml cannot be read; set the default branch of "
                + (upstream == null ? "its upstream" : upstream)
                + " to one that exists - the next start takes it";
    }

    private static String branchSummary(List<String> branches) {
        final List<String> names =
                branches.stream().map(ref -> ref.substring("refs/heads/".length())).toList();
        return "(its branches: " + String.join(", ", names) + ")";
    }

    /**
     * Reads a snippet file the same way, from the same commit as the file naming it.
     *
     * @param runner Runs git.
     * @param mirror The bare mirror.
     * @param at The default branch the naming file was read at.
     * @return The reader.
     */
    static SnippetFiles snippets(CommandRunner runner, Path mirror, Found at) {
        return (named, origin) -> {
            if (named.startsWith("/") || java.util.Arrays.asList(named.split("/")).contains("..")) {
                throw new ProjectException(
                        origin
                                + ": 'image.run_file' must name a file of the repository, not "
                                + named);
            }
            return read(runner, mirror, at, named)
                    .orElseThrow(
                            () -> new ProjectException(origin + ": no image snippet at " + named));
        };
    }

    /**
     * Reads a file at the commit the mirror's default branch stood at.
     *
     * @param runner Runs git.
     * @param mirror The bare mirror.
     * @param at The default branch, as it was found.
     * @param path The file's path in the repository.
     * @return Its content, or empty when the commit holds no such file.
     * @throws ProjectException If the path is a link, or git cannot read what it lists.
     */
    static Optional<String> read(CommandRunner runner, Path mirror, Found at, String path) {
        final CommandResult listed =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                mirror.toString(),
                                "ls-tree",
                                at.commit(),
                                "--",
                                path));
        if (!listed.successful()) {
            throw new ProjectException(
                    "Cannot list "
                            + path
                            + " in "
                            + mirror
                            + ": "
                            + listed.standardError().strip());
        }
        final String entry = listed.standardOutput().strip();
        if (entry.isEmpty()) {
            return Optional.empty();
        }
        if (!entry.startsWith("100644 blob ") && !entry.startsWith("100755 blob ")) {
            // A link would be read as its target's name, and a tree is no file; neither is what
            // the repository's authors reviewed as a file.
            throw new ProjectException(
                    mirror + ": " + path + " at " + at.ref() + " is not a plain file");
        }
        final CommandResult shown =
                runner.run(
                        Command.of(
                                "git", "-C", mirror.toString(), "show", at.commit() + ":" + path));
        if (!shown.successful()) {
            throw new ProjectException(
                    "Cannot read " + path + " in " + mirror + ": " + shown.standardError().strip());
        }
        return Optional.of(shown.standardOutput());
    }

    // Only an absent place or an empty directory is what a start can replace whole; a file, a link
    // (followed or dangling) or a directory with anything in it is someone's.
    private static boolean empty(Path mirror) {
        if (!Files.exists(mirror, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        if (!Files.isDirectory(mirror, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (java.util.stream.Stream<Path> inside = Files.list(mirror)) {
            return inside.findAny().isEmpty();
        } catch (java.io.IOException ex) {
            throw new ProjectException("Cannot read " + mirror + ": " + ex.getMessage(), ex);
        }
    }
}
