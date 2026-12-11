package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;

class TaskPidTest {

    @Test
    void theOptionKeepsTheWholeStartInstant() {
        final TaskPid process = new TaskPid(42, Instant.EPOCH.plusNanos(123456789));

        assertThat(TaskPid.parse(process.pid(), process.format())).isEqualTo(process);
    }

    @Test
    void anInvalidStartInstantIsRefused() {
        assertThatThrownBy(() -> TaskPid.parse(42, "unknown"))
                .isInstanceOf(DateTimeParseException.class);
    }
}
