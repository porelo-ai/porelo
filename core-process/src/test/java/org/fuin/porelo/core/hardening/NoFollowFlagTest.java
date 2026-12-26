package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.Test;

/**
 * Harm: with another architecture's bit, a program opens the link somebody put in a file's place.
 */
class NoFollowFlagTest {

    @Test
    void eachArchitectureGetsTheBitItsKernelReads() throws Exception {
        assertThat(NoFollowFlag.of("aarch64"))
                .as("O_NOFOLLOW in the kernel's arch/arm64/include/uapi/asm/fcntl.h")
                .isEqualTo(0100000);
        assertThat(NoFollowFlag.of("amd64"))
                .as("O_NOFOLLOW in the kernel's include/uapi/asm-generic/fcntl.h")
                .isEqualTo(0400000);
        assertThat(NoFollowFlag.of("x86_64")).as("x86-64's other name").isEqualTo(0400000);
    }

    @Test
    void anUnknownArchitectureIsRefused() {
        assertThatThrownBy(() -> NoFollowFlag.of("riscv64"))
                .as("a guessed bit would follow links in silence")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("riscv64");
    }
}
