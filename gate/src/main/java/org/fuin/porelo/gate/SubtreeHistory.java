package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.RemoteAddress;
import org.jspecify.annotations.Nullable;

/**
 * Finds the subtrees of a repository in its history, as {@code git subtree} left them there.
 *
 * <p><strong>A commit's message is text anyone writes.</strong> {@code git subtree} reads its lines
 * wherever they stand, so a commit that only says them would make a source of any directory. Here a
 * commit counts when it has the shape git gives it: the squash commit, which holds the source's
 * tree and at most one parent, or the merge that names the history it joined.
 *
 * <p><strong>Squashed is what did not arrive.</strong> A pull without {@code --squash} writes no
 * line of its own, so a subtree counts as squashed only when no source commit named for it is in
 * the history read.
 */
public final class SubtreeHistory {

    private static final String DIRECTORY = "git-subtree-dir: ";

    private static final String SPLIT = "git-subtree-split: ";

    private static final String MAINLINE = "git-subtree-mainline: ";

    private static final String REMOTES = "refs/remotes/";

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private final CommandRunner runner;

    private final Path repository;

    /**
     * Creates a reader of one repository.
     *
     * @param runner Runs git.
     * @param repository A checkout or a bare repository.
     */
    public SubtreeHistory(final CommandRunner runner, final Path repository) {
        this.runner = runner;
        this.repository = repository;
    }

    /**
     * A remote of the checkout that holds a subtree's source commit.
     *
     * @param name Its name.
     * @param address Its address, without a credential; a path on this machine is absolute.
     * @param branch The branch of it that holds the commit: its default branch, else the only one,
     *     or {@code null} when several others do.
     */
    public record Remote(String name, String address, @Nullable String branch) {

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Remote[" + name + "]";
        }
    }

    /**
     * A subtree.
     *
     * @param directory Its directory, without a slash at the end; not yet judged by {@link
     *     SourceInputs}.
     * @param split The source commit it was last added or pulled at.
     * @param commit The commit that says so.
     * @param squashed Whether none of its source's commits is in the history.
     * @param remotes The remotes that hold {@code split}, by name.
     */
    public record Found(
            String directory, String split, String commit, boolean squashed, List<Remote> remotes) {

        /** Constructor. */
        public Found {
            remotes = List.copyOf(remotes);
        }
    }

    /**
     * What a history says.
     *
     * @param commit The commit it was read from, or "" in a repository without one.
     * @param subtrees The subtrees, by directory.
     * @param unproven Directories a commit's message names as a subtree without having the shape
     *     {@code git subtree} gives such a commit.
     * @param submodules The submodules' paths, or the {@code .gitmodules} file where it alone is
     *     left.
     * @param shallow Whether the history is cut, so that a subtree may lie beyond the cut.
     */
    public record Reading(
            String commit,
            List<Found> subtrees,
            List<String> unproven,
            List<String> submodules,
            boolean shallow) {

        /** Constructor. */
        public Reading {
            subtrees = List.copyOf(subtrees);
            unproven = List.copyOf(unproven);
            submodules = List.copyOf(submodules);
        }
    }

    /** One commit whose message names a subtree. */
    private record Named(
            String commit,
            String tree,
            List<String> parents,
            String subject,
            List<String> directories,
            List<String> splits,
            boolean mainline) {

        /** Whether the message names one directory and one commit, as git's does. */
        boolean single() {
            return directories.size() == 1
                    && splits.size() == 1
                    && COMMIT.matcher(splits.getFirst()).matches();
        }

        /** Whether it is the merge that joined the history it names. */
        boolean joins() {
            return mainline && parents.size() == 2 && parents.get(1).equals(splits.getFirst());
        }

        /** Whether it is shaped as the commit a squash makes. */
        boolean squash() {
            return !mainline
                    && parents.size() <= 1
                    && subject.startsWith("Squashed '" + directories.getFirst() + "/' ");
        }
    }

    /**
     * Reads the history of one commit.
     *
     * @param revision A branch's full reference, a commit or {@code HEAD}.
     * @return What it says.
     * @throws org.fuin.porelo.core.process.CommandException When git cannot read it.
     */
    public Reading read(final String revision) {
        final Command asked =
                git("rev-parse", "--verify", "--quiet", "--end-of-options", revision + "^{commit}");
        final CommandResult resolved = runner.run(asked);
        if (!resolved.successful() && resolved.exitCode() != 1) {
            // 1 says there is no such commit; anything else is no answer about its subtrees.
            throw new CommandException(asked, resolved);
        }
        final String commit = resolved.standardOutput().strip();
        if (!resolved.successful() || !COMMIT.matcher(commit).matches()) {
            return new Reading("", List.of(), List.of(), List.of(), false);
        }
        final boolean shallow =
                runner.runOrFail(git("rev-parse", "--is-shallow-repository"))
                        .standardOutput()
                        .strip()
                        .equals("true");
        final List<Named> named = named(commit);
        final Map<String, List<Named>> proven = new TreeMap<>();
        final Set<String> unproven = new TreeSet<>();
        if (!named.isEmpty()) {
            sort(commit, named, proven, unproven);
        }
        final List<Found> found = new ArrayList<>();
        if (!proven.isEmpty()) {
            final Set<String> arrived = arrived(commit, proven.values());
            final Map<String, String> addresses = addresses();
            proven.forEach(
                    (directory, entries) -> {
                        final Named newest = entries.getFirst();
                        final String split = newest.splits().getFirst();
                        found.add(
                                new Found(
                                        directory,
                                        split,
                                        newest.commit(),
                                        entries.stream()
                                                .noneMatch(
                                                        e ->
                                                                arrived.contains(
                                                                        e.splits().getFirst())),
                                        remotes(split, addresses)));
                    });
        }
        return new Reading(commit, found, List.copyOf(unproven), submodules(commit), shallow);
    }

    /**
     * Returns the commit checked out, which tells whether anything has to be read again.
     *
     * @return Its full name.
     * @throws CommandException When there is none or git cannot say.
     */
    public String head() {
        return runner.runOrFail(git("rev-parse", "--verify", "HEAD")).standardOutput().strip();
    }

    /**
     * Returns the top directory of the checkout git finds here, which can be one further up.
     *
     * @return It, or {@code null} when git finds none it reads for this account.
     */
    public @Nullable Path top() {
        final CommandResult found = runner.run(git("rev-parse", "--show-toplevel"));
        final String path = found.standardOutput().replaceFirst("\n$", "");
        return found.successful() && !path.isEmpty() ? Path.of(path) : null;
    }

    /**
     * Returns the repository's own address.
     *
     * @return The address of its remote {@code origin}, without a credential, or "" when it has
     *     none or a password cannot be told apart in it.
     */
    public String origin() {
        final String plain =
                LocalRepository.remote(runner, repository, "origin", RemoteAddress::new).plain();
        return plain == null || plain.isEmpty() ? "" : address(plain);
    }

    /**
     * Returns the branch checked out, in a bare repository its default one.
     *
     * @return Its name, or "" when none is.
     */
    public String branch() {
        final CommandResult named = runner.run(git("symbolic-ref", "--quiet", "--short", "HEAD"));
        return named.successful() ? named.standardOutput().strip() : "";
    }

    /** The commits whose message names a subtree, newest first. */
    private List<Named> named(final String commit) {
        // A line of a message cannot pass for the head of a commit: it does not know this word.
        final String head = UUID.randomUUID() + " ";
        final List<Named> all = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        final Runnable ended =
                () -> {
                    if (!lines.isEmpty()) {
                        all.add(parsed(lines, head.length()));
                        lines.clear();
                    }
                };
        streamed(
                line -> {
                    if (line.startsWith(head)) {
                        ended.run();
                    }
                    if (line.startsWith(head)
                            || lines.size() == 1
                            || line.startsWith(DIRECTORY)
                            || line.startsWith(SPLIT)
                            || line.startsWith(MAINLINE)) {
                        lines.add(line);
                    }
                },
                "log",
                "--topo-order",
                "--no-show-signature",
                "--no-color",
                "--encoding=UTF-8",
                "--basic-regexp",
                "--grep=^" + DIRECTORY,
                "--format=tformat:" + head + "%H %T %P%n%B",
                commit,
                "--");
        ended.run();
        return all;
    }

    private static Named parsed(final List<String> lines, final int head) {
        final String[] ids = lines.getFirst().substring(head).strip().split(" ");
        final List<String> directories = new ArrayList<>();
        final List<String> splits = new ArrayList<>();
        boolean mainline = false;
        for (final String line : lines.subList(1, lines.size())) {
            if (line.startsWith(DIRECTORY)) {
                directories.add(line.substring(DIRECTORY.length()).replaceAll("/+$", ""));
            } else if (line.startsWith(SPLIT)) {
                splits.add(line.substring(SPLIT.length()).strip());
            } else if (line.startsWith(MAINLINE)) {
                mainline = true;
            }
        }
        return new Named(
                ids[0],
                ids[1],
                List.of(ids).subList(2, ids.length),
                lines.size() > 1 ? lines.get(1) : "",
                directories,
                splits,
                mainline);
    }

    /** Parts what git wrote from what only says so, for the directories the commit still holds. */
    private void sort(
            final String commit,
            final List<Named> named,
            final Map<String, List<Named>> proven,
            final Set<String> unproven) {
        final Set<String> asked = new TreeSet<>();
        for (final Named each : named) {
            each.directories().forEach(directory -> asked.add(commit + ":" + directory));
            if (each.single()) {
                asked.add(each.splits().getFirst() + "^{tree}");
            }
        }
        final Map<String, String> trees = trees(List.copyOf(asked));
        // A squash stands on nothing, or on the squash before it: never on anybody's work.
        final Map<String, String> squashes = new HashMap<>();
        for (final Named each : named) {
            if (each.single() && each.squash()) {
                squashes.put(each.commit(), each.directories().getFirst());
            }
        }
        for (final Named each : named) {
            final String sourceTree =
                    each.single() ? trees.get(each.splits().getFirst() + "^{tree}") : null;
            final boolean genuine =
                    each.single()
                            && (each.mainline()
                                    ? each.joins()
                                    : each.squash()
                                            && each.parents().stream()
                                                    .allMatch(
                                                            parent ->
                                                                    each.directories()
                                                                            .getFirst()
                                                                            .equals(
                                                                                    squashes.get(
                                                                                            parent)))
                                            // The source's commit is here only with its remote.
                                            && (sourceTree == null
                                                    || sourceTree.equals(each.tree())));
            for (final String directory : each.directories()) {
                // Removed or renamed since: no source, and no reason to stop a start.
                if (directory.isEmpty() || !trees.containsKey(commit + ":" + directory)) {
                    continue;
                }
                if (genuine) {
                    proven.computeIfAbsent(directory, key -> new ArrayList<>()).add(each);
                } else {
                    unproven.add(directory);
                }
            }
        }
        unproven.removeAll(proven.keySet());
    }

    /**
     * The trees among the named objects, each by its name; what is missing or no tree is not in.
     */
    private Map<String, String> trees(final List<String> names) {
        final List<String> answers =
                runner.runOrFail(
                                git("cat-file", "--batch-check=%(objecttype) %(objectname)")
                                        .withInput(String.join("\n", names) + "\n"))
                        .standardOutput()
                        .lines()
                        .toList();
        if (answers.size() != names.size()) {
            throw new GateException("git did not answer for every object of the subtrees");
        }
        final Map<String, String> trees = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            if (answers.get(i).startsWith("tree ")) {
                trees.put(names.get(i), answers.get(i).substring("tree ".length()));
            }
        }
        return trees;
    }

    /** The source commits among those named that are in the history itself. */
    private Set<String> arrived(
            final String commit, final java.util.Collection<List<Named>> entries) {
        final Set<String> splits = new HashSet<>();
        entries.forEach(all -> all.forEach(each -> splits.add(each.splits().getFirst())));
        final Set<String> arrived = new HashSet<>();
        streamed(
                line -> {
                    if (splits.contains(line)) {
                        arrived.add(line);
                    }
                },
                "rev-list",
                commit,
                "--");
        return arrived;
    }

    /** The remotes' addresses, by name. */
    private Map<String, String> addresses() {
        final Map<String, String> addresses = new TreeMap<>();
        runner.runOrFail(git("remote"))
                .standardOutput()
                .lines()
                .forEach(
                        name -> {
                            final String plain =
                                    LocalRepository.remote(
                                                    runner, repository, name, RemoteAddress::new)
                                            .plain();
                            if (plain != null && !plain.isEmpty()) {
                                addresses.put(name, address(plain));
                            }
                        });
        return addresses;
    }

    /** An address without a credential, a path of it as it is from anywhere on this machine. */
    private String address(final String plain) {
        if (plain.startsWith("file:///")) {
            return plain.substring("file://".length());
        }
        final int slash = plain.indexOf('/');
        final int colon = plain.indexOf(':');
        final boolean path = colon < 0 || slash >= 0 && slash < colon;
        return path && !plain.startsWith("/")
                ? repository.toAbsolutePath().resolve(plain).normalize().toString()
                : plain;
    }

    private List<Remote> remotes(final String split, final Map<String, String> addresses) {
        // Fails where the commit is not here at all, and then no remote brought it.
        final CommandResult holding =
                runner.run(
                        git(
                                "for-each-ref",
                                "--contains=" + split,
                                "--format=%(refname) %(symref)",
                                REMOTES));
        if (!holding.successful()) {
            return List.of();
        }
        final Map<String, Set<String>> branches = new TreeMap<>();
        final Map<String, String> defaults = new TreeMap<>();
        holding.standardOutput()
                .lines()
                .forEach(
                        line -> {
                            final String[] ref = line.strip().split(" ");
                            final String name = remoteOf(ref[0], addresses.keySet());
                            if (name == null) {
                                return;
                            }
                            final String prefix = REMOTES + name + "/";
                            if (ref.length > 1 && ref[1].startsWith(prefix)) {
                                defaults.put(name, ref[1].substring(prefix.length()));
                            } else {
                                branches.computeIfAbsent(name, key -> new TreeSet<>())
                                        .add(ref[0].substring(prefix.length()));
                            }
                        });
        final List<Remote> remotes = new ArrayList<>();
        branches.forEach(
                (name, held) -> {
                    final String preferred = defaults.get(name);
                    final String branch =
                            preferred != null && held.contains(preferred)
                                    ? preferred
                                    : held.size() == 1 ? held.iterator().next() : null;
                    remotes.add(
                            new Remote(
                                    name,
                                    java.util.Objects.requireNonNull(
                                            addresses.get(name), "a remote named with an address"),
                                    branch));
                });
        return remotes;
    }

    /** The remote a tracking reference belongs to: a remote's name may hold a slash. */
    private static @Nullable String remoteOf(final String ref, final Set<String> names) {
        return names.stream()
                .filter(name -> ref.startsWith(REMOTES + name + "/"))
                .max(Comparator.comparingInt(String::length))
                .orElse(null);
    }

    private List<String> submodules(final String commit) {
        final List<String> pointers = new ArrayList<>();
        final List<String> files = new ArrayList<>();
        streamed(
                line -> {
                    final int tab = line.indexOf('\t');
                    final String path = tab < 0 ? "" : line.substring(tab + 1);
                    if (line.startsWith("160000 ")) {
                        pointers.add(path);
                    } else if (path.equals(".gitmodules") || path.endsWith("/.gitmodules")) {
                        files.add(path);
                    }
                },
                "ls-tree",
                "-r",
                "--full-tree",
                commit);
        return pointers.isEmpty() ? files : pointers;
    }

    private void streamed(
            final java.util.function.Consumer<String> lines, final String... arguments) {
        runner.streamOutput(git(arguments), lines).orFail();
    }

    private Command git(final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "--no-replace-objects",
                                "-c",
                                "core.quotePath=false",
                                "-C",
                                repository.toString()));
        all.addAll(Arrays.asList(arguments));
        return Command.of(all).withEnvironment(Map.of("LC_ALL", "C.UTF-8"));
    }
}
