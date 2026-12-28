package org.fuin.porelo.gate.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.gate.SmallGit;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards what the owner account is shown of a held comment's file, over real repositories: the
 * exact bytes of both sides, never what a link leads to, and never a missing commit as a missing
 * file.
 */
class HeldFilesTest {

    private static final byte[] LATIN = {'c', 'a', 'f', (byte) 0xe9, 0, '\r', '\n'};

    @TempDir Path mirror;

    private final HeldFiles files = new HeldFiles(LimitFactors.DEFAULT);

    @BeforeEach
    void create() throws Exception {
        git(new byte[0], "init", "-q", "--bare");
    }

    @Test
    void bothSidesAreReadByteForByteEachAtItsOwnCommit() throws Exception {
        final String base = commit(file("dir", tree(file("a.txt", blob(LATIN)))));
        final String head = commit(file("dir", tree(file("a.txt", blob(text("after\n"))))));

        final HeldFile read = files.read(mirror, head, new Compared(base), "dir/a.txt");

        assertThat(read.commit()).isEqualTo(head);
        assertThat(read.base()).isEqualTo(base);
        assertBytes(read.before(), LATIN);
        assertBytes(read.after(), text("after\n"));
    }

    @Test
    void aSideWithoutTheFileIsAbsentAndAnEmptyFileIsNot() throws Exception {
        final String without = commit(file("other", blob(text("x"))));
        final String empty = commit(file("a.txt", blob(new byte[0])));

        final HeldFile added = files.read(mirror, empty, new Compared(without), "a.txt");
        final HeldFile removed = files.read(mirror, without, new Compared(empty), "a.txt");

        assertThat(added.before()).as("the base of an added file").isNull();
        assertBytes(added.after(), new byte[0]);
        assertBytes(removed.before(), new byte[0]);
        assertThat(removed.after()).as("the commit of a removed file").isNull();
    }

    @Test
    void aPushWithoutABaseHasNoOldSide() throws Exception {
        final String head = commit(file("a.txt", blob(text("x"))));

        final HeldFile read = files.read(mirror, head, new Compared(null), "a.txt");

        assertThat(read.base()).isNull();
        assertThat(read.before()).isNull();
        assertBytes(read.after(), text("x"));
    }

    @Test
    void oneMebibyteIsGivenAndOneByteMoreIsWithheldForItsSideAlone() throws Exception {
        final byte[] most = new byte[1024 * 1024];
        Arrays.fill(most, (byte) 'x');
        final String base = commit(file("a.txt", blob(most)));
        final String head = commit(file("a.txt", blob(Arrays.copyOf(most, most.length + 1))));

        final HeldFile read = files.read(mirror, head, new Compared(base), "a.txt");

        assertBytes(read.before(), most);
        assertThat(read.after()).isEqualTo(HeldFile.Withheld.TOO_LARGE);
    }

    // Harm: a task's link shows the owner another file as the one commented on.
    @Test
    void whatIsNoRegularFileIsWithheldAndALinkNeverFollowed() throws Exception {
        final String target = blob(text("target\n"));
        final String inner = tree(file("a.txt", target));
        final String head =
                commit(
                        file("dir", inner)
                                + "120000 blob "
                                + blob(text("dir/a.txt"))
                                + "\tlink\n"
                                + "120000 blob "
                                + blob(text("dir"))
                                + "\tlinked\n"
                                + "160000 commit "
                                + "1".repeat(40)
                                + "\tmodule\n");
        final String base = commit(file("other", target));

        for (final String path : List.of("link", "linked/a.txt", "module", "dir")) {
            final HeldFile read = files.read(mirror, head, new Compared(base), path);

            assertThat(read.after()).as(path).isEqualTo(HeldFile.Withheld.NOT_A_REGULAR_FILE);
            assertThat(read.before()).as("the other side of " + path).isNull();
        }
    }

    // Harm: a crafted tree shows the owner one of two files of the same name.
    @Test
    void aNameACraftedTreeHoldsTwiceIsWithheld() throws Exception {
        final byte[] one = entry("a.txt", blob(text("one")));
        final byte[] two = entry("a.txt", blob(text("two")));
        final byte[] both = Arrays.copyOf(one, one.length + two.length);
        System.arraycopy(two, 0, both, one.length, two.length);
        final String tree =
                git(both, "hash-object", "-t", "tree", "-w", "--stdin", "--literally").strip();

        final HeldFile read = files.read(mirror, commitOf(tree), new Compared(null), "a.txt");

        assertThat(read.after()).isEqualTo(HeldFile.Withheld.NOT_A_REGULAR_FILE);
    }

    // Harm: a commit no longer kept reads as a file added or removed, or hides the other side.
    @Test
    void aCommitThatIsGoneOrNotKnownIsSaidForItsSideAlone() throws Exception {
        final String here = commit(file("a.txt", blob(text("x"))));
        final String gone = "c".repeat(40);

        final HeldFile withoutCommit = files.read(mirror, gone, new Compared(here), "a.txt");
        final HeldFile withoutBase = files.read(mirror, here, new Compared(gone), "a.txt");
        final HeldFile unknown = files.read(mirror, here, null, "a.txt");

        assertThat(withoutCommit.after()).isEqualTo(HeldFile.Withheld.COMMIT_GONE);
        assertBytes(withoutCommit.before(), text("x"));
        assertThat(withoutBase.before()).isEqualTo(HeldFile.Withheld.COMMIT_GONE);
        assertThat(withoutBase.base()).as("a base that is gone is still named").isEqualTo(gone);
        assertBytes(withoutBase.after(), text("x"));
        assertThat(unknown.before()).isEqualTo(HeldFile.Withheld.COMMIT_GONE);
        assertThat(unknown.base()).as("a base not known").isNull();
        assertBytes(unknown.after(), text("x"));
    }

    // Harm: a forge names a tree as an outdated thread's commit, and its file is shown as one's.
    @Test
    void anIdOfATreeIsNoCommit() throws Exception {
        final String tree = tree(file("a.txt", blob(text("x"))));

        final HeldFile read = files.read(mirror, tree, new Compared(tree), "a.txt");

        assertThat(read.after()).isEqualTo(HeldFile.Withheld.COMMIT_GONE);
        assertThat(read.before()).isEqualTo(HeldFile.Withheld.COMMIT_GONE);
    }

    @Test
    void whatGitCannotReadWithinItsMemoryIsWithheldAsTooLarge() throws Exception {
        final String blob = blob(text("1\n"));
        final StringBuilder wide = new StringBuilder();
        for (int index = 0; index < 200_000; index++) {
            wide.append(file(String.format("name-%045d", index), blob));
        }
        final String head = commit(file("dir", tree(wide.toString())));
        final HeldFiles small =
                new HeldFiles(() -> SmallGit.within(6L * 1024 * 1024), StandardCharsets.UTF_8);

        final HeldFile read =
                small.read(mirror, head, new Compared(null), "dir/name-" + "0".repeat(45));

        assertThat(read.after()).isEqualTo(HeldFile.Withheld.TOO_LARGE);
    }

    private static void assertBytes(
            final HeldFile.@Nullable Content content, final byte[] expected) {
        assertThat(content)
                .isInstanceOfSatisfying(
                        HeldFile.Whole.class,
                        whole -> assertThat(whole.bytes()).isEqualTo(expected));
    }

    private static byte[] text(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** One line of a tree: a directory when the object is a tree, else a regular file. */
    private String file(final String name, final String object) {
        final String type = types.getOrDefault(object, "blob");
        return (type.equals("tree") ? "040000 tree " : "100644 blob ")
                + object
                + "\t"
                + name
                + "\n";
    }

    private final Map<String, String> types = new java.util.HashMap<>();

    private String tree(final String lines) throws Exception {
        final String tree = git(text(lines), "mktree", "--missing").strip();
        types.put(tree, "tree");
        return tree;
    }

    private String commit(final String lines) throws Exception {
        return commitOf(tree(lines));
    }

    private String commitOf(final String tree) throws Exception {
        return git(new byte[0], "commit-tree", tree, "-m", "made").strip();
    }

    private String blob(final byte[] content) throws Exception {
        return git(content, "hash-object", "-w", "--stdin").strip();
    }

    private static byte[] entry(final String name, final String object) {
        final byte[] head = text("100644 " + name + "\0");
        final byte[] id = HexFormat.of().parseHex(object);
        final byte[] entry = Arrays.copyOf(head, head.length + id.length);
        System.arraycopy(id, 0, entry, head.length, id.length);
        return entry;
    }

    private String git(final byte[] input, final String... arguments)
            throws IOException, InterruptedException {
        final List<String> command = new ArrayList<>(List.of("git", "-C", mirror.toString()));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment()
                .putAll(
                        Map.of(
                                "GIT_AUTHOR_NAME", "Test",
                                "GIT_AUTHOR_EMAIL", "test@example.com",
                                "GIT_COMMITTER_NAME", "Test",
                                "GIT_COMMITTER_EMAIL", "test@example.com",
                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                "GIT_CONFIG_NOSYSTEM", "1"));
        final Process process = builder.start();
        try (OutputStream in = process.getOutputStream()) {
            in.write(input);
        }
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(1, TimeUnit.MINUTES)).as("git ended").isTrue();
        assertThat(process.exitValue()).as("git %s", List.of(arguments)).isZero();
        return output;
    }
}
