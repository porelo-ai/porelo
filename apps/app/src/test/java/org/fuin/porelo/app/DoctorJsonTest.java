package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests that {@code porelo doctor --json} says every finding of the text as data, for a client to
 * read.
 */
class DoctorJsonTest {

    private int exit;

    private String doctor(final Path dir, final String... arguments) {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin"),
                                        dir.resolve("libexec-hooks"),
                                        dir.resolve("agents")),
                                command -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final StringWriter out = new StringWriter();
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(new StringWriter()));
        final String[] all = new String[arguments.length + 1];
        all[0] = "doctor";
        System.arraycopy(arguments, 0, all, 1, arguments.length);
        exit = cmd.execute(all);
        return out.toString();
    }

    @Test
    void everyFindingOfTheTextIsInTheJsonWithItsStateRemedyAndStableOrder(@TempDir final Path dir) {
        final String text = doctor(dir, "--color", "never");
        final int textExit = exit;

        final Map<?, ?> json = (Map<?, ?>) Json.parse(doctor(dir, "--json"));

        assertThat(exit).as("the exit code is the text's").isEqualTo(textExit).isEqualTo(69);
        assertThat(json.keySet())
                .isEqualTo(java.util.Set.of("version", "findings", "notes", "paths", "process"));
        final List<?> findings = (List<?>) json.get("findings");
        assertThat(findings).isNotEmpty();
        final List<String> checks =
                findings.stream()
                        .map(finding -> (String) ((Map<?, ?>) finding).get("check"))
                        .toList();
        final int proof = checks.indexOf("network block");
        assertThat(proof).as("JSON keeps the proof before private files").isGreaterThan(0);
        assertThat(checks.get(proof + 1)).isEqualTo("private files");
        int at = -1;
        for (final Object value : findings) {
            final Map<?, ?> finding = (Map<?, ?>) value;
            assertThat(finding.keySet())
                    .isEqualTo(java.util.Set.of("check", "state", "detail", "remedy"));
            assertThat(List.of("OK", "DEGRADED", "MISSING", "UNKNOWN"))
                    .contains((String) finding.get("state"));
            final int line = text.indexOf((String) finding.get("check"));
            assertThat(line).as("'%s' is a line of the text", finding.get("check")).isNotNegative();
            if (!"network block".equals(finding.get("check"))) {
                assertThat(line)
                        .as("the quick findings keep their order in both reports")
                        .isGreaterThan(at);
                at = line;
            }
            if (!"OK".equals(finding.get("state"))) {
                assertThat((String) finding.get("remedy")).isNotBlank();
            }
        }
        assertThat(text.indexOf("\nnetwork block "))
                .as("text reports all quick findings before starting the proof")
                .isGreaterThan(at);
        assertThat(findings)
                .anySatisfy(
                        finding ->
                                assertThat(((Map<?, ?>) finding).get("state"))
                                        .isEqualTo("MISSING"));
    }

    @Test
    void theJsonIsOneObjectWithNoColourWhateverColourSays(@TempDir final Path dir) {
        final String json = doctor(dir, "--json", "--color", "always");

        assertThat(json).doesNotContain("\u001b[");
        assertThat(json.strip()).startsWith("{").endsWith("}");
        assertThat(Json.parse(json)).isInstanceOf(Map.class);
    }
}
