package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@code central-free.sh} with a stand-in for {@code curl}. Harm guarded: a release that
 * breaks off at Maven Central because one of its artifacts is there at that version, and one that
 * goes on although Central was not asked.
 */
class CentralFreeTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    /** Notes each address and answers what {@code answers} names for it, 404 for every other. */
    private static final String CURL =
            """
            #!/bin/bash
            url=${!#}
            echo "$url" >>asked
            while read -r artifact code; do
                case $url in */"$artifact"/*) [ "$code" != none ] || exit 7; printf '%s' "$code"; exit ;; esac
            done <answers
            printf 404
            """;

    @TempDir Path dir;

    @BeforeEach
    void theScriptAndItsHelpers() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        program(bin.resolve("curl"), CURL);
        program(bin.resolve("sleep"), "#!/bin/bash\n");
        for (final String copied :
                List.of(
                        ".github/scripts/central-free.sh",
                        ".github/scripts/artifactory.sh",
                        ".github/actions/porelo-fetch/pinned.sh")) {
            Files.createDirectories(dir.resolve(copied).getParent());
            Files.copy(ROOT.resolve(copied), dir.resolve(copied));
        }
    }

    private static void program(final Path file, final String text) throws IOException {
        Files.setPosixFilePermissions(
                Files.writeString(file, text), PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void aVersionNoArtifactHasPasses() throws Exception {
        final Result run = run("");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("asked")))
                .as("each artifact is asked for once, by its pom")
                .hasSize(10)
                .doesNotHaveDuplicates()
                .contains(
                        "https://repo.maven.apache.org/maven2/org/fuin/porelo/porelo-wire/1.2.3/porelo-wire-1.2.3.pom");
    }

    @Test
    void anArtifactThatIsThereIsRefusedByNameAndVersion() throws Exception {
        final Result run = run("porelo-cpu-check 200\nporelo-ffm-check 200\n");

        assertThat(run.exit()).as("an artifact is there").isNotZero();
        assertThat(run.output()).contains("1.2.3 of porelo-cpu-check porelo-ffm-check already");
    }

    @Test
    void anAnswerThatIsNeitherIsRefused() throws Exception {
        final Result run = run("porelo-wire 403\n");

        assertThat(run.exit()).as("Central refused the question").isNotZero();
        assertThat(run.output()).contains("could not be asked for porelo-wire", "HTTP 403");
    }

    @Test
    void anAnswerOfAFaultIsRefusedAfterFurtherTries() throws Exception {
        final Result run = run("porelo-wire 500\n");

        assertThat(run.exit()).as("Central had a fault").isNotZero();
        assertThat(run.output()).contains("could not be asked for porelo-wire", "HTTP 500");
        assertThat(Files.readAllLines(dir.resolve("asked")))
                .as("a fault is asked again")
                .filteredOn(url -> url.contains("/porelo-wire/"))
                .hasSizeGreaterThan(1);
    }

    @Test
    void noAnswerIsRefused() throws Exception {
        final Result run = run("porelo-wire none\n");

        assertThat(run.exit()).as("Central did not answer").isNotZero();
        assertThat(run.output()).contains("could not be asked for porelo-wire");
    }

    private record Result(int exit, String output) {}

    private Result run(final String answers) throws IOException, InterruptedException {
        Files.writeString(dir.resolve("answers"), answers);
        final Path out = dir.resolve("step.out");
        final ProcessBuilder builder =
                new ProcessBuilder("bash", ".github/scripts/central-free.sh", "1.2.3")
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile());
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("RUNNER_TEMP", dir.toString());
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        return new Result(process.exitValue(), Files.readString(out));
    }
}
