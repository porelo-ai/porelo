package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class WorkerLimitsTest {

    @Test
    void kernelReaderReadsZeroSizedProcFiles() throws Exception {
        final Path limits = Path.of("/proc/self/limits");
        assertThat(java.nio.file.Files.size(limits)).isZero();
        assertThat(WorkerLimits.read(limits)).contains("Max cpu time", "Max resident set");
        assertThat(WorkerLimits.read(Path.of("/proc/self/status")))
                .contains("\nPid:\t" + ProcessHandle.current().pid() + "\n");
        final var calls =
                new com.tngtech.archunit.core.importer.ClassFileImporter()
                        .importClasses(WorkerLimits.class)
                        .get(WorkerLimits.class)
                        .getMethod("read", Path.class)
                        .getMethodCallsFromSelf();
        assertThat(calls)
                .anyMatch(
                        call ->
                                call.getTargetOwner().isEquivalentTo(java.nio.file.Files.class)
                                        && call.getName().equals("newInputStream"));
        assertThat(calls)
                .noneMatch(
                        call ->
                                call.getTargetOwner().isEquivalentTo(java.nio.file.Files.class)
                                        && call.getName().equals("readString"));
    }

    @Test
    void ineffectiveCpuOrMemoryLimitsRefuseInput() {
        assertThatCode(() -> WorkerLimits.verify(path -> value(path, "5", "268435456", "0")))
                .doesNotThrowAnyException();
        for (final String cpu : new String[] {"unlimited", "6", "0"}) {
            assertThatThrownBy(
                            () -> WorkerLimits.verify(path -> value(path, cpu, "268435456", "0")))
                    .isInstanceOf(IOException.class);
        }
        for (final String memory : new String[] {"max", "268435457", "0"}) {
            assertThatThrownBy(() -> WorkerLimits.verify(path -> value(path, "5", memory, "0")))
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> WorkerLimits.verify(path -> value(path, "5", "268435456", "1")))
                .isInstanceOf(IOException.class);
    }

    private static String value(Path path, String cpu, String memory, String swap) {
        return switch (path.getFileName().toString()) {
            case "limits" ->
                    "Max cpu time              "
                            + cpu
                            + "                    "
                            + cpu
                            + "                    seconds\n";
            case "cgroup" -> "0::/porelo.slice/test.scope\n";
            case "memory.max" -> memory;
            case "memory.swap.max" -> swap;
            default -> throw new IllegalArgumentException("unexpected limit file");
        };
    }
}
