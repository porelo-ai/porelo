package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.runtime.container.ExecWay;
import org.junit.jupiter.api.Test;

/**
 * Runs the whole contract of the commands once more where the container's exec starts everything as
 * root: each command arrives as the same user with the same words.
 */
class RootOnlyExecCommandsTest extends PodmanCommandsTest {

    @Override
    protected ExecWay way() {
        return ExecWay.ROOT_ONLY;
    }

    @Test
    void everyExecIsRootsAndTheAgentsGivesRootUpFirst() {
        given(Map.of()).ask(TASK, Map.of("MARKER", "one"), List.of("echo", "a \"b\"\nc"));

        assertThat(asFound)
                .singleElement()
                .satisfies(
                        arguments -> {
                            assertThat(arguments)
                                    .startsWith("exec", "--user", "root", "--env", "MARKER")
                                    .containsSequence(AsUser.NOTHING_OF_THE_TASKS)
                                    .endsWith("sh", "agent", "echo", "a \"b\"\nc");
                        });
    }
}
