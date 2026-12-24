package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: every helper porelod starts is spared as porelod is when the person's
 * memory is out, so porelod itself is what the kernel ends.
 */
class OomScoreTest {

    private static final List<String> COMMAND = List.of("porelo", "gate", "a b");

    @Test
    void whatPorelodStartsGetsTheAccountsScoreBack() {
        assertThat(OomScore.putBack(COMMAND, "100", path -> true))
                .containsExactly("/usr/bin/choom", "-n", "200", "--", "porelo", "gate", "a b");
    }

    @Test
    void everyOtherProcessStartsItsHelpersAsTheyAre() {
        assertThat(OomScore.putBack(COMMAND, "200", path -> true))
                .as("a command line, or a service of another score")
                .isEqualTo(COMMAND);
        assertThat(OomScore.putBack(COMMAND, "", path -> true))
                .as("a score that cannot be read")
                .isEqualTo(COMMAND);
        assertThat(OomScore.putBack(COMMAND, "100", path -> false))
                .as("a machine without choom")
                .isEqualTo(COMMAND);
    }

    @Test
    void theScoreIsReadAsTheKernelWritesIt(@TempDir final Path dir) throws Exception {
        final Path file = Files.writeString(dir.resolve("oom_score_adj"), "100\n");

        assertThat(OomScore.own(file)).isEqualTo("100");
        assertThat(OomScore.own(dir.resolve("absent"))).isEmpty();
    }
}
