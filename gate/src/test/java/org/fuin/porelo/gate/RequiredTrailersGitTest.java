package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RequiredTrailers}, against git's own reading of real commits: a task given work
 * must not get a commit past its gate that lacks a trailer the task was started with.
 */
class RequiredTrailersGitTest {

    private static final String VALUE = "acme-123";

    private static final String LINE = "Customer: " + VALUE;

    private static final java.util.Map<String, List<String>> WANTED =
            java.util.Map.of("Customer", List.of(VALUE));

    @TempDir Path dir;

    private Path mirror;

    private Path work;

    private String base;

    @BeforeEach
    void repositories() throws Exception {
        mirror = dir.resolve("mirror.git");
        work = dir.resolve("work");
        run(dir, "git", "init", "-q", "--bare", mirror.toString());
        run(dir, "git", "init", "-q", "-b", "main", work.toString());
        base = commit("base\n");
        run(work, "git", "push", "-q", mirror.toString(), "main:refs/heads/main");
    }

    @Test
    void aPushWhoseEveryCommitCarriesTheTrailerIsTaken() throws Exception {
        commit("first\n\n" + LINE + "\n");
        final String second = commit("second\n\nbody text\n\n" + LINE + "\nCustomer: other-9\n");

        assertThat(judge(base, second)).as("every commit carries the line").isNull();
        assertThat(judge(SignedArrivals.ZERO, second)).as("a first push alike").isNull();
    }

    @Test
    void aCommitWithoutTheExactTrailerIsRefusedByName() throws Exception {
        for (final String message :
                List.of(
                        "none\n",
                        "lower\n\ncustomer: " + VALUE + "\n",
                        "body\n\n" + LINE + "\n\nand more prose after it.\n",
                        "other\n\nCustomer: other-9\n",
                        "longer\n\n" + LINE + "4\n",
                        // To git one trailer whose value holds a carriage return, not two lines.
                        "carried\n\nOther: x\r" + LINE + "\n",
                        "subject " + LINE + "\n")) {
            final String good = commit("good\n\n" + LINE + "\n");
            final String bad = commit(message);
            final String after = commit("after\n\n" + LINE + "\n");

            assertThat(judge(base, after))
                    .as("refused for: %s", message)
                    .contains(bad)
                    .contains(LINE)
                    .doesNotContain(good)
                    .doesNotContain(after);
            run(work, "git", "reset", "-q", "--hard", base);
        }
    }

    @Test
    void whatABranchOrAnotherTasksLandedWorkHoldsIsNotJudgedAgain() throws Exception {
        final String onMain = commit("central moved\n");
        run(work, "git", "push", "-q", mirror.toString(), "main:refs/heads/main");
        final String landed = commit("landed elsewhere\n");
        run(
                work,
                "git",
                "push",
                "-q",
                mirror.toString(),
                "HEAD:" + GitGate.LANDED + "other-task/main");
        final String tagged = commit("released elsewhere\n");
        run(work, "git", "push", "-q", mirror.toString(), "HEAD:refs/tags/v1");
        final String own = commit("own\n\n" + LINE + "\n");

        assertThat(judge(base, own)).as("main's, the landed and the tagged commit pass").isNull();
        assertThat(tagged).isNotEmpty();
        assertThat(judge(base, onMain)).as("a ref put back onto main").isNull();
        assertThat(landed).isNotEmpty();
    }

    @Test
    void theBaseATaskStartedOnIsNotJudgedAgainOnceItsLandedRefIsGone() throws Exception {
        // Harm: a new task of the earlier one's name would have every push of this one refused.
        commit("landed elsewhere\n");
        run(work, "git", "push", "-q", mirror.toString(), "HEAD:" + GitGate.BASE + "fix");
        final String own = commit("own\n\n" + LINE + "\n");

        assertThat(judge(base, own)).as("its own commit alone is judged").isNull();
        final String bare = commit("without the line\n");
        assertThat(judge(base, bare)).as("and judged it is").contains(bare);
    }

    @Test
    void anythingButACommitIsRefused() throws Exception {
        final String own = commit("own\n\n" + LINE + "\n");
        run(
                work,
                "git",
                "-c",
                "user.name=Task",
                "-c",
                "user.email=task@example.org",
                "tag",
                "-a",
                "-m",
                "a tag",
                "t1",
                own);
        run(work, "git", "push", "-q", mirror.toString(), "refs/tags/t1:refs/porelo/incoming/fix");
        final String tag = output(work, "git", "rev-parse", "t1");
        final String tree = output(work, "git", "rev-parse", own + "^{tree}");

        assertThat(judge(base, tag)).as("an annotated tag").contains("not a commit");
        assertThat(judge(base, tree)).as("a tree").contains("not a commit");
        assertThat(judge(base, "1".repeat(40))).as("a missing object").contains("not a commit");
    }

    @Test
    void aWalkThatYieldsNothingForACommitNoRefHoldsIsRefused() throws Exception {
        final String own = commit("own\n\n" + LINE + "\n");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        final GitHttpServer.GitProcess real = GitSubprocess.withoutConfig();
        final GitHttpServer.GitProcess silentLog =
                new GitHttpServer.GitProcess() {
                    @Override
                    public void stream(
                            List<String> arguments, Path input, java.io.OutputStream output) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public byte[] run(List<String> arguments, byte[] input)
                            throws java.io.IOException {
                        return arguments.contains("log") ? new byte[0] : real.run(arguments, input);
                    }
                };

        assertThat(new RequiredTrailers(mirror, WANTED, silentLog).judge(base, own))
                .as("a failed walk does not pass")
                .contains(own);
    }

    @Test
    void aWalkThatFailsIsNotTakenForAnswered() throws Exception {
        final String own = commit("own\n\n" + LINE + "\n");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        final GitHttpServer.GitProcess real = GitSubprocess.withoutConfig();
        final GitHttpServer.GitProcess failingLog =
                new GitHttpServer.GitProcess() {
                    @Override
                    public byte[] run(List<String> arguments, byte[] input)
                            throws java.io.IOException {
                        return real.run(arguments, input);
                    }

                    @Override
                    public byte[] runOrFail(List<String> arguments, byte[] input)
                            throws java.io.IOException {
                        if (arguments.contains("log")) {
                            throw new java.io.IOException("git log exited 128");
                        }
                        return real.runOrFail(arguments, input);
                    }
                };

        assertThatThrownBy(() -> new RequiredTrailers(mirror, WANTED, failingLog).judge(base, own))
                .as("a walk that ended early answers nothing")
                .isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(
                        () ->
                                GitSubprocess.withoutConfig()
                                        .runOrFail(
                                                List.of(
                                                        "--git-dir",
                                                        mirror.toString(),
                                                        "log",
                                                        "--format=%H",
                                                        "1".repeat(40)),
                                                new byte[0]))
                .as("git's own exit code is read")
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void aTrailerThatWouldChangeWhatItSaysIsNotTakenWhenTheJudgeIsMade() {
        for (final String value :
                List.of("", " a", "a ", "a\nb", "a\u0000b", "a\u0085b", "a`b", "a".repeat(201))) {
            assertThatThrownBy(
                            () ->
                                    new RequiredTrailers(
                                            mirror,
                                            java.util.Map.of("Customer", List.of(value)),
                                            new GitSubprocess()))
                    .as("value %s", value)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (final String key : List.of("", "-Customer", "Cust omer", "a".repeat(65))) {
            assertThatThrownBy(
                            () ->
                                    new RequiredTrailers(
                                            mirror,
                                            java.util.Map.of(key, List.of("x")),
                                            new GitSubprocess()))
                    .as("key %s", key)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void severalTrailersAreEachRequiredAndSeveralValuesOfOneKeyAcceptAnyOne() throws Exception {
        final RequiredTrailers both =
                new RequiredTrailers(
                        mirror,
                        java.util.Map.of(
                                "Customer",
                                List.of("acme-1", "acme-2"),
                                "Ledger",
                                List.of("books")),
                        GitSubprocess.withoutConfig());
        final String ok = commit("ok\n\nCustomer: acme-2\nLedger: books\n");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        assertThat(both.judge(base, ok)).as("one of the values and the other key").isNull();

        final String noLedger = commit("no ledger\n\nCustomer: acme-1\n");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        assertThat(both.judge(base, noLedger))
                .as("a key with no line is refused by name")
                .contains(noLedger)
                .contains("Ledger");

        final String wrongValue = commit("wrong\n\nCustomer: acme-3\nLedger: books\n");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        assertThat(both.judge(base, wrongValue))
                .as("a value of none of the accepted ones is refused")
                .contains("Customer")
                .contains("acme-1")
                .contains("acme-2");
    }

    private String judge(final String old, final String commit) throws Exception {
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        return new RequiredTrailers(mirror, WANTED, GitSubprocess.withoutConfig())
                .judge(old, commit);
    }

    private String commit(final String message) throws Exception {
        final Path file = work.resolve("file.txt");
        Files.writeString(
                file,
                (Files.exists(file) ? Files.readString(file) : "") + message.lines().findFirst());
        run(work, "git", "add", "file.txt");
        run(
                work,
                "git",
                "-c",
                "user.name=Task",
                "-c",
                "user.email=task@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "-q",
                "--cleanup=verbatim",
                "-m",
                message);
        return output(work, "git", "rev-parse", "HEAD");
    }

    private static void run(final Path in, final String... command) throws Exception {
        final Process process =
                new ProcessBuilder(command)
                        .directory(in.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }

    private static String output(final Path in, final String... command) throws Exception {
        final Process process = new ProcessBuilder(command).directory(in.toFile()).start();
        final String out = new String(process.getInputStream().readAllBytes()).strip();
        assertThat(process.waitFor()).isZero();
        return out;
    }
}
