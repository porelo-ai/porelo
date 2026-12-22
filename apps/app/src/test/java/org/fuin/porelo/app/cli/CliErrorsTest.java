package org.fuin.porelo.app.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.testsupport.NoAccount;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/**
 * Tests for what somebody sees when they type a command wrongly.
 *
 * <p>The case that prompted this: {@code porelo unlock} answered "Unmatched argument at index 0:
 * 'unlock'" and then suggested {@code porelo doctor}. The wording described the parser's position
 * in an array, and the advice pointed at an unrelated command - because the built-in suggestion
 * only compares against the names at one level, and {@code unlock} lives one level down.
 */
class CliErrorsTest {

    @Test
    void deployKeyIsAnUnknownCommand() {
        // Making more write-capable keys leaves access the forge no longer expects.
        final StringWriter err = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(NoAccount.context());
        command.setErr(new PrintWriter(err, true));
        command.setOut(new PrintWriter(new StringWriter(), true));

        assertThat(command.execute("credentials", "deploy-key"))
                .as("an unknown command exits with picocli's usage code")
                .isEqualTo(2);
        assertThat(err.toString())
                .as("deploy-key must be refused before any key can be made")
                .contains("'porelo credentials' has no command called 'deploy-key'");
    }

    private String run(String... args) {
        final StringWriter err = new StringWriter();
        final CommandLine cmd =
                new CommandLine(new PoreloCli(), new PoreloFactory(NoAccount.context()));
        cmd.setErr(new PrintWriter(err, true));
        cmd.setOut(new PrintWriter(new StringWriter(), true));
        cmd.setParameterExceptionHandler(CliErrors.handler());
        cmd.execute(args);
        return err.toString();
    }

    @Test
    void aCommandThatLivesOneLevelDownIsFoundRatherThanGuessedAt() {

        // Not a misspelling of anything. Telling somebody where it actually is turns the message
        // into the one thing they can act on.
        assertThat(run("unlock"))
                .contains("has no command called 'unlock'")
                .contains("it is 'porelo vault unlock'");
    }

    @Test
    void aRealTypoIsAnsweredWithTheNearestCommandAnywhereInTheTree() {

        // Searched across the whole tree, which is what the built-in suggestion cannot do: 'improt'
        // is nowhere near any top-level name, and is one edit from 'vault import'.
        assertThat(run("improt")).contains("did you mean 'porelo vault import'?");
        assertThat(run("doktor")).contains("did you mean 'porelo doctor'?");
    }

    @Test
    void aTypoInsideASubcommandIsFoundToo() {

        assertThat(run("vault", "unlok")).contains("did you mean 'porelo vault unlock'?");
    }

    @Test
    void somethingNothingResemblesFallsBackToWhatIsAvailable() {

        // A confident wrong suggestion is worse than none, so nothing close enough means the
        // commands are listed instead.
        final String said = run("zzzzzz");
        assertThat(said).contains("has no command called 'zzzzzz'").contains("try one of:");
        assertThat(said).doesNotContain("did you mean");
    }

    @Test
    void aVeryShortWordIsNotGuessedAt() {

        // At one or two characters almost everything is within two edits of almost everything, and
        // the suggestion would be noise dressed as help. 'ga' is two edits from 'gate', which is
        // exactly the false confidence the length guard exists to refuse - a shorter example would
        // pass whether the guard were there or not.
        assertThat(run("ga")).doesNotContain("did you mean");
    }

    @Test
    void aNameFromElsewhereIsFoundEvenWhenYouAreAlreadyInsideASubcommand() {

        // The search has to start at the top rather than where somebody is standing. Typing 'porelo
        // vault doctor' is a real mistake, and 'doctor' exists - one level up. Searching only the
        // current command finds nothing and falls back to listing.
        assertThat(run("vault", "doctor"))
                .contains("'porelo vault' has no command called 'doctor'")
                .contains("it is 'porelo doctor'");
    }

    @Test
    void anUnknownOptionSaysItIsAnOptionAndNotACommand() {

        assertThat(run("doctor", "--wat"))
                .contains("'--wat' is not an option of 'porelo doctor'")
                .doesNotContain("did you mean");
    }

    @Test
    void everyMessageEndsWithSomethingToRun() {

        // The rule the rest of this product keeps: nothing reports a failure without naming the
        // next action.
        assertThat(run("unlock")).contains("--help");
        assertThat(run("zzzzzz")).contains("--help");
        assertThat(run("doctor", "--wat")).contains("porelo doctor --help");
    }

    @Test
    void nothingSaysUnmatchedArgumentAtIndex() {

        // The phrasing this replaced. It described where the parser was, which is a fact about the
        // parser rather than about what somebody typed.
        assertThat(run("unlock")).doesNotContain("Unmatched argument").doesNotContain("index 0");
    }

    /** Paths rooted in a temporary directory, so a test never writes into the real state. */
    private PoreloPaths pathsIn(java.nio.file.Path dir) {
        return new PoreloPaths(
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir),
                dir.resolve("bin"));
    }

    @Test
    void turnsAnUnhandledFailureIntoOneLine(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // Reported: 'task resume' answered sixteen frames of picocli. The frames say where in this
        // code it happened, which is of no use to the person being told, and they bury the one line
        // that was.
        final StringWriter err = new StringWriter();
        final CommandLine command = new CommandLine(new PoreloCli());
        command.setErr(new PrintWriter(err));

        final int code =
                CliErrors.failures(pathsIn(dir))
                        .handleExecutionException(
                                new IllegalStateException("Something went wrong in there"),
                                command,
                                null);

        assertThat(code).isEqualTo(70);
        assertThat(err.toString())
                .contains("porelo: something went wrong in there")
                .as("the terminal gets the sentence, not the frames")
                .doesNotContain("at org.fuin");

        // Kept rather than offered behind a flag: the failure nobody can reproduce is exactly the
        // one worth having a trace for.
        final java.nio.file.Path log = pathsIn(dir).failureLog();
        assertThat(log).exists();
        assertThat(java.nio.file.Files.readString(log))
                .contains("IllegalStateException")
                .contains("at org.fuin.porelo.app.cli.CliErrorsTest");
        assertThat(err.toString()).contains(log.toString());
    }

    @Test
    void namesTheFailureWhenItCarriesNoMessage(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // Some exceptions carry only a type. Naming it beats an empty line that says something went
        // wrong without saying anything.
        final StringWriter err = new StringWriter();
        final CommandLine command = new CommandLine(new PoreloCli());
        command.setErr(new PrintWriter(err));

        CliErrors.failures(pathsIn(dir))
                .handleExecutionException(new java.util.NoSuchElementException(), command, null);

        assertThat(err.toString()).contains("porelo: NoSuchElementException");
    }

    @Test
    void keepsArgumentsOutOfTheLog(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {

        // An argument can carry a credential - '--upstream https://user:token@host' is the obvious
        // one - and a log is exactly where that must not end up. The command's name says which
        // command failed, which is what a trace beside it needs.
        final CommandLine command = PoreloCli.commandLine(NoAccount.context());
        command.setErr(new PrintWriter(new StringWriter()));
        final CommandLine.ParseResult parsed =
                command.parseArgs(
                        "gate",
                        "pending",
                        "--project",
                        "uc",
                        "--upstream",
                        "https://u:s3cret@example.com");

        CliErrors.failures(pathsIn(dir))
                .handleExecutionException(new IllegalStateException("it broke"), command, parsed);

        final String written = java.nio.file.Files.readString(pathsIn(dir).failureLog());
        assertThat(written).contains("gate pending").doesNotContain("s3cret");
    }

    @Test
    void keepsTheLogToItsOwner(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {

        // A message can quote anything the command was working with.
        final CommandLine command = new CommandLine(new PoreloCli());
        command.setErr(new PrintWriter(new StringWriter()));
        CliErrors.failures(pathsIn(dir))
                .handleExecutionException(new IllegalStateException("it broke"), command, null);

        assertThat(java.nio.file.Files.getPosixFilePermissions(pathsIn(dir).failureLog()))
                .containsExactlyInAnyOrder(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
    }

    private Map<?, ?> refusal(final int exit, final String... args) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(NoAccount.context());
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(err));

        assertThat(command.execute(args)).isEqualTo(exit);

        assertThat(out.toString().strip().lines()).as("one line on standard output").hasSize(1);
        final Map<?, ?> answer =
                (Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(out.toString());
        assertThat(answer.get("reason")).isEqualTo("usage");
        assertThat(err.toString())
                .as("its words there as well")
                .contains((String) answer.get("words"));
        return answer;
    }

    @Test
    void a_missing_argument_with_json_is_the_contracts_refusal() {
        assertThat((String) refusal(64, "project", "show", "--json").get("words")).isNotBlank();
    }

    @Test
    void an_unknown_option_with_json_is_the_contracts_refusal() {
        assertThat((String) refusal(64, "project", "list", "--json", "--bogus").get("words"))
                .contains("--bogus");
    }

    @Test
    void without_json_nothing_goes_to_standard_output() {
        final StringWriter out = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(NoAccount.context());
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(new StringWriter()));

        assertThat(command.execute("project", "list", "--bogus")).isEqualTo(64);

        assertThat(out.toString()).isEmpty();
    }
}
