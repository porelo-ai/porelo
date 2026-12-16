package org.fuin.porelo.wire.varlink;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The contract as an image reads it: built with porelo-tasks-contract's own metadata and nobody
 * else's, the parts list and every part it names are in the image.
 */
class NativeTasksContractTest {

    @Test
    void theImageReadsTheListAndEveryPart() {
        final String description = TasksContract.description();

        assertThat(TasksContract.parts()).startsWith("00-header").contains("55-events");
        assertThat(description)
                .contains("interface " + TasksContract.INTERFACE)
                .contains("method Events(");
    }
}
