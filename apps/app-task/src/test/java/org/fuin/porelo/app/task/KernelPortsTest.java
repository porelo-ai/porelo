package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm: a task is recorded with a port the kernel gives to another program while it is stopped. */
class KernelPortsTest {

    @TempDir Path dir;

    @Test
    void theRangeIsReadAsTheKernelWritesIt() throws IOException {
        assertThat(KernelPorts.read(range("15000\t61000\n")))
                .isEqualTo(new KernelPorts(15_000, 61_000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "none", "32768"})
    void aRangeThatDoesNotReadIsNotGuessed(final String written) throws IOException {
        final Path range = range(written);

        assertThatThrownBy(() -> KernelPorts.read(range))
                .isInstanceOf(IOException.class)
                .hasMessageContaining(range.toString());
    }

    @Test
    void anAbsentRangeIsNotGuessed() {
        assertThatThrownBy(() -> KernelPorts.read(dir.resolve("absent")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("absent");
    }

    @Test
    void everyPortOutsideIsOfferedOnceThoseAboveFirst() {
        final List<Integer> ports = new KernelPorts(1026, 65_533).outside(1000);

        assertThat(ports).hasSize(4);
        assertThat(ports.subList(0, 2)).containsExactlyInAnyOrder(65_534, 65_535);
        assertThat(ports.subList(2, 4)).containsExactlyInAnyOrder(1024, 1025);
    }

    // Harm: a stopped task cannot come back, since another account's new task has its port.
    @Test
    void accountsWithNeighboringIdsDrawFromDifferentPortsUntilTheirShareIsUsedUp() {
        final KernelPorts kernel = new KernelPorts(32_768, 60_999);
        final Set<Integer> drawn = new HashSet<>();

        for (long account = 1000; account < 1009; account++) {
            final List<Integer> first = kernel.outside(account).subList(0, 500);
            assertThat(first).as("the first ports of %s", account).allMatch(port -> port > 60_999);
            drawn.addAll(first);
        }

        assertThat(drawn).as("ports of nine accounts, none drawn twice").hasSize(9 * 500);
    }

    @Test
    void anAccountWhoseShareIsUsedUpDrawsFromTheOthersAboveTheRangeBeforeAnyBelow() {
        final List<Integer> ports = new KernelPorts(32_768, 60_999).outside(1000);

        assertThat(ports.subList(0, 4536)).doesNotHaveDuplicates().allMatch(port -> port > 60_999);
        assertThat(ports).hasSize(4536 + 32_768 - 1024);
    }

    @Test
    void aRangeOverAllPortsLeavesNone() {
        assertThat(new KernelPorts(1, 65_535).outside(1000)).isEmpty();
    }

    private Path range(final String written) throws IOException {
        return Files.writeString(dir.resolve("range"), written);
    }
}
