package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Tests for {@link LocalRepository}. */
class LocalRepositoryTest {

    private static CommandRunner answering(final int code, final String said, final String error) {
        return command -> {
            assertThat(command.arguments()).contains("--show-toplevel");
            return new CommandResult(command, code, said, error);
        };
    }

    @Test
    void returnsTheWorkTreeRoot() {
        assertThat(LocalRepository.topLevel(answering(0, "/home/you/project\n", ""), Path.of(".")))
                .isEqualTo(Path.of("/home/you/project"));
    }

    @Test
    void answersNothingOutsideARepository() {

        // The negative case: treating a failure as a path would seed the gate from whatever string
        // git happened to print on stderr.
        assertThat(
                        LocalRepository.topLevel(
                                answering(128, "", "not a git repository"), Path.of(".")))
                .isNull();
        assertThat(LocalRepository.topLevel(answering(0, "  \n", ""), Path.of("."))).isNull();
    }
}
