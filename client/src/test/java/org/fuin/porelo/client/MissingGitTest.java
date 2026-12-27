package org.fuin.porelo.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Harm guarded: a person whose computer has no Git is told that their organization cannot be
 * reached, and looks for a fault in the network.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "the programs are linked by their Linux names")
class MissingGitTest {

    /** Nothing listens there, so whatever asks the forge says that it is out of reach. */
    private static final String ORGANIZATION = "https://127.0.0.1:1/acme/organization.git";

    @TempDir private Path directory;

    @ParameterizedTest
    @CsvSource({
        "ssh ssh-keygen, Git is not installed on this computer",
        "ssh git, ssh-keygen is not installed on this computer"
    })
    void aSetUpNamesTheMissingProgramBeforeItTriesTheForge(final String there, final String words)
            throws Exception {
        final String said = setUp(69, there.split(" "));

        assertThat(said).contains("\"reason\":\"git-missing\"", words, "Install ");
        assertThat(directory.resolve("home/.config/porelo/organization.yml")).doesNotExist();
    }

    /** The adapter the settings name is not installed, which is only said where Git is there. */
    @ParameterizedTest
    @CsvSource({"ssh ssh-keygen, git-missing", "ssh ssh-keygen git, cannot-say"})
    void aMissingGitIsNamedBeforeTheForgesAdapterIsLookedFor(
            final String there, final String reason) throws Exception {
        settings(ORGANIZATION, "absent");

        assertThat(setUp(69, there.split(" "))).contains("\"reason\":\"" + reason + "\"");
    }

    @Test
    void aMissingGitIsNamedWhereAnotherOrganizationIsHere() throws Exception {
        settings("https://127.0.0.1:1/other/organization.git", "absent");

        assertThat(setUp(69, "ssh", "ssh-keygen")).contains("\"reason\":\"git-missing\"");
    }

    @Test
    void anotherOrganizationHereIsNamedWhereGitIs() throws Exception {
        settings("https://127.0.0.1:1/other/organization.git", "absent");

        assertThat(setUp(65, "ssh", "ssh-keygen", "git")).contains("\"reason\":\"exists\"");
    }

    private void settings(final String repository, final String adapter) throws Exception {
        final Path config = Files.createDirectories(directory.resolve("home/.config/porelo"));
        Files.writeString(
                config.resolve("organization.yml"),
                "adapter: git\nsettings:\n  repository: "
                        + repository
                        + "\n  forge_adapter: "
                        + adapter
                        + "\n");
    }

    @Test
    void aSetUpWithBothProgramsAsksTheForge() throws Exception {
        assertThat(setUp(69, "ssh", "ssh-keygen", "git")).doesNotContain("git-missing");
    }

    /** Runs the program as a person does, with only these programs on its path. */
    private String setUp(final int code, final String... programs) throws Exception {
        final Path path = Files.createDirectory(directory.resolve("path"));
        for (final String program : programs) {
            Files.createSymbolicLink(path.resolve(program), installed(program));
        }
        final Path out = directory.resolve("out");
        final Path err = directory.resolve("err");
        final ProcessBuilder builder =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        System.getProperty("java.class.path"),
                        PoreloClient.class.getName(),
                        "setup",
                        "--organization",
                        ORGANIZATION,
                        "--json");
        builder.environment().clear();
        builder.environment().put("PATH", path.toString());
        builder.environment()
                .put("HOME", Files.createDirectories(directory.resolve("home")).toString());
        final Process process =
                builder.redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
                        .redirectOutput(out.toFile())
                        .redirectError(err.toFile())
                        .start();
        try {
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("it ends").isTrue();
        } finally {
            process.destroyForcibly();
        }
        assertThat(process.exitValue())
                .as("%s%s", Files.readString(out), Files.readString(err))
                .isEqualTo(code);
        return Files.readString(out);
    }

    private static Path installed(final String program) {
        return Stream.of(System.getenv("PATH").split(":"))
                .map(folder -> Path.of(folder, program))
                .filter(Files::isExecutable)
                .findFirst()
                .orElseThrow();
    }
}
