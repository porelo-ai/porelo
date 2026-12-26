package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * {@code porelo limits --line} prints what porelod's Limits answers, read from the same file the
 * same way, and refuses to print anything when that file does not read. Harm guarded: a service
 * service started at boot with no limits or with the wrong ones, or with the defaults standing in
 * for a setting that is broken.
 */
class LimitsCommandTest {

    @TempDir Path dir;

    private PoreloContext account() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .readingAccount();
    }

    private Path settings() throws IOException {
        final Path config = dir.resolve("config").resolve("porelo");
        Files.createDirectories(config);
        return config.resolve(AccountConfig.FILE);
    }

    private record Run(int code, String out, String err) {}

    private Run run(final PoreloContext context, final String... arguments) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out, true));
        cli.setErr(new PrintWriter(err, true));
        final int code = cli.execute(arguments);
        return new Run(code, out.toString(), err.toString());
    }

    @Test
    void printsTheLineTheDaemonAnswersForTheSameSettings() throws IOException {
        Files.writeString(
                settings(), "limits:\n  services: 2.5\n  polling: 3\n", StandardCharsets.UTF_8);

        final Run run = run(account(), "limits", "--line");

        assertThat(run.code()).isZero();
        assertThat(run.out())
                .isEqualTo(
                        "services=2.5,machines=1.0,polling=3.0,retries=1.0"
                                + System.lineSeparator())
                .isEqualTo(account().limits().line() + System.lineSeparator());
        assertThat(run.err()).isEmpty();
    }

    @Test
    void printsTheDefaultsWhenTheAccountHasNoSettings() {
        final Run run = run(account(), "limits", "--line");

        assertThat(run.code()).isZero();
        assertThat(run.out().strip())
                .isEqualTo("services=1.0,machines=1.0,polling=1.0,retries=1.0");
    }

    @Test
    void aBadSettingPrintsNoLineAndExits78NamingIt() throws IOException {
        Files.writeString(settings(), "limits:\n  services: 1000\n", StandardCharsets.UTF_8);

        final Run run = run(account(), "limits", "--line");

        assertThat(run.code()).isEqualTo(78);
        assertThat(run.out()).isEmpty();
        assertThat(run.err()).startsWith("porelo limits: ").contains("services");
    }

    @Test
    void aSettingsFileThatCannotBeReadPrintsNoLineAndExits74() throws IOException {
        // A directory where the file belongs: there, and unreadable as a file.
        Files.createDirectories(settings());

        final Run run = run(account(), "limits", "--line");

        assertThat(run.code()).isEqualTo(74);
        assertThat(run.out()).isEmpty();
        assertThat(run.err())
                .startsWith("porelo limits: Cannot read ")
                .as("names why, not the path a second time")
                .doesNotEndWith(AccountConfig.FILE + System.lineSeparator());
    }

    @Test
    void underALeadingLimitsLineItPrintsTheLineGivenNotTheAccounts() throws IOException {
        Files.writeString(settings(), "limits:\n  services: 2.5\n", StandardCharsets.UTF_8);
        final PoreloCli.Started started =
                PoreloCli.started(
                        new String[] {"--limits", "machines=4", "limits", "--line"}, account());

        final Run run = run(started.context(), started.arguments());

        assertThat(run.code()).isZero();
        assertThat(run.out().strip())
                .isEqualTo("services=1.0,machines=4.0,polling=1.0,retries=1.0");
    }

    @Test
    void withoutLineItIsWrongUseExit64() {
        final Run run = run(account(), "limits");

        assertThat(run.code()).isEqualTo(64);
        assertThat(run.out()).isEmpty();
    }
}
