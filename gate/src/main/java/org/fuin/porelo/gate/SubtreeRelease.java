package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Sends what a task changed in one source's directory to that source's own repository.
 *
 * <p><strong>The commits are made here, never by {@code git subtree split}.</strong> That command
 * takes its way through a history from lines of the messages, which the agent writes, and copies a
 * commit's whole message into every source it touches. Here only the recorded start and the
 * reviewed commit count: each commit between them that changed the directory becomes one commit on
 * top of the source's own, holding that directory's tree and nothing else.
 *
 * <p>No work is ever overwritten: a branch is made only where there is none, and goes on only from
 * a head this task put there. A release of work the agent rewrote is one more commit on top.
 */
public final class SubtreeRelease {

    /** The most commits of one release; more would keep a person waiting for a history. */
    static final int MOST_COMMITS = 5000;

    /** The message where the agent's own could tell one repository about another. */
    static final String FIXED = "Changes made together with other repositories";

    /** The message of what the checkout held before the task and its source does not. */
    static final String EARLIER = "Changes the checkout already held";

    /** The message of work the agent rewrote after it was released. */
    static final String AGAIN = "Changes after a later review";

    private final CommandRunner runner;

    private final Path mirror;

    private final SourceRemote remote;

    /**
     * Creates it.
     *
     * @param runner Runs git.
     * @param mirror The gate's mirror, which holds the reviewed commit.
     * @param remote Reaches the source.
     */
    public SubtreeRelease(
            final CommandRunner runner, final Path mirror, final SourceRemote remote) {
        this.runner = runner;
        this.mirror = mirror;
        this.remote = remote;
    }

    /**
     * One source as its task's start recorded it.
     *
     * @param directory Its directory.
     * @param address Its address.
     * @param branch The branch its changes go to.
     * @param split The source's commit the directory was last taken at.
     * @param start The checkout's commit the task started from.
     */
    public record Source(
            String directory, String address, String branch, String split, String start) {

        /** Judges each value again: a record is a file. */
        public Source {
            SourceInputs.prefix(directory);
            SourceInputs.address(address, true);
            SourceInputs.branch(branch);
            SourceInputs.commit(split);
            SourceInputs.commit(start);
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Source[" + directory + "]";
        }
    }

    /** What a release came to; the contract's states. */
    public enum State {
        /** The branch holds the work. */
        PUSHED,
        /** The task changed nothing in the directory. */
        UNCHANGED,
        /** Nothing went. */
        REFUSED,
        /** A push was sent and its end is not known. */
        UNCERTAIN
    }

    /**
     * What one release came to.
     *
     * @param state The state.
     * @param commit The commit at the source, or "" unless pushed; with {@link State#UNCERTAIN} the
     *     one that was sent.
     * @param detail Why, for a person, in Porelo's own words, or "".
     */
    public record Result(State state, String commit, String detail) {}

    /** Keeps which commits this task sent to a source, before they are sent. */
    @FunctionalInterface
    public interface Journal {

        /**
         * Keeps a commit that is about to be sent.
         *
         * @param commit The commit.
         */
        void sending(String commit);
    }

    /** Why a source's changes cannot go; its message is for a person. */
    private static final class Refused extends GateException {

        private static final long serialVersionUID = 1L;

        Refused(final String message) {
            super(message);
        }
    }

    /**
     * Releases one source's changes.
     *
     * @param source The source.
     * @param reviewed The commit that was reviewed, or passed on.
     * @param sent Every commit this task sent there before, of which the branch may hold any.
     * @param journal Keeps the new one before it is sent.
     * @return What came of it; never an exception for what one source refuses.
     */
    public Result release(
            final Source source,
            final String reviewed,
            final List<String> sent,
            final Journal journal) {
        SourceInputs.commit(reviewed);
        try (SourceRemote.Scratch scratch = remote.new Scratch()) {
            scratch.reading(mirror);
            return released(scratch, source, reviewed, sent, journal);
        } catch (final Refused ex) {
            return new Result(State.REFUSED, "", String.valueOf(ex.getMessage()));
        }
    }

    private Result released(
            final SourceRemote.Scratch scratch,
            final Source source,
            final String reviewed,
            final List<String> sent,
            final Journal journal) {
        final String wanted = tree(scratch, reviewed, source.directory());
        if (wanted == null) {
            throw new Refused("the directory is gone or no directory any more");
        }
        final String before = tree(scratch, source.start(), source.directory());
        if (sent.isEmpty() && wanted.equals(before)) {
            return new Result(State.UNCHANGED, "", "");
        }
        final SourceRemote.Branches there =
                remote.branches(source.address(), List.of(source.branch()));
        if (!there.reply().answered()) {
            throw new Refused("its address could not be read");
        }
        final String head = there.commits().get(source.branch());
        if (head != null && !sent.contains(head)) {
            throw new Refused(
                    "its branch '"
                            + SourceInputs.shown(source.branch())
                            + "' holds work this task did not put there");
        }
        fetched(scratch, source, head);
        if (head != null && wanted.equals(tree(scratch, head, ""))) {
            return new Result(State.PUSHED, head, "");
        }
        final String tip = built(scratch, source, reviewed, before, wanted, head);
        checked(scratch, source, head == null ? source.split() : head, tip, wanted);
        journal.sending(tip);
        return pushed(scratch, source, head, tip);
    }

    /** Brings the commit the new ones stand on, and the branch's head where there is one. */
    private void fetched(
            final SourceRemote.Scratch scratch, final Source source, final @Nullable String head) {
        final List<String> wanted = new ArrayList<>(List.of(source.split()));
        if (head != null) {
            wanted.add("refs/heads/" + source.branch());
        }
        final List<String> byCommit =
                new ArrayList<>(
                        List.of(
                                "fetch",
                                "--quiet",
                                "--no-tags",
                                "--no-write-fetch-head",
                                "--end-of-options",
                                source.address()));
        byCommit.addAll(wanted);
        if (remote.reach(scratch, source.address(), false, byCommit).answered()
                && holds(scratch, source.split())) {
            return;
        }
        // A server that gives no commit by its name gives its branches.
        if (!remote.reach(
                                scratch,
                                source.address(),
                                false,
                                List.of(
                                        "fetch",
                                        "--quiet",
                                        "--no-tags",
                                        "--no-write-fetch-head",
                                        "--end-of-options",
                                        source.address(),
                                        "+refs/heads/*:refs/source/*"))
                        .answered()
                || !holds(scratch, source.split())) {
            throw new Refused("the commit its directory was taken at could not be read there");
        }
    }

    private boolean holds(final SourceRemote.Scratch scratch, final String commit) {
        return runner.run(scratch.own("cat-file", "-e", commit + "^{commit}")).successful();
    }

    /** One commit between the start and the reviewed one. */
    private record Step(String commit, String parent, String tree) {}

    /** Makes the source's commits and returns the last. */
    private String built(
            final SourceRemote.Scratch scratch,
            final Source source,
            final String reviewed,
            final @Nullable String before,
            final String wanted,
            final @Nullable String head) {
        String tip = source.split();
        String tree = Objects.requireNonNull(tree(scratch, tip, ""), "a commit has a tree");
        boolean onHead = head == null;
        if (before != null && !before.equals(tree)) {
            tip = made(scratch, source.start(), before, tip, EARLIER);
            tree = before;
            onHead |= tip.equals(head);
        }
        for (final Step step : steps(scratch, source, reviewed)) {
            if (step.tree().equals(tree)) {
                continue;
            }
            tip = made(scratch, step.commit(), step.tree(), tip, message(scratch, source, step));
            tree = step.tree();
            onHead |= tip.equals(head);
        }
        // The agent rewrote what went out before: what is wanted now goes on top of it.
        return onHead || head == null ? tip : made(scratch, reviewed, wanted, head, AGAIN);
    }

    /** The commits after the start, oldest first, each with the directory's tree. */
    private List<Step> steps(
            final SourceRemote.Scratch scratch, final Source source, final String reviewed) {
        final List<String> listed =
                runner.runOrFail(
                                scratch.own(
                                        "rev-list",
                                        "--first-parent",
                                        "--reverse",
                                        "--parents",
                                        "--max-count=" + (MOST_COMMITS + 1),
                                        reviewed,
                                        "^" + source.start(),
                                        "--"))
                        .standardOutput()
                        .lines()
                        .toList();
        if (listed.size() > MOST_COMMITS) {
            throw new Refused("the task has more than " + MOST_COMMITS + " commits");
        }
        if (listed.isEmpty()) {
            return List.of();
        }
        final StringBuilder asked = new StringBuilder();
        for (final String line : listed) {
            asked.append(line.split(" ")[0]).append(':').append(source.directory()).append('\n');
        }
        final List<String> answers =
                runner.runOrFail(
                                scratch.own("cat-file", "--batch-check=%(objecttype) %(objectname)")
                                        .withInput(asked.toString()))
                        .standardOutput()
                        .lines()
                        .toList();
        if (answers.size() != listed.size()) {
            throw new GateException("git did not answer for every commit of the task");
        }
        final List<Step> steps = new ArrayList<>();
        for (int i = 0; i < listed.size(); i++) {
            final String[] ids = listed.get(i).split(" ");
            // A commit in between may lack the directory; the next one that has it says it all.
            if (answers.get(i).startsWith("tree ")) {
                steps.add(
                        new Step(
                                ids[0],
                                ids.length > 1 ? ids[1] : "",
                                answers.get(i).substring("tree ".length())));
            }
        }
        return steps;
    }

    /** The agent's message where the commit is this source's alone, else a fixed one. */
    private String message(
            final SourceRemote.Scratch scratch, final Source source, final Step step) {
        if (step.parent().isEmpty()) {
            return FIXED;
        }
        final String elsewhere =
                runner.runOrFail(
                                scratch.own(
                                        "diff-tree",
                                        "-r",
                                        "--name-only",
                                        "--no-renames",
                                        step.parent(),
                                        step.commit(),
                                        "--",
                                        ":(top)",
                                        ":(top,exclude,literal)" + source.directory()))
                        .standardOutput();
        if (!elsewhere.isBlank()) {
            return FIXED;
        }
        final String said =
                runner.runOrFail(
                                scratch.own(
                                        "log",
                                        "-1",
                                        "--no-show-signature",
                                        "--encoding=UTF-8",
                                        "--format=%B",
                                        step.commit()))
                        .standardOutput();
        // Such a line steers a later git subtree of whoever holds the source.
        return said.isBlank() || said.lines().anyMatch(line -> line.startsWith("git-subtree-"))
                ? FIXED
                : said;
    }

    /** Makes one commit with the author and the dates of the one it stands for. */
    private String made(
            final SourceRemote.Scratch scratch,
            final String from,
            final String tree,
            final String parent,
            final String message) {
        final String[] who =
                runner.runOrFail(
                                scratch.own(
                                        "log",
                                        "-1",
                                        "--no-show-signature",
                                        "--encoding=UTF-8",
                                        "--date=raw",
                                        "--format=%an%x00%ae%x00%ad%x00%cn%x00%ce%x00%cd%x00",
                                        from))
                        .standardOutput()
                        .split("\0", -1);
        final Map<String, String> identity = new LinkedHashMap<>();
        identity.put("GIT_AUTHOR_NAME", named(who[0]));
        identity.put("GIT_AUTHOR_EMAIL", who[1]);
        identity.put("GIT_AUTHOR_DATE", who[2]);
        identity.put("GIT_COMMITTER_NAME", named(who[3]));
        identity.put("GIT_COMMITTER_EMAIL", who[4]);
        identity.put("GIT_COMMITTER_DATE", who[5]);
        return runner.runOrFail(
                        scratch.own("commit-tree", "--no-gpg-sign", tree, "-p", parent, "-F", "-")
                                .withEnvironment(identity)
                                .withInput(message.strip() + "\n"))
                .standardOutput()
                .strip();
    }

    /** Git makes no commit of a name that is empty. */
    private static String named(final String name) {
        return name.isBlank() ? "unknown" : name;
    }

    /** Refuses what may not go before anything is sent, over every new commit and not the last. */
    private void checked(
            final SourceRemote.Scratch scratch,
            final Source source,
            final String base,
            final String tip,
            final String wanted) {
        if (!wanted.equals(tree(scratch, tip, ""))) {
            throw new Refused("what would be sent is not what was reviewed");
        }
        final List<String> chain =
                runner.runOrFail(scratch.own("rev-list", "--parents", tip, "^" + base, "--"))
                        .standardOutput()
                        .lines()
                        .toList();
        String next = tip;
        for (final String line : chain) {
            final String[] ids = line.split(" ");
            if (ids.length != 2 || !ids[0].equals(next)) {
                throw new Refused("what would be sent does not stand on the source's own history");
            }
            refuseSubmodule(scratch, ids[1], ids[0]);
            next = ids[1];
        }
        if (!next.equals(base)) {
            throw new Refused("what would be sent does not stand on the source's own history");
        }
    }

    /**
     * Names the files a task changed in no source's directory.
     *
     * @param runner Runs git.
     * @param mirror The mirror that holds the work.
     * @param start The commit the task started from.
     * @param reviewed Its work.
     * @param directories The sources' directories.
     * @return The files, by path; none for work that does not reach beyond its sources.
     * @throws GateException When git lists more than can be read.
     */
    public static List<String> outside(
            final CommandRunner runner,
            final Path mirror,
            final String start,
            final String reviewed,
            final List<String> directories) {
        final List<String> line =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "diff-tree",
                                "-r",
                                "-z",
                                "--name-only",
                                "--no-renames",
                                SourceInputs.commit(start),
                                SourceInputs.commit(reviewed),
                                "--",
                                ":/"));
        directories.forEach(
                directory -> line.add(":(top,exclude,literal)" + SourceInputs.prefix(directory)));
        final CommandResult listed =
                PendingReviewReader.reading(
                        new GitGate.Waiting(reviewed, ""),
                        () -> runner.runOrFail(Command.of(line)));
        if (listed.standardOutputCut()) {
            throw new GateException("the task changed more files than can be listed");
        }
        return java.util.Arrays.stream(listed.standardOutput().split("\0"))
                .filter(path -> !path.isEmpty())
                .toList();
    }

    private void refuseSubmodule(
            final SourceRemote.Scratch scratch, final String parent, final String commit) {
        final CommandResult listed =
                runner.runOrFail(
                        scratch.own(
                                "diff-tree",
                                "-r",
                                "-z",
                                "--raw",
                                "--no-renames",
                                "--no-abbrev",
                                parent,
                                commit,
                                "--"));
        if (listed.standardOutputCut()) {
            // What was cut off could hold a submodule, so nothing of it is judged.
            throw new Refused("one of its commits changes more files than a release can check");
        }
        final String[] changes = listed.standardOutput().split("\0");
        for (int i = 0; i + 1 < changes.length; i += 2) {
            // :<old mode> <new mode> <old> <new> <status>, then the path
            final String mode = changes[i].split(" ")[1];
            final String path = changes[i + 1];
            if (mode.equals("160000")
                    || !mode.equals("000000")
                            && path.substring(path.lastIndexOf('/') + 1)
                                    .equalsIgnoreCase(".gitmodules")) {
                throw new Refused(
                        "'"
                                + SourceInputs.shown(path)
                                + "' is a submodule or says where one is, which no release sends");
            }
        }
    }

    private Result pushed(
            final SourceRemote.Scratch scratch,
            final Source source,
            final @Nullable String head,
            final String tip) {
        final String ref = SourceInputs.branch(source.branch());
        // Not a force: what is sent always stands on the head named here, and the server moves the
        // branch only from exactly that head, or makes it only where there is none.
        final SourceRemote.Reply reply =
                remote.reach(
                        scratch,
                        source.address(),
                        true,
                        List.of(
                                "push",
                                "--quiet",
                                "--no-verify",
                                "--no-signed",
                                "--no-follow-tags",
                                "--recurse-submodules=no",
                                "--force-with-lease=" + ref + ":" + (head == null ? "" : head),
                                "--end-of-options",
                                source.address(),
                                tip + ":" + ref));
        if (reply.answered()) {
            return new Result(State.PUSHED, tip, "");
        }
        // What the branch holds now decides, whatever the push said.
        final SourceRemote.Branches now =
                remote.branches(source.address(), List.of(source.branch()));
        if (tip.equals(now.commits().get(source.branch()))) {
            return new Result(State.PUSHED, tip, "");
        }
        return now.reply().answered() && !reply.late()
                ? new Result(
                        State.REFUSED,
                        "",
                        "its repository did not take the push: a rule or hook there, or your rights,"
                                + " refuse the branch '"
                                + SourceInputs.shown(source.branch())
                                + "'")
                : new Result(
                        State.UNCERTAIN,
                        tip,
                        "the push was sent and its end is not known; releasing again is safe");
    }

    /** The tree of a commit's directory, or of the commit for "", or {@code null} for none. */
    private @Nullable String tree(
            final SourceRemote.Scratch scratch, final String commit, final String directory) {
        final CommandResult asked =
                runner.run(
                        scratch.own("cat-file", "--batch-check=%(objecttype) %(objectname)")
                                .withInput(
                                        (directory.isEmpty()
                                                        ? commit + "^{tree}"
                                                        : commit + ":" + directory)
                                                + "\n"));
        final String answer = asked.standardOutput().strip();
        return asked.successful() && answer.startsWith("tree ")
                ? answer.substring("tree ".length())
                : null;
    }
}
