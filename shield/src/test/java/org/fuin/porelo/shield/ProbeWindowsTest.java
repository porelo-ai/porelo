package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The record of a probe's own connections: it covers exactly the probe's destinations within the
 * time it ran, so the probe raises no clearance question and nothing else loses one.
 */
class ProbeWindowsTest {

    private static final Instant FROM = Instant.parse("2026-01-01T10:00:00Z");

    private static final Instant UNTIL = FROM.plusSeconds(30);

    @Test
    void theProbesConnectionWithinItsTimeIsCovered(@TempDir Path state) throws Exception {
        ProbeWindows.add(
                state, List.of(new ProbeWindows.Window("tcp", "169.254.1.2", 41000, FROM, UNTIL)));

        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, FROM.plusSeconds(2)))
                .isTrue();
    }

    @Test
    void anotherPortProtocolOrAddressOrTimeIsNotCovered(@TempDir Path state) throws Exception {
        ProbeWindows.add(
                state, List.of(new ProbeWindows.Window("tcp", "169.254.1.2", 41000, FROM, UNTIL)));

        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41001, FROM.plusSeconds(2)))
                .as("another port")
                .isFalse();
        assertThat(ProbeWindows.covers(state, "udp", "169.254.1.2", 41000, FROM.plusSeconds(2)))
                .as("another protocol")
                .isFalse();
        assertThat(ProbeWindows.covers(state, "tcp", "10.0.0.1", 41000, FROM.plusSeconds(2)))
                .as("another address")
                .isFalse();
        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, UNTIL.plusSeconds(1)))
                .as("after the probe")
                .isFalse();
        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, FROM.minusSeconds(1)))
                .as("before the probe")
                .isFalse();
    }

    @Test
    void twoProbesKeepEachOthersWindows(@TempDir Path state) throws Exception {
        ProbeWindows.add(
                state, List.of(new ProbeWindows.Window("udp", "10.89.0.1", 53, FROM, UNTIL)));
        ProbeWindows.add(
                state,
                List.of(
                        new ProbeWindows.Window(
                                "tcp",
                                "10.89.0.1",
                                53,
                                FROM.plusSeconds(600),
                                UNTIL.plusSeconds(600))));

        assertThat(ProbeWindows.covers(state, "udp", "10.89.0.1", 53, FROM)).isTrue();
        assertThat(ProbeWindows.covers(state, "tcp", "10.89.0.1", 53, FROM.plusSeconds(601)))
                .isTrue();
    }

    @Test
    void anIpv6DestinationIsCoveredInEveryFormItIsWrittenIn(@TempDir Path state) throws Exception {
        ProbeWindows.add(
                state,
                List.of(
                        new ProbeWindows.Window(
                                "tcp", "2001:db8:0:0:0:0:0:7", 41235, FROM, UNTIL)));

        assertThat(ProbeWindows.covers(state, "tcp", "2001:db8::7", 41235, FROM)).isTrue();
        assertThat(ProbeWindows.covers(state, "tcp", "2001:db8::8", 41235, FROM)).isFalse();
    }

    @Test
    void noRecordAndAnUnreadableLineCoverNothing(@TempDir Path state) throws Exception {
        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, FROM)).isFalse();

        Files.writeString(
                state.resolve(ProbeWindows.FILE), "tcp\t169.254.1.2\tmany\tthen\tlater\n");

        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, FROM)).isFalse();
    }
}
