package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.process.Command;
import org.junit.jupiter.api.Test;

/** Harm: a git of the daemon takes the machine's memory, since the real context lost its bound. */
class RealProgramsTest {

    @Test
    void aGitOfTheRealContextIsHeldToItsMemory() {
        // Git runs an alias that starts with "!" in a shell of its own, which has git's bound.
        final String limits =
                PoreloContext.programs()
                        .run(
                                Command.of(
                                        List.of(
                                                "git",
                                                "-c",
                                                "alias.limits=!cat /proc/self/limits",
                                                "limits")))
                        .orFail()
                        .standardOutput();

        assertThat(limits.lines().filter(line -> line.startsWith("Max data size")).toList())
                .singleElement()
                .asString()
                .contains(" " + BoundedPrograms.git() + " ");
    }
}
