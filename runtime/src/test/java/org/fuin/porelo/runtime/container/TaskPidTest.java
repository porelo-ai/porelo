package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TaskPidTest {

    @Test
    void theOptionKeepsTheStart() {
        final TaskPid process = new TaskPid(42, 123456789L);

        assertThat(TaskPid.parse(process.pid(), process.format())).isEqualTo(process);
    }

    @Test
    void anInvalidStartIsRefused() {
        assertThatThrownBy(() -> TaskPid.parse(42, "unknown"))
                .isInstanceOf(NumberFormatException.class);
    }
}
