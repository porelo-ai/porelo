package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Terminal decisions with scripted git output over two real commits; no signing key is used. */
class GateTerminalSafetyTest {

    private static final String SUBJECT = "hidden\u001b[8m\r\b\u007f\u009b";
    private static final String PATH = "hidden\u001b[8m\r\b\u007f\u009b.txt";
    @TempDir Path dir;
    private String commit = "";
    private String base = "";
    private final FakeCommandRunner runner = new FakeCommandRunner();
    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();
    private PoreloContext context;

    @BeforeEach
    void aGateWithOneWaitingCommit() throws Exception {
        final XdgPaths xdg = XdgPaths.of(variable -> null, dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .reading(new StandardInput(java.io.InputStream.nullInputStream(), true));
        new DefaultProject(context)
                .add(
                        dir.resolve("checkout").toString(),
                        "app",
                        dir.resolve("checkout").toString(),
                        "");
        final var project = GateSupport.byName(context, "default");
        final var gate = GateSupport.gate(context, project, project.repository("app"), null, null);
        Files.createDirectories(gate.mirror());
        git("init", "-q", "--bare", gate.mirror().toString());
        final String tree = git("--git-dir", gate.mirror().toString(), "mktree");
        base = made(gate.mirror(), tree, "the base");
        commit = made(gate.mirror(), tree, "the work");
        runner.answering("--show-toplevel", dir.resolve("checkout") + "\n")
                .answering(
                        "--sort=committerdate",
                        "refs/porelo/incoming/writer\t"
                                + commit
                                + "\t1700000000\tcommit\t"
                                + SUBJECT
                                + "\n")
                .answering("for-each-ref", "refs/porelo/incoming/writer\n")
                .answering("--format=%H%n%s", commit + "\n" + SUBJECT + "\n")
                .answering("--format=%H %s", commit + " " + SUBJECT + "\n")
                .answering("--numstat", "1\t0\t" + PATH + "\0")
                .answering(
                        "--raw",
                        ":000000 100644 " + "0".repeat(40) + " " + commit + " A\0" + PATH + "\0")
                .answering(
                        "--patch", "diff --git a/file.txt b/file.txt\n" + "+captured\n".repeat(130))
                .answering("--end-of-options HEAD^{commit}", base + "\n")
                .answering("--end-of-options " + base + "^{commit}", base + "\n")
                .answering("merge-base", base + "\n")
                .answering("symbolic-ref", "refs/heads/main\n")
                .failing("rev-parse --verify --quiet refs/heads/porelo/writer", 1, "");
    }

    /** Makes a commit: how much a review lists is counted by git itself. */
    private static String made(final Path mirror, final String tree, final String message) {
        return git(
                "--git-dir",
                mirror.toString(),
                "-c",
                "user.name=T",
                "-c",
                "user.email=t@example.com",
                "commit-tree",
                "--no-gpg-sign",
                "-m",
                message,
                tree);
    }

    private static String git(final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return new ProcessCommandRunner()
                .runOrFail(
                        Command.of(all)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1"))
                                .withInput(""))
                .standardOutput()
                .strip();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void evenAnInteractiveYesCannotApproveWithoutNamingTheReviewedCommit(boolean signed) {
        final List<String> questions = new ArrayList<>();
        final GateApproveCommand command = new GateApproveCommand();
        command.setContext(context);
        command.asker =
                question -> {
                    questions.add(question);
                    return "yes";
                };
        final var cli = new picocli.CommandLine(command);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));
        final List<String> arguments = new ArrayList<>(List.of("-p", "default", "-r", "app"));
        if (signed) arguments.add("--signed");
        arguments.add("writer");

        final int code = cli.execute(arguments.toArray(String[]::new));

        assertThat(questions).as("a yes cannot replace reviewing a patch").isEmpty();
        assertThat(code).as(err.toString()).isEqualTo(70);
        assertThat(err.toString())
                .contains(
                        commit,
                        "hidden\\x1b[8m\\x0d\\x08\\x7f\\x9b",
                        "porelo gate approve --project default --repository app --commit "
                                + commit);
        if (signed) assertThat(err.toString()).contains("--signed");
        assertThat(runner.lines())
                .noneMatch(line -> line.contains(" push ") || line.contains(" fetch "));
        assertThat(out.toString() + err).doesNotContain("\u001b", "\r", "\b", "\u007f", "\u009b");
    }

    @Test
    void rankingAndLogEscapeFileNamesAndSubjects() {
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("gate", "review", "-p", "default", "-r", "app", "writer"))
                .as(err.toString())
                .isZero();

        assertThat(out.toString())
                .contains(
                        "hidden\\x1b[8m\\x0d\\x08\\x7f\\x9b.txt",
                        // The log keeps its line breaks, a carriage return among them.
                        commit + " hidden\\x1b[8m\n\\x08\\x7f\\x9b")
                .doesNotContain("\u001b", "\r", "\b", "\u007f", "\u009b");
    }

    @Test
    void aCutCheckoutReviewNamesItsCapturedCommitBaseProjectAndTask() {
        final int code =
                new CheckoutApproval(
                                context,
                                new PrintWriter(out),
                                new PrintWriter(err),
                                new org.fuin.porelo.contracts.http.Caller.Owner("person"))
                        .run(dir.resolve("checkout"), "writer", null, false, question -> "n");

        assertThat(code).as(err.toString()).isEqualTo(CheckoutApproval.NOT_MOVED);
        assertThat(out.toString())
                .contains(
                        "more lines;",
                        "porelo gate review",
                        "--project default",
                        "--repository app",
                        "--commit " + commit,
                        "--against " + base,
                        "-- writer");
    }

    @Test
    void aCapturedReviewStillShowsItsPatchButRefusesApprovalAfterAnotherPush() {
        final String moved = "c".repeat(40);
        runner.answering("--format=%H%n%s", moved + "\nunseen\n");
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));

        final int code =
                cli.execute(
                        "gate",
                        "review",
                        "-p",
                        "default",
                        "-r",
                        "app",
                        "--commit",
                        commit,
                        "--against",
                        base,
                        "writer");

        assertThat(code)
                .as("the captured patch cannot authorize a newer waiting commit")
                .isEqualTo(70);
        assertThat(out.toString())
                .contains("+captured", "reviewed  " + commit, "none for this commit", moved)
                .doesNotContain("porelo gate approve", "+unseen");
        assertThat(
                        runner.invocations().stream()
                                .filter(command -> command.arguments().contains("--patch")))
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments())
                                        .as("the patch is the captured range, not the new tip")
                                        .contains(base + "..." + commit));
    }

    @Test
    void aCheckoutApprovalQuestionEscapesTheTaskAndItsBranch() {
        final String name = "writer\u001b[8m\b\u009b";
        runner.answering(
                "--sort=committerdate",
                "refs/porelo/incoming/"
                        + name
                        + "\t"
                        + commit
                        + "\t1700000000\tcommit\treviewed\n");
        runner.answering("rev-parse --verify refs/porelo/incoming/", commit + "\n");
        final List<String> questions = new ArrayList<>();

        final int code =
                new CheckoutApproval(
                                context,
                                new PrintWriter(out),
                                new PrintWriter(err),
                                new org.fuin.porelo.contracts.http.Caller.Owner("person"))
                        .run(
                                dir.resolve("checkout"),
                                name,
                                null,
                                false,
                                question -> {
                                    questions.add(question);
                                    return "n";
                                });

        assertThat(code).as(err.toString()).isEqualTo(CheckoutApproval.NOT_MOVED);
        assertThat(questions)
                .singleElement()
                .asString()
                .contains("porelo/writer\\x1b[8m\\x08\\x9b")
                .doesNotContain("\u001b", "\b", "\u009b");
    }
}
