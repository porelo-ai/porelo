package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reads a group's memory counts from files as the kernel writes them. Harm where it is wrong: a
 * person is told of a bound that was not reached, and raises the wrong one.
 */
class MemoryGroupTest {

    private static final String SCOPE = "user.slice/user-1.slice/libpod-a.scope";

    @TempDir Path machine;

    private Path scope() {
        return machine.resolve("sys/fs/cgroup").resolve(SCOPE);
    }

    private void membership(final String text) throws IOException {
        final Path process = Files.createDirectories(machine.resolve("proc/42"));
        Files.writeString(process.resolve("cgroup"), text);
    }

    @Test
    void theOwnLimitsCountIsReadApartFromThatOfTheGroupsBelow() throws IOException {
        Files.createDirectories(scope());
        Files.writeString(
                scope().resolve("memory.events.local"), "low 0\nmax 9\noom 2\noom_kill 0\n");
        Files.writeString(scope().resolve("memory.events"), "low 0\nmax 9\noom 5\noom_kill 7\n");
        Files.writeString(scope().resolve("memory.max"), "268435456\n");
        final MemoryGroup group = new MemoryGroup(scope());

        assertThat(group.reached()).as("its own limit, not one below it").isEqualTo(2);
        assertThat(group.ended()).as("with those below it, where a container's are").isEqualTo(7);
        assertThat(group.limit()).isEqualTo(268435456);
        assertThat(group.gone()).isFalse();
    }

    @Test
    void whatCannotBeReadIsNeverZero() throws IOException {
        Files.createDirectories(scope());
        Files.writeString(scope().resolve("memory.events"), "oom_kill many\n");
        Files.writeString(scope().resolve("memory.max"), "max\n");
        final MemoryGroup group = new MemoryGroup(scope());

        assertThat(group.reached()).as("no file").isNull();
        assertThat(group.ended()).as("no number").isNull();
        assertThat(group.limit()).as("no limit").isNull();
        assertThat(new MemoryGroup(scope().resolve("absent")).gone()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/container", ""})
    void aContainersGroupIsTheOneItsLimitIsSetOn(final String inner) throws IOException {
        membership("0::/" + SCOPE + inner + "\n");

        final MemoryGroup group = MemoryGroup.ofContainer(machine, 42);

        assertThat(group).isNotNull();
        assertThat(group.folder()).isEqualTo(scope());
    }

    @Test
    void aContainerBoundedByASliceOfItsOwnIsReadThere() throws IOException {
        final String slice = "user.slice/porelo.slice/" + MemoryGroup.sliceOf("ab".repeat(32));
        membership("0::/" + slice + "/porelo-a.scope\n");

        final MemoryGroup group = MemoryGroup.ofContainer(machine, 42);

        assertThat(group).isNotNull();
        assertThat(group.folder()).isEqualTo(machine.resolve("sys/fs/cgroup").resolve(slice));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0::/\n", "0::/../../etc\n", "1:memory:/a\n0::/b\n", ""})
    void aProcessWithoutAGroupOfItsOwnNamesNone(final String membership) throws IOException {
        membership(membership);

        assertThat(MemoryGroup.ofContainer(machine, 42)).isNull();
        assertThat(MemoryGroup.ofContainer(machine, 43)).as("no such process").isNull();
    }
}
