package org.fuin.porelo.core.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Tests for {@link Limits}. */
class LimitsTest {

    @Test
    void capsMemoryAndProcessesByDefault() {

        // A project that says nothing must still be limited: the default is the whole protection
        // for everyone who never reads this part of the guide.
        assertThat(Limits.defaults().memory()).isEqualTo("8g");
        assertThat(Limits.defaults().pids()).isEqualTo(2048);
    }

    @Test
    void capsCpuByDefault() {
        assertThat(Limits.defaults().cpus())
                .as("default worker pools fit fixed memory and pids")
                .isEqualTo("4");
    }

    @Test
    void refusesATakeOutLimitThatLetsNoFileOut() {
        assertThat(Limits.defaults().takeOut()).isEqualTo(64L * 1024 * 1024);
        assertThatThrownBy(
                        () ->
                                new Limits(
                                        null,
                                        null,
                                        1,
                                        1,
                                        0,
                                        Limits.DEFAULT_PASS_ON,
                                        0,
                                        0,
                                        Limits.DEFAULT_SHOWN_BYTES,
                                        0))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("lets no file out");
    }

    @Test
    void refusesAProcessLimitThatLeavesNothingToRun() {
        assertThat(Limits.bytes("512", "k")).isEqualTo(512L);
        assertThat(Limits.bytes("64k", "k")).isEqualTo(64L * 1024);
        assertThat(Limits.bytes("64M", "k")).isEqualTo(64L * 1024 * 1024);
        assertThat(Limits.bytes("2g", "k")).isEqualTo(2L * 1024 * 1024 * 1024);
        assertThatThrownBy(() -> Limits.bytes("64 MB", "limits.hand_in"))
                .hasMessageContaining("limits.hand_in");
        assertThatThrownBy(() -> Limits.bytes("99999999999999999999g", "k"))
                .hasMessageContaining("too large");
        assertThatThrownBy(() -> new Limits("8g", null, 1, 0))
                .hasMessageContaining("lets no file in");
        assertThatThrownBy(() -> new Limits("8g", null, 0, Limits.DEFAULT_HAND_IN))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("leaves nothing to run");
    }
}
