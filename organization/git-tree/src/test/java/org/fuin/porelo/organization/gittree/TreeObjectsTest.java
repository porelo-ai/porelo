package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.OpenProgram;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.vault.CardException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for how {@link TreeObjects} takes git's answers: from a program that says what a test
 * scripts, and from git itself on a repository whose names and commits are odd.
 */
class TreeObjectsTest {

    private static final String ONE = "1".repeat(40);

    private static final String TWO = "2".repeat(40);

    private static final String THREE = "3".repeat(40);

    /** A line of three commits, oldest first. */
    private static final List<Map.Entry<String, String>> LINE =
            List.of(Map.entry(ONE, ""), Map.entry(TWO, ONE), Map.entry(THREE, TWO));

    @TempDir Path dir;

    private final ProcessCommandRunner git = new ProcessCommandRunner();

    /** Keeps a program open that says what it was given and then ends. */
    private record Saying(byte[] said, int exitCode, List<Boolean> closed)
            implements CommandRunner {

        private Saying(final String said) {
            this(said.getBytes(StandardCharsets.UTF_8), 0, new ArrayList<>());
        }

        @Override
        public CommandResult run(final Command command) {
            throw new AssertionError("nothing is run to completion here");
        }

        @Override
        public OpenProgram open(final Command command) {
            final InputStream out = new ByteArrayInputStream(said);
            return new OpenProgram() {
                @Override
                public <T> T ask(final byte[] question, final Answer<T> answer) {
                    try {
                        return answer.read(out);
                    } catch (final IOException ex) {
                        throw new CommandException(command, ex);
                    }
                }

                @Override
                public CommandResult finish() {
                    return new CommandResult(command, exitCode, "", "it broke");
                }

                @Override
                public void close() {
                    closed.add(true);
                }
            };
        }
    }

    private static TreeObjects reading(final CommandRunner runner) {
        return new TreeObjects(runner, () -> Command.of("git", "cat-file", "--batch"));
    }

    private static Map<String, List<String>> changed(final CommandRunner runner) {
        return TreeObjects.changed(runner, Command.of("git", "log"), LINE, path -> true);
    }

    private static void cannotSay(final String as, final ThrowingCallable read) {
        assertThat(catchThrowable(read))
                .as(as)
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY));
    }

    // Harm: a cut or foreign answer is read as a file's content, and judged as what was filed.
    @Test
    void anAnswerThatIsNotTheWholeObjectAskedForIsRefused() {
        final Map<String, String> answers =
                new TreeMap<>(
                        Map.of(
                                "nothing at all", "",
                                "a cut first line", ONE + " blob",
                                "a cut content", ONE + " blob 5\nabc",
                                "no end after the content", ONE + " blob 3\nabc",
                                "a content longer than its size", ONE + " blob 3\nabcd\n",
                                "another object", TWO + " blob 3\nabc\n",
                                "another object that is missing", TWO + " missing\n",
                                "words of another form", "fatal: no\n",
                                "a size that is no number", ONE + " blob -1\n\n",
                                "a first line without an end", "x".repeat(1000)));
        answers.forEach(
                (as, answer) -> {
                    final Saying saying = new Saying(answer);
                    cannotSay(as, () -> reading(saying).file(ONE, 100));
                    assertThat(saying.closed())
                            .as("the program is ended after %s", as)
                            .isNotEmpty();
                });
    }

    @Test
    void anObjectGitHasNotIsNoFileThatIsNotThere() {
        assertThatThrownBy(() -> reading(new Saying(ONE + " missing\n")).at(ONE, "owners.yml"))
                .isInstanceOf(CardException.class)
                .hasMessageContaining("missing");
        assertThatThrownBy(() -> reading(new Saying(ONE + " tree 0\n\n")).file(ONE, 100))
                .as("nor is one of another type")
                .isInstanceOf(CardException.class);
    }

    @Test
    void aWordThatIsNoIdIsNeverAsked() {
        for (final String word : List.of("", "main", ONE + "\n" + TWO, "-e")) {
            assertThatThrownBy(() -> reading(new Saying("")).commit(word))
                    .as("'%s'", word)
                    .isInstanceOf(CardException.class);
        }
    }

    /** A commit as {@link TreeObjects#FORMAT} has git write it. */
    private static String logged(final String commit, final String parents, final String... paths) {
        return "\0"
                + commit
                + " "
                + parents
                + "\0\0"
                + (paths.length == 0 ? "" : "\n" + String.join("\0", paths) + "\0");
    }

    @Test
    void aWholeAnswerOfTheLogGivesEachCommitItsPaths() {
        final Saying log =
                new Saying(
                        logged(ONE, "", "a", TWO + " " + ONE, "\nlead")
                                + logged(TWO, ONE)
                                + logged(THREE, TWO + " " + ONE, "people/x.card"));

        assertThat(changed(log))
                .containsExactly(
                        Map.entry(ONE, List.of("a", TWO + " " + ONE, "\nlead")),
                        Map.entry(TWO, List.of()),
                        Map.entry(THREE, List.of("people/x.card")));
        assertThat(log.closed()).as("the program is ended").isNotEmpty();
    }

    // Harm: a long history in which the same files change again and again fills the memory.
    @Test
    void aPathManyCommitsChangedIsHeldOnce() {
        final Map<String, List<String>> changed =
                changed(
                        new Saying(
                                logged(ONE, "", "people/x.card")
                                        + logged(TWO, ONE, "people/x.card")
                                        + logged(THREE, TWO)));

        assertThat(changed.get(TWO).getFirst())
                .isEqualTo("people/x.card")
                .isSameAs(changed.get(ONE).getFirst());
    }

    // Harm: a commit left out of git's answer is read as one that changed nothing, so nobody
    // judges who signed it.
    @Test
    void anAnswerOfTheLogThatIsNotTheWholeLineIsRefused() {
        final String whole = logged(ONE, "", "a") + logged(TWO, ONE, "b") + logged(THREE, TWO, "c");
        final Map<String, String> answers =
                new TreeMap<>(
                        Map.of(
                                "nothing at all", "",
                                "the newest commit left out",
                                        logged(ONE, "", "a") + logged(TWO, ONE, "b"),
                                "one in the middle left out",
                                        logged(ONE, "", "a") + logged(THREE, TWO, "c"),
                                "two in the other order",
                                        logged(TWO, ONE, "b")
                                                + logged(ONE, "", "a")
                                                + logged(THREE, TWO, "c"),
                                "another parent",
                                        logged(ONE, "", "a")
                                                + logged(TWO, THREE, "b")
                                                + logged(THREE, TWO, "c"),
                                "one commit too many", whole + logged(ONE, "", "a"),
                                "a path cut within", whole.substring(0, whole.length() - 1),
                                "no path where one is said to follow",
                                        whole.substring(0, whole.length() - 2),
                                "something before the first commit", "x" + whole,
                                "a line's end for a path",
                                        logged(ONE, "", "a") + logged(TWO, ONE) + "\n"));
        assertThat(changed(new Saying(whole))).as("the answer the others are made from").hasSize(3);

        answers.forEach((as, answer) -> cannotSay(as, () -> changed(new Saying(answer))));
        cannotSay(
                "a git that failed at its end",
                () ->
                        changed(
                                new Saying(
                                        whole.getBytes(StandardCharsets.UTF_8),
                                        128,
                                        new ArrayList<>())));
    }

    private byte[] git(final byte @Nullable [] input, final String... words) {
        final List<String> all = new ArrayList<>(List.of("git", "--git-dir=" + dir.resolve("r")));
        all.addAll(List.of(words));
        final Command command =
                Command.of(all)
                        .in(dir)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL", "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM", "1",
                                        "GIT_AUTHOR_NAME", "a",
                                        "GIT_AUTHOR_EMAIL", "a@example.org",
                                        "GIT_COMMITTER_NAME", "a",
                                        "GIT_COMMITTER_EMAIL", "a@example.org"));
        return git.runOrFail(input == null ? command : command.withBinaryInput(input))
                .standardOutput()
                .getBytes(StandardCharsets.UTF_8);
    }

    private String made(final byte @Nullable [] input, final String... words) {
        return new String(git(input, words), StandardCharsets.UTF_8).strip();
    }

    private static byte[] utf8(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private String blob(final String text) {
        return made(utf8(text), "hash-object", "-w", "--stdin");
    }

    /** One entry of a tree as git keeps it. */
    private static byte[] entry(final String mode, final String name, final String id) {
        final ByteArrayOutputStream entry = new ByteArrayOutputStream();
        entry.writeBytes(utf8(mode + " " + name + "\0"));
        entry.writeBytes(HexFormat.of().parseHex(id));
        return entry.toByteArray();
    }

    /** Writes a tree as it is given, also one git would not make. */
    private String tree(final byte[]... entries) {
        final ByteArrayOutputStream tree = new ByteArrayOutputStream();
        for (final byte[] entry : entries) {
            tree.writeBytes(entry);
        }
        return made(
                tree.toByteArray(), "hash-object", "-w", "-t", "tree", "--literally", "--stdin");
    }

    private String commit(final String tree, final String... parents) {
        final List<String> words = new ArrayList<>(List.of("commit-tree", tree));
        for (final String parent : parents) {
            words.addAll(List.of("-p", parent));
        }
        return made(utf8("change"), words.toArray(String[]::new));
    }

    @Test
    void theLogNamesTheSamePathsAsADiffOfEachCommitWithItsParent() throws Exception {
        made(null, "init", "-q", "--bare");
        final String a = blob("a");
        final String b = blob("b");
        final String header = TWO + " " + ONE;
        final String first =
                commit(
                        tree(
                                entry("100644", "\nlead", a),
                                entry("100644", header, a),
                                entry("40000", "people", tree(entry("100644", "x.card", a))),
                                entry("100644", "x\r\ny", a)));
        final String none = commit(made(null, "rev-parse", first + "^{tree}"), first);
        final String side = commit(tree(entry("100644", "side", a)), first);
        final String merge =
                commit(
                        tree(
                                entry("100644", header, b),
                                entry("40000", "people", tree(entry("100644", "y.card", a))),
                                entry("120000", "x\r\ny", a)),
                        none,
                        side);
        final String last = commit(tree(entry("100644", "\u00e4 \"q\"\t", a)), merge);
        made(null, "update-ref", "refs/heads/main", last);

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            final List<Map.Entry<String, String>> line = repository.line(null);
            final Map<String, List<String>> together = repository.changed(line, path -> true);

            assertThat(together).hasSize(4);
            assertThat(together.get(none)).as("a commit that changed nothing").isEmpty();
            assertThat(together.get(merge)).as("a merge").contains("people/y.card", "x\r\ny");
            for (final Map.Entry<String, String> commit : line) {
                assertThat(together.get(commit.getKey()))
                        .as("%s", commit)
                        .isEqualTo(repository.changed(commit.getKey(), commit.getValue()));
            }
        }
    }

    @Test
    void aPathIsFoundAsGitListsItAndOnlyARegularFileIsOne() throws Exception {
        made(null, "init", "-q", "--bare");
        final String a = blob("a");
        final String b = blob("b");
        final String commit =
                commit(
                        tree(
                                entry("100644", "file", a),
                                entry("120000", "link", a),
                                entry("160000", "module", ONE),
                                entry("100755", "run", b),
                                entry("100664", "shared", b),
                                entry("40000", "twice", tree(entry("100644", "x", a))),
                                entry("40000", "twice", tree(entry("100644", "y", b)))));

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            assertThat(repository.object(commit, "file")).contains(a);
            assertThat(repository.object(commit, "run")).contains(b);
            assertThat(repository.object(commit, "shared")).contains(b);
            assertThat(repository.object(commit, "twice/x")).contains(a);
            assertThat(repository.object(commit, "twice/y")).contains(b);
            for (final String none :
                    List.of("nowhere", "file/x", "link/x", "module/x", "twice/z")) {
                assertThat(repository.object(commit, none)).as(none).isEmpty();
            }
            Map.of("link", "a symbolic link", "module", "a submodule", "twice", "a folder")
                    .forEach(
                            (other, kind) ->
                                    assertThatThrownBy(() -> repository.object(commit, other))
                                            .as(other)
                                            .isInstanceOf(CardException.class)
                                            .hasMessage("expected a regular file, not " + kind));
        }
    }

    // Harm: whoever can push one huge folder stops every read of the organization, where the
    // commit alone is refused.
    @Test
    void aFileIsFoundInAFolderOfAnySize() throws Exception {
        made(null, "init", "-q", "--bare");
        final String a = blob("a");
        final ByteArrayOutputStream huge = new ByteArrayOutputStream();
        for (int made = 0; huge.size() <= 17 * 1024 * 1024; made++) {
            huge.writeBytes(entry("100644", "n" + "%07d".formatted(made) + "x".repeat(4000), a));
        }
        final String people = tree(entry("100644", "x.card", a));
        final String commit = commit(tree(huge.toByteArray(), entry("40000", "people", people)));

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            assertThat(repository.object(commit, "people/x.card")).contains(a);
            assertThat(repository.object(commit, "people/y.card")).isEmpty();
            assertThat(repository.text(a)).as("the next object").isEqualTo("a");
        }
    }

    // Git writes a folder in order; one that is not must not hide a file from the judge.
    @Test
    void aFileIsFoundInAFolderOutOfOrder() throws Exception {
        made(null, "init", "-q", "--bare");
        final String a = blob("a");
        final String commit = commit(tree(entry("100644", "z", a), entry("100644", "b", a)));

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            assertThat(repository.object(commit, "b")).contains(a);
        }
    }

    @Test
    void aFolderCutOrInAnotherFormIsRefused() {
        final String commit = ONE + " commit 47\ntree " + TWO + "\n\n";
        final String id = "\1".repeat(20);
        for (final String folder :
                List.of(
                        "100644 a\0" + id.substring(1),
                        "100644 a",
                        "100644 \0" + id,
                        "100644a\0" + id,
                        "1006440 a\0" + id,
                        "x a\0" + id,
                        "100644")) {
            cannotSay(
                    folder,
                    () ->
                            reading(
                                            new Saying(
                                                    commit
                                                            + "\n"
                                                            + TWO
                                                            + " tree "
                                                            + folder.length()
                                                            + "\n"
                                                            + folder
                                                            + "\n"))
                                    .at(ONE, "a"));
        }
        final String whole = "100644 a\0" + id;
        cannotSay(
                "an answer that ends within the folder",
                () ->
                        reading(new Saying(commit + "\n" + TWO + " tree 28\n" + "100644 a"))
                                .at(ONE, "a"));
        assertThat(
                        reading(new Saying(commit + "\n" + TWO + " tree 29\n" + whole + "\n"))
                                .at(ONE, "a"))
                .as("the answer the others are made from")
                .contains("01".repeat(20));
    }

    @Test
    void aFolderThatIsMissingIsNoFileThatIsNotThere() throws Exception {
        made(null, "init", "-q", "--bare");
        final String commit = commit(tree(entry("40000", "people", THREE)));

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            assertThatThrownBy(() -> repository.object(commit, "people/x.card"))
                    .isInstanceOf(CardException.class)
                    .hasMessageContaining("missing");
        }
    }

    @Test
    void aFileTooLongIsRefusedAndTheNextOneStillRead() throws Exception {
        made(null, "init", "-q", "--bare");
        final String longest = blob("x".repeat(TreeRepository.LIMIT));
        final String tooLong = blob("x".repeat(TreeRepository.LIMIT + 1));
        final String small = blob("small\r\n");

        try (TreeRepository repository = TreeRepository.standing(dir.resolve("r"), git)) {
            assertThatThrownBy(() -> repository.text(tooLong))
                    .isInstanceOf(CardException.class)
                    .hasMessage("the file exceeds 1 MiB");
            assertThat(repository.text(small)).isEqualTo("small\r\n");
            assertThat(repository.text(longest)).hasSize(TreeRepository.LIMIT);
        }
    }

    // Harm: every read leaves a git behind, or on Windows a folder that cannot be deleted.
    @Test
    void theOpenGitIsGoneOnceTheRepositoryIsClosedAlsoAfterAFailure() throws Exception {
        made(null, "init", "-q", "--bare");
        final String a = blob("a");
        final List<Process> started = new ArrayList<>();
        final CommandRunner watched =
                new ProcessCommandRunner() {
                    @Override
                    protected Process start(final ProcessBuilder builder) throws IOException {
                        final Process process = super.start(builder);
                        started.add(process);
                        return process;
                    }
                };

        assertThatThrownBy(
                        () -> {
                            try (TreeRepository repository =
                                    TreeRepository.standing(dir.resolve("r"), watched)) {
                                assertThat(repository.text(a)).isEqualTo("a");
                                assertThat(repository.text(a)).isEqualTo("a");
                                assertThat(started).as("one git for both").hasSize(1);
                                assertThat(started.getFirst().isAlive()).as("kept open").isTrue();
                                throw new IllegalStateException("the walk failed");
                            }
                        })
                .hasMessage("the walk failed");

        assertThat(started).allMatch(process -> !process.isAlive());
    }
}
