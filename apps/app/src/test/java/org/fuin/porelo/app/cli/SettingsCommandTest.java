package org.fuin.porelo.app.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** The account's settings as a program without a daemon reads them. */
class SettingsCommandTest {

    @TempDir Path home;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private int settings() {
        final PoreloPaths paths =
                new PoreloPaths(XdgPaths.of(name -> null, home), home.resolve("bin"));
        final CommandLine line =
                PoreloCli.commandLine(
                        new PoreloContext(
                                command -> {
                                    throw new AssertionError("no command runs here");
                                },
                                paths,
                                arguments -> 0));
        line.setOut(new PrintWriter(out)).setErr(new PrintWriter(err));
        out.getBuffer().setLength(0);
        return line.execute("settings", "--json");
    }

    private void config(final String text) throws Exception {
        final Path file = XdgPaths.of(name -> null, home).config().resolve("config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private Map<?, ?> answer() {
        return (Map<?, ?>) Json.parse(out.toString().strip());
    }

    @Test
    void withoutAFileTheDefaultsAreAnswered() {
        assertThat(settings()).isZero();
        assertThat(answer().keySet())
                .extracting(String::valueOf)
                .containsExactlyInAnyOrder(
                        "certificateDays",
                        "cardDays",
                        "renewNoticeDays",
                        "askedAboutDays",
                        "keptDays",
                        "checkouts");
        assertThat(answer().get("checkouts"))
                .isEqualTo(home.resolve("porelo-checkouts").toString());
    }

    @Test
    void aChangedFileIsReadAtTheNextCall() throws Exception {
        assertThat(settings()).isZero();
        config("checkouts:\n  dir: /srv/work\n");

        assertThat(settings()).isZero();
        assertThat(answer().get("checkouts")).isEqualTo("/srv/work");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nonsense: 1\n", "checkouts:\n  dir: relative\n", "a: [\n"})
    void aWrongFileAnswersNoValue(final String text) throws Exception {
        config(text);

        assertThat(settings()).isEqualTo(74);
        assertThat(answer().get("reason")).isEqualTo("settings-unreadable");
        assertThat(answer().keySet())
                .extracting(String::valueOf)
                .containsExactlyInAnyOrder("reason", "words");
        assertThat(err.toString()).startsWith("porelo: ");
    }

    @Test
    void anUnreadableFileAnswersNoValue() throws Exception {
        Files.createDirectories(XdgPaths.of(name -> null, home).config().resolve("config.yml"));

        assertThat(settings()).isEqualTo(74);
        assertThat(answer().get("reason")).isEqualTo("settings-unreadable");
    }
}
