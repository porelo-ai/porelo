package org.fuin.porelo.app.kernel;

import java.nio.file.Path;

/**
 * Where Porelo keeps the files of the gate: its review checkouts and its backups.
 *
 * <p>One class per area, beside {@link PoreloPaths}, which keeps only the roots and what belongs to
 * the machine as a whole: a new location of an area is a change to its own file.
 *
 * @param paths The machine's roots.
 */
public record GatePaths(PoreloPaths paths) {

    /** Returns the host-owned start record retained while work waits in this mirror. */
    public static Path taskStart(Path mirror, String task) {
        return mirror.resolve("porelo-starts").resolve(task);
    }

    /**
     * Returns the directory recording what backups have been taken.
     *
     * <p>A bundle goes wherever the operator names it, so this is the only thing that knows one was
     * ever taken. It records where, not what: the file it names can be moved or replaced afterwards
     * and nothing here would know.
     *
     * @return The directory, which may not exist yet.
     */
    public Path backupRecords() {
        return paths.xdg().data().resolve("backups");
    }

    /**
     * Returns the directory the review threads of waiting pushes are kept in, one journal per task
     * container, readable by the owner account alone.
     *
     * <p>State, not data: a thread belongs to a push that waits, and loses its meaning when nothing
     * of it waits any more.
     *
     * @return The directory, which may not exist yet.
     */
    public Path reviewComments() {
        return paths.xdg().state().resolve("review-comments");
    }

    /**
     * Returns the directory the items held for the owner account's decision are kept in, one
     * journal per task, readable by the owner account alone.
     *
     * <p>State, not data: a hold belongs to a task's runs and is dropped with the task.
     *
     * @return The directory, which may not exist yet.
     */
    public Path reviewHolds() {
        return paths.xdg().state().resolve("review-holds");
    }

    /**
     * Returns the directory the merges prepared for a person's signature are made in, one folder
     * each, readable by the owner account alone.
     *
     * <p>State, not data: a folder goes with its preparation, and at the daemon's start all do.
     *
     * @return The directory, which may not exist yet.
     */
    public Path signedMerges() {
        return paths.xdg().state().resolve("signed-merges");
    }

    /** Returns the owner-only root for staged scanner imports and their terminal manifests. */
    public Path scannerImports() {
        return paths.xdg().state().resolve("scanner-imports");
    }

    /**
     * Returns the directory a forge comment is checked in by the message filter before a run is
     * handed it, reached by the owner account alone.
     *
     * <p>State, not data: each check's files are gone once its answer is read.
     *
     * @return The directory, which may not exist yet.
     */
    public Path commentChecks() {
        return paths.xdg().state().resolve("comment-check");
    }

    /**
     * Returns where a readable copy of waiting work is put.
     *
     * <p><strong>Visible, in the home directory, and not under the data directory.</strong> This is
     * the one thing Porelo makes for a person to open in their own editor rather than for itself to
     * read back, and {@code ~/.local/share} is where neither a file dialog nor a person looks. The
     * command exists so the safe way is also the convenient one; hiding its result would have
     * repaired the convenience in one place by breaking it in another.
     *
     * <p>It used to default beside the project file, which normally sits inside the operator's git
     * checkout - so reviewing an agent's work left an untracked directory in a repository Porelo
     * promises not to touch, committable by accident and cleaned up by nothing. Reported from a
     * test machine where one had sat for two days.
     *
     * @param project Project the work belongs to.
     * @param name The waiting ref's name.
     * @return The directory to check out into.
     */
    public Path reviewCheckout(String project, String name) {
        return reviews(paths.xdg()).resolve(project + "-" + name);
    }

    /**
     * Returns the directory review checkouts are in: in the home, so a person can open one in their
     * own editor.
     *
     * @param xdg The account's directories.
     * @return The directory, which need not exist.
     */
    public static Path reviews(final org.fuin.porelo.core.config.XdgPaths xdg) {
        return xdg.home().resolve("porelo").resolve("reviews");
    }
}
