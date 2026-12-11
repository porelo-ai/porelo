package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.fuin.porelo.shield.ProbeWindows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A clearance watcher and the start's probe of the network block: the probe's own refused
 * connection raises no question, live or replayed, and one to any other port still does.
 */
class ShieldWatchProbeTest {

    private static final Instant FROM = Instant.parse("2026-01-01T10:00:00Z");

    @TempDir Path state;

    @Test
    void theProbesRefusedConnectionRaisesNoQuestionAndAnotherPortStillDoes() throws Exception {
        ProbeWindows.add(
                state,
                List.of(
                        new ProbeWindows.Window(
                                "tcp", "169.254.1.2", 41000, FROM, FROM.plusSeconds(30))));

        assertThat(
                        ShieldWatchCommand.probesOwn(
                                state, "tcp", "169.254.1.2", 41000, FROM.plusSeconds(1).toString()))
                .as("the probe's own, while it ran")
                .isTrue();
        assertThat(
                        ShieldWatchCommand.probesOwn(
                                state, "tcp", "169.254.1.2", 41001, FROM.plusSeconds(1).toString()))
                .as("another port is asked about")
                .isFalse();
        assertThat(
                        ShieldWatchCommand.probesOwn(
                                state,
                                "tcp",
                                "169.254.1.2",
                                41000,
                                FROM.plusSeconds(60).toString()))
                .as("the same port after the probe is asked about")
                .isFalse();
    }

    @Test
    void aWatcherReplayingLaterJudgesByWhenThePacketWasStopped() throws Exception {
        // A watcher started after the probe reads the events file from its start: the event's own
        // time decides, not the moment it is read.
        ProbeWindows.add(
                state,
                List.of(
                        new ProbeWindows.Window(
                                "udp", "10.89.0.1", 53, FROM, FROM.plusSeconds(30))));

        assertThat(
                        ShieldWatchCommand.probesOwn(
                                state, "udp", "10.89.0.1", 53, FROM.plusSeconds(3).toString()))
                .isTrue();
    }

    @Test
    void anEventWithoutATimeIsTakenAsNowAndANameWithoutARecordIsAskedAbout() {
        assertThat(ShieldWatchCommand.probesOwn(state, "tcp", "169.254.1.2", 41000, null))
                .isFalse();
        assertThat(ShieldWatchCommand.probesOwn(state, "tcp", "169.254.1.2", 41000, "garbage"))
                .isFalse();
    }
}
