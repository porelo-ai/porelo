package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.shield.JoinGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a helper that was not released loses its pid record only once it ended: one that did
 * not end keeps it, so whatever cleans up still finds it, and that is said.
 */
class HelperStartsForgetTest {

    @TempDir Path dir;

    @Test
    void anEndedHelpersRecordIsRemoved() throws Exception {
        final Path record = Files.writeString(dir.resolve("relay.pid"), "1 2");

        assertThat(HelperStarts.forget(record, new JoinGate.Refused("the run ended", true)))
                .isEqualTo("the run ended");
        assertThat(record).doesNotExist();
    }

    @Test
    void aHelperThatDidNotEndKeepsItsRecordAndItIsSaid() throws Exception {
        final Path record = Files.writeString(dir.resolve("relay.pid"), "1 2");

        assertThat(HelperStarts.forget(record, new JoinGate.Refused("the run ended", false)))
                .isEqualTo("the run ended; it did not end, so its record " + record + " is kept");
        assertThat(record).hasContent("1 2");
    }
}
