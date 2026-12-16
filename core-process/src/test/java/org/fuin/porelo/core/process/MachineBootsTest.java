package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MachineBootsTest {

    private static final String BOOT = "11111111-2222-3333-4444-555555555555";

    @Test
    void theBootIdIsTheOneLinuxProcessesKeepsInAnIdentity() throws IOException {
        // The one place the boot id is read: a follow's identity carries what this reads.
        assertThat(new MachineBoots().id()).isEqualTo(new LinuxProcesses().current().boot());
    }

    @Test
    void aBootIsItsIdAndTheStartOfPidOne() throws IOException {
        final MachineBoots boots =
                reading(
                        Map.of(
                                "/proc/sys/kernel/random/boot_id",
                                BOOT + "\n",
                                "/proc/1/stat",
                                "1 (init) S 0 1 1 0 -1 4194560 0 0 0 0 0 0 0 0 20 0 1 0 77 0"));

        assertThat(boots.current()).isEqualTo(new MachineBoots.Boot(BOOT, 77L));
    }

    @Test
    void wherePidOneIsHiddenTheBootIdAloneIsTheBoot() throws IOException {
        final MachineBoots boots = reading(Map.of("/proc/sys/kernel/random/boot_id", BOOT));

        assertThat(boots.current()).isEqualTo(new MachineBoots.Boot(BOOT, null));
    }

    @Test
    void aMalformedBootIdIsRefused() {
        final MachineBoots boots =
                reading(Map.of("/proc/sys/kernel/random/boot_id", "not-a-boot-id"));

        assertThatThrownBy(boots::current).isInstanceOf(IOException.class);
    }

    @Test
    void theHostsStartIsNoneWhereTheKernelsCountDoesNotRead() {
        assertThat(reading(Map.of()).bootedAt()).isNull();
        assertThat(reading(Map.of("/proc/stat", "btime x\n")).bootedAt()).isNull();
    }

    private static MachineBoots reading(final Map<String, String> files) {
        return new MachineBoots(
                path -> {
                    final String text = files.get(path.toString());
                    if (text == null) {
                        throw new NoSuchFileException(path.toString());
                    }
                    return text;
                });
    }
}
