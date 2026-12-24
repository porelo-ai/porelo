package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: a push is said to need less memory where the machine was short, or memory
 * is named for a git that failed otherwise.
 */
class OwnMemoryTest {

    @TempDir Path slice;

    private Path group;

    private OwnMemory memory;

    @BeforeEach
    void nothingReached() throws IOException {
        group = Files.createDirectories(slice.resolve("gate.scope"));
        Files.writeString(group.resolve("memory.max"), "1073741824\n");
        counts(0, 0, 0);
        memory = new OwnMemory(new MemoryGroup(group), new PersonMemory(slice));
    }

    private void counts(final int ended, final int own, final int person) throws IOException {
        Files.writeString(group.resolve("memory.events"), "oom_kill " + ended + "\n");
        Files.writeString(group.resolve("memory.events.local"), "oom " + own + "\n");
        Files.writeString(slice.resolve("memory.events.local"), "oom " + person + "\n");
    }

    @Test
    void theBoundThatWasReachedIsNamed() throws IOException {
        final OwnMemory.Counts before = memory.now();

        counts(1, 1, 0);
        assertThat(memory.reason(before)).isEqualTo("its own memory limit of 1g was reached");

        counts(1, 0, 1);
        assertThat(memory.reason(before))
                .isEqualTo("the memory limit of this account on the host was reached");

        counts(1, 0, 0);
        assertThat(memory.reason(before)).isEqualTo("the machine had no memory left");
    }

    @Test
    void nothingIsNamedWhereNothingOfItsOwnWasEnded() throws IOException {
        final OwnMemory.Counts before = memory.now();

        counts(0, 0, 1);

        assertThat(memory.reason(before)).as("another program of the person's").isNull();
        final OwnMemory unknown = new OwnMemory(null, new PersonMemory(slice));
        assertThat(unknown.reason(unknown.now())).as("its group is not known").isNull();
    }

    @Test
    void aBoundThatCannotBeReadIsNotTakenForTheMachine() throws IOException {
        Files.delete(slice.resolve("memory.events.local"));
        final OwnMemory.Counts before = memory.now();
        Files.writeString(group.resolve("memory.events"), "oom_kill 1\n");

        assertThat(memory.reason(before)).isEqualTo("memory ran out");
    }
}
