package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Brings one subtree of a checkout to its source's branch, as {@code git subtree pull --squash}
 * would, without what the source's commits say.
 *
 * <p><strong>Never {@code git subtree pull} itself.</strong> It brings the source's commits into
 * the checkout and writes their subjects into the squash commit, so a private source's words would
 * go wherever the checkout is pushed. Here only the source's files arrive, and the message names
 * the directory and the two commits. The result has the shape {@code git subtree} gives it, so
 * {@code git subtree} works on it afterwards.
 *
 * <p>The person's own hooks run, as for any merge of theirs; one that lies in the directory pulled
 * would be the source's, and refuses the pull. No filter writes the files that arrive, since their
 * attributes are the source's.
 *
 * <p>A pull that fails leaves the branch, the index and the files as they were. The caller holds
 * off a second pull of the same checkout.
 */
public final class SubtreePull {

    /** What git keeps while another of its commands is under way. */
    private static final List<String> UNDER_WAY =
            List.of(
                    "index.lock",
                    "MERGE_HEAD",
                    "CHERRY_PICK_HEAD",
                    "REVERT_HEAD",
                    "rebase-merge",
                    "rebase-apply");

    private static final int SHORT = 10;

    private static final int MOST_NAMED = 5;

    /** How a pull ended. */
    public enum State {
        /** The directory is at the source's commit now. */
        PULLED,
        /** It already was. */
        UNCHANGED,
        /** It was not pulled, and the checkout is as it was unless the detail says otherwise. */
        FAILED
    }

    /**
     * What a pull came to.
     *
     * @param state How it ended.
     * @param detail Why it failed, for a person, or ""; also "" with {@code unread}.
     * @param commit The checkout's new commit, when pulled.
     * @param unread What the source answered when it could not be read, for the caller to sort.
     */
    public record Result(
            State state,
            String detail,
            @Nullable String commit,
            SourceRemote.@Nullable Reply unread) {}

    private final CommandRunner runner;

    private final SourceRemote remote;

    private final Path checkout;

    private final Duration limit;

    /**
     * Creates it.
     *
     * @param runner Runs git, without ever asking a person.
     * @param remote Reaches the source.
     * @param checkout The checkout's top level.
     * @param limit How long the merge with its hooks may take.
     */
    public SubtreePull(
            final CommandRunner runner,
            final SourceRemote remote,
            final Path checkout,
            final Duration limit) {
        this.runner = runner;
        this.remote = remote;
        this.checkout = checkout;
        this.limit = limit;
    }

    /**
     * Returns the files with changes that are not committed. A file git does not follow is not one:
     * a merge leaves it alone, or refuses before it changes anything.
     *
     * @return Their paths, none in a clean checkout.
     */
    public List<String> changes() {
        return runner
                .runOrFail(
                        git(
                                "status",
                                "--porcelain=v1",
                                "-z",
                                "--no-renames",
                                "--untracked-files=no"))
                .standardOutput()
                .transform(SubtreePull::entries)
                .stream()
                .map(entry -> entry.substring(Math.min(3, entry.length())))
                .toList();
    }

    /**
     * Pulls one directory.
     *
     * @param directory The subtree's directory.
     * @param address The address the person confirmed for it, judged by {@link
     *     SourceInputs#address}.
     * @param branch The branch it is pulled from.
     * @return How it ended.
     */
    public Result pull(final String directory, final String address, final String branch) {
        SourceInputs.prefix(directory);
        final List<String> underWay = underWay();
        if (!underWay.isEmpty()) {
            return failed(
                    "another git command is under way in the checkout ("
                            + String.join(", ", underWay)
                            + "): finish or abort it first");
        }
        final SubtreeHistory.Reading reading = new SubtreeHistory(runner, checkout).read("HEAD");
        final SubtreeHistory.Found found =
                reading.subtrees().stream()
                        .filter(each -> each.directory().equals(directory))
                        .findFirst()
                        .orElse(null);
        if (found == null) {
            return failed("the checkout's history names no subtree there");
        }
        if (!found.squashed()) {
            return failed(
                    "it was added or pulled without --squash: add it again with git subtree add"
                            + " --squash");
        }
        final SourceRemote.Branches tips = remote.branches(address, List.of(branch));
        if (!tips.reply().answered()) {
            return unread(tips.reply());
        }
        final String tip = tips.commits().get(branch);
        if (tip == null) {
            return failed("its address has no branch '" + SourceInputs.shown(branch) + "'");
        }
        if (tip.equals(found.split())) {
            return unchanged();
        }
        final String refused = refused(directory);
        if (refused != null) {
            return failed(refused);
        }
        final SourceRemote.Brought brought = remote.bring(address, branch, checkout);
        return switch (brought.state()) {
            case UNREAD -> unread(brought.reply());
            case SUBMODULE ->
                    failed("the source now holds a submodule, which no task's gate can take");
            case TOO_LARGE ->
                    failed(
                            "the source is larger than "
                                    + SubtreeCheckout.MOST_BYTES / (1024 * 1024)
                                    + " MB, which no checkout takes");
            case NOT_TAKEN -> failed("its files could not be brought into the checkout");
            case BROUGHT ->
                    brought.commit().equals(found.split())
                            ? unchanged()
                            : merged(directory, found, brought);
        };
    }

    /** Says what in the checkout itself refuses a merge, before anything is brought. */
    private @Nullable String refused(final String directory) {
        if (!runner.run(git("var", "GIT_AUTHOR_IDENT")).successful()
                || !runner.run(git("var", "GIT_COMMITTER_IDENT")).successful()) {
            return "git has no name and email for you in this checkout: set user.name and"
                    + " user.email";
        }
        return hooksIn(directory)
                ? "the checkout's git hooks lie in '"
                        + SourceInputs.shown(directory)
                        + "', so a pull would run what the source brings: set core.hooksPath to"
                        + " another place"
                : null;
    }

    private Result merged(
            final String directory,
            final SubtreeHistory.Found found,
            final SourceRemote.Brought brought) {
        // The fetch takes time, in which the person may have worked on.
        final String before = head().getFirst();
        final List<String> changed = changes();
        if (!changed.isEmpty()) {
            return failed(
                    "the checkout holds changes that are not committed by now: " + named(changed));
        }
        final List<String> inTheWay = ignoredInTheWay(directory, brought.tree());
        if (!inTheWay.isEmpty()) {
            return failed(
                    "the source brings files git ignores in the checkout, and yours there would be"
                            + " lost: "
                            + named(inTheWay));
        }
        final String squash =
                runner.runOrFail(
                                git(
                                                "-c",
                                                "i18n.commitEncoding=UTF-8",
                                                "commit-tree",
                                                brought.tree(),
                                                "-p",
                                                found.commit(),
                                                "-F",
                                                "-")
                                        .withInput(
                                                "Squashed '"
                                                        + directory
                                                        + "/' changes from "
                                                        + found.split().substring(0, SHORT)
                                                        + ".."
                                                        + brought.commit().substring(0, SHORT)
                                                        + "\n\ngit-subtree-dir: "
                                                        + directory
                                                        + "\ngit-subtree-split: "
                                                        + brought.commit()
                                                        + "\n"))
                        .standardOutput()
                        .strip();
        final List<String> merge = new ArrayList<>(withoutFilters());
        merge.addAll(
                List.of(
                        "merge",
                        "--quiet",
                        "--no-ff",
                        "--no-edit",
                        "--no-log",
                        "--no-stat",
                        "--no-autostash",
                        "--no-verify-signatures",
                        "--strategy=ort",
                        "-Xsubtree=" + directory,
                        "-m",
                        "Merge commit '" + squash + "'",
                        squash));
        try {
            runner.run(git(merge.toArray(String[]::new)).withTimeout(limit));
        } catch (final CommandException ex) {
            if (ex.limit() == null) {
                throw ex;
            }
            // Out of time: what the checkout is now decides, as after any other end.
        }
        // What the branch holds decides, not how the command ended: a hook after the commit can
        // fail, and a merge refused leaves the branch where it was.
        final List<String> now = head();
        if (now.equals(List.of(now.getFirst(), before, squash))) {
            return new Result(State.PULLED, "", now.getFirst(), null);
        }
        final List<String> conflicts =
                entries(
                        runner.run(git("diff", "--name-only", "--diff-filter=U", "-z"))
                                .standardOutput());
        final String why =
                conflicts.isEmpty()
                        ? "git did not take the merge: a hook of the checkout refused it, it could"
                                + " not be signed, or a file git does not follow is in the way"
                        : "the source and the checkout changed the same lines in "
                                + named(conflicts)
                                + ": pull it by hand with git subtree pull --squash";
        return failed(
                restored(before)
                        ? why
                        : why
                                + ". The checkout could not be put back as it was: look at it with"
                                + " git status, and run git merge --abort there");
    }

    /**
     * The person's ignored files a merge would write over without a word, as git does by default.
     */
    private List<String> ignoredInTheWay(final String directory, final String tree) {
        final List<String> ignored =
                entries(
                        runner.runOrFail(
                                        git(
                                                "ls-files",
                                                "-z",
                                                "--others",
                                                "--ignored",
                                                "--exclude-standard",
                                                "--",
                                                ":(literal)" + directory))
                                .standardOutput());
        if (ignored.isEmpty()) {
            return List.of();
        }
        final Set<String> brought = new TreeSet<>();
        final Set<String> folders = new TreeSet<>();
        for (final String file :
                entries(
                        runner.runOrFail(
                                        git(
                                                "ls-tree",
                                                "-r",
                                                "-z",
                                                "--name-only",
                                                "--full-tree",
                                                tree))
                                .standardOutput())) {
            final String path = directory + "/" + file;
            brought.add(path);
            folders.addAll(above(path));
        }
        return ignored.stream()
                .filter(
                        file ->
                                brought.contains(file)
                                        || folders.contains(file)
                                        || above(file).stream().anyMatch(brought::contains))
                .toList();
    }

    /** Every folder a path lies in. */
    private static List<String> above(final String path) {
        final List<String> all = new ArrayList<>();
        for (int at = path.lastIndexOf('/'); at > 0; at = path.lastIndexOf('/', at - 1)) {
            all.add(path.substring(0, at));
        }
        return all;
    }

    /** Puts the checkout back, and says whether it is as it was. */
    private boolean restored(final String before) {
        if (underWay().contains("MERGE_HEAD")) {
            // Never a reset: the abort alone keeps what a person has beside the merge.
            runner.run(git("merge", "--abort"));
        }
        return underWay().isEmpty() && head().getFirst().equals(before) && changes().isEmpty();
    }

    /** The branch's commit, and then its parents. */
    private List<String> head() {
        return List.of(
                runner.runOrFail(git("rev-list", "--parents", "--max-count=1", "HEAD"))
                        .standardOutput()
                        .strip()
                        .split(" "));
    }

    private List<String> underWay() {
        final List<String> ask = new ArrayList<>(List.of("rev-parse"));
        UNDER_WAY.forEach(name -> ask.addAll(List.of("--git-path", name)));
        final List<String> paths =
                runner.runOrFail(git(ask.toArray(String[]::new))).standardOutput().lines().toList();
        final List<String> there = new ArrayList<>();
        for (int i = 0; i < UNDER_WAY.size(); i++) {
            if (Files.exists(checkout.resolve(paths.get(i)), LinkOption.NOFOLLOW_LINKS)) {
                there.add(UNDER_WAY.get(i));
            }
        }
        return there;
    }

    /** Whether git would run a hook out of the directory, by its path or by a link to it. */
    private boolean hooksIn(final String directory) {
        final Path hooks =
                checkout.resolve(
                        runner.runOrFail(git("rev-parse", "--git-path", "hooks"))
                                .standardOutput()
                                .strip());
        if (!Files.isDirectory(hooks)) {
            return false;
        }
        try (Stream<Path> files = Files.list(hooks)) {
            // It may be missing from the work tree, as in a sparse checkout.
            final Path there = checkout.resolve(directory);
            final Path pulled =
                    Files.exists(there)
                            ? there.toRealPath()
                            : checkout.toRealPath().resolve(directory);
            if (hooks.toRealPath().startsWith(pulled)) {
                return true;
            }
            for (final Path file : files.filter(Files::exists).toList()) {
                if (file.toRealPath().startsWith(pulled)) {
                    return true;
                }
            }
            return false;
        } catch (final IOException ex) {
            throw new GateException("the checkout's hooks cannot be read", ex);
        }
    }

    /** Turns off every filter that writes files, which the source's attributes could ask for. */
    private List<String> withoutFilters() {
        final CommandResult configured =
                runner.run(git("config", "--null", "--name-only", "--get-regexp", "^filter\\."));
        final Set<String> drivers = new TreeSet<>();
        for (final String key : entries(configured.standardOutput())) {
            final int end = key.lastIndexOf('.');
            if (end > "filter.".length()) {
                drivers.add(key.substring(0, end));
            }
        }
        final List<String> off = new ArrayList<>();
        for (final String driver : drivers) {
            if (driver.indexOf('=') >= 0) {
                throw new GateException(
                        "a git filter whose name holds '=' cannot be turned off for the pull");
            }
            for (final String value : List.of(".smudge=", ".process=", ".required=false")) {
                off.addAll(List.of("-c", driver + value));
            }
        }
        return off;
    }

    private static List<String> entries(final String listed) {
        return Arrays.stream(listed.split("\0")).filter(entry -> !entry.isEmpty()).toList();
    }

    private static String named(final List<String> files) {
        final String some =
                String.join(
                        ", ", files.stream().limit(MOST_NAMED).map(SourceInputs::shown).toList());
        return files.size() > MOST_NAMED
                ? some + " and " + (files.size() - MOST_NAMED) + " more"
                : some;
    }

    private static Result failed(final String detail) {
        return new Result(State.FAILED, detail, null, null);
    }

    private static Result unread(final SourceRemote.Reply reply) {
        return new Result(State.FAILED, "", null, reply);
    }

    private static Result unchanged() {
        return new Result(State.UNCHANGED, "", null, null);
    }

    private Command git(final String... arguments) {
        final List<String> all =
                new ArrayList<>(List.of("git", "--no-replace-objects", "-C", checkout.toString()));
        all.addAll(Arrays.asList(arguments));
        return Command.of(all).withEnvironment(Map.of("LC_ALL", "C.UTF-8"));
    }
}
