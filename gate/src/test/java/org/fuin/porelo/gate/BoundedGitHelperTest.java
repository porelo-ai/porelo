package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.Test;

/**
 * Harm: the program git asks for a token does not start under git's limit of memory, so a private
 * repository refuses the merge and the person is told their token is wrong.
 */
class BoundedGitHelperTest {

    /** Stands for Porelo's own program, which reserves far more addresses than it uses. */
    static final class Helper {

        public static void main(final String[] arguments) {
            System.out.println("username=person\npassword=marker");
        }
    }

    @Test
    void aHelperThatReservesMoreThanItUsesAnswersUnderTheLimit() {
        final String helper =
                "!'"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xms16m -Xmx8g -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Helper.class.getName()
                        + "'";
        final BoundedGit git =
                new BoundedGit(
                        new ProcessCommandRunner(),
                        new BoundedGit.Limit(
                                BoundedGit.Limit.MEMORY,
                                Duration.ofMinutes(1),
                                BoundedGit.Limit.PRLIMIT));

        final CommandResult answered =
                git.run(
                        Command.of(
                                        "git",
                                        "-c",
                                        "credential.helper=",
                                        "-c",
                                        "credential.helper=" + helper,
                                        "credential",
                                        "fill")
                                .withInput("protocol=https\nhost=forge.example\n\n"));

        assertThat(answered.standardError()).isEmpty();
        assertThat(answered.standardOutput()).contains("username=person", "password=marker");
    }
}
