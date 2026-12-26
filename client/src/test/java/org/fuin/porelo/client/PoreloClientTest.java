package org.fuin.porelo.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** The program's own answers. */
class PoreloClientTest {

    @TempDir Path directory;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private int run(final String... arguments) {
        return run(ClientContextTest.context(directory, VaultPrompt.NOBODY), arguments);
    }

    private int run(final ClientContext context, final String... arguments) {
        final CommandLine line = PoreloClient.commandLine(context);
        line.setOut(new PrintWriter(out, true)).setErr(new PrintWriter(err, true));
        return line.execute(arguments);
    }

    @Test
    void theVersionIsTheBuildsOwn() {
        assertThat(run("--version")).isZero();
        assertThat(out.toString()).matches("porelo-client [0-9]+\\.[0-9]+\\.[0-9]+\\S*\\R");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void aCallWithoutACommandFailsAndSaysHowItIsUsed() {
        assertThat(run()).isEqualTo(2);
        assertThat(err.toString()).startsWith("Usage: porelo-client");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    void anAccountWithoutAnOrganizationIsAnsweredAsPoreloAnswersIt() {
        assertThat(run("org", "--json")).isEqualTo(78);
    }

    @Test
    void anAccountWithoutACardIsAnsweredAsPoreloAnswersIt() {
        assertThat(run("identity", "show", "--json")).isEqualTo(65);
    }

    // Harm: a person without a vault is not told how to get their card.
    @Test
    void anAccountWithoutAVaultIsSentToTheBrowserForItsCard() {
        assertThat(run("identity", "propose", "--forge", "https://127.0.0.1:1", "--json"))
                .isEqualTo(77);
        assertThat(out.toString()).contains("\"reason\":\"forge-token-needed\"");
        assertThat(err.toString()).contains("in the browser");
    }

    // Harm: on Windows a checkout is proposed under its whole path, as C:-work-shop.
    @Test
    void aFolderWithoutAnAddressIsProposedUnderItsOwnNameOnEverySystem() throws Exception {
        final Path checkout = Files.createDirectories(directory.resolve("work").resolve("Shop"));

        final ClientContext noRepository =
                ClientContextTest.context(
                        directory,
                        VaultPrompt.NOBODY,
                        command ->
                                new CommandResult(
                                        command, 128, "", "fatal: not a git repository", false));

        assertThat(
                        run(
                                noRepository,
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "demo",
                                "--json"))
                .isZero();

        assertThat(out.toString()).contains("\"entry\":\"repositories:\\n  shop:");
    }
}
