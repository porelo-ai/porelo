package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import picocli.CommandLine;

/**
 * Tests what a broker brought back does with the tokens its task still holds. Harm: it mints
 * another one without a word, and the task is refused by its own broker for good.
 */
@Timeout(60)
class VaultServeTokensTest {

    private static final FileTime BEFORE = FileTime.from(Instant.parse("2026-01-02T03:04:05Z"));

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @Test
    void wholeTokenFilesAreLeftAsTheyAre() throws Exception {
        final Map<Path, String> held = started();

        assertThat(serve("--reuse-token")).as("%s", err).isZero();

        for (final Map.Entry<Path, String> each : held.entrySet()) {
            assertThat(each.getKey()).hasContent(each.getValue());
            assertThat(Files.getLastModifiedTime(each.getKey()))
                    .as("when %s was written", each.getKey())
                    .isEqualTo(BEFORE);
        }
    }

    static Stream<Arguments> lost() {
        return Stream.of("docs", "more")
                .flatMap(
                        name ->
                                Stream.of("missing", "empty", "unreadable")
                                        .map(how -> Arguments.of(name, how)));
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("lost")
    void aTokenThatIsLostEndsItByNameAndNothingIsMinted(final String name, final String how)
            throws Exception {
        final Map<Path, String> held = started();
        final Path file = file(name);
        Files.delete(file);
        switch (how) {
            case "empty" -> Files.writeString(file, "\n");
            // No account reads a directory as a file, root neither.
            case "unreadable" -> Files.createDirectory(file);
            default -> assertThat(how).isEqualTo("missing");
        }

        assertThat(serve("--reuse-token")).isEqualTo(2);

        assertThat(err.toString())
                .isEqualTo(
                        "porelo: the token of "
                                + name
                                + " is missing in "
                                + file
                                + ", and the task still holds the old one"
                                + System.lineSeparator());
        assertThat(out.toString() + err).doesNotContain(held.values()).doesNotContain("porelo_pt");
        held.remove(file);
        held.forEach((other, token) -> assertThat(other).hasContent(token));
        switch (how) {
            case "missing" -> assertThat(file).doesNotExist();
            case "empty" -> assertThat(file).hasContent("\n");
            default -> assertThat(file).isEmptyDirectory();
        }
        assertThat(dir.resolve("p")).as("its process is not recorded").doesNotExist();
    }

    /** Serves once as a start does, and returns the tokens it wrote, by file. */
    private Map<Path, String> started() throws Exception {
        assertThat(serve()).as("%s", err).isZero();
        final Map<Path, String> held = new LinkedHashMap<>();
        for (final String name : List.of("docs", "more")) {
            held.put(file(name), Files.readString(file(name)));
            Files.setLastModifiedTime(file(name), BEFORE);
        }
        assertThat(held.values()).doesNotContain("");
        Files.deleteIfExists(dir.resolve("p"));
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        return held;
    }

    private Path file(final String name) {
        return dir.resolve(name.equals("docs") ? "t" : "routes/" + name + ".token");
    }

    private int serve(final String... more) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        Files.createDirectories(dir.resolve("routes"));
        final CommandLine porelo = PoreloCli.commandLine(context);
        porelo.setOut(new PrintWriter(out));
        porelo.setErr(new PrintWriter(err));
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "vault",
                                "serve",
                                "--port",
                                "0",
                                "--task",
                                "example",
                                "--container",
                                "porelo-shop-example",
                                "--credential",
                                "docs",
                                "--auth-header",
                                "",
                                "--upstream",
                                "https://127.0.0.1:1/mcp",
                                "--route",
                                "more=https://127.0.0.1:1/mcp|||",
                                "--mcp-server",
                                "docs",
                                "--mcp-server",
                                "more",
                                "--mcp-journal",
                                dir.resolve("j").toString(),
                                "--token-file",
                                file("docs").toString(),
                                "--route-tokens",
                                dir.resolve("routes").toString(),
                                "--pid-file",
                                dir.resolve("p").toString(),
                                "--seconds",
                                "1"));
        arguments.addAll(List.of(more));
        return porelo.execute(arguments.toArray(String[]::new));
    }
}
