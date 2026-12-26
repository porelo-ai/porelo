package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * The hardening downcalls as an image makes them, built with porelo-core-process's own metadata and
 * nobody else's: {@code umask}, {@code prctl}, {@code openat}, {@code close}, {@code lgetxattr} and
 * {@code lremovexattr}. A downcall the jar does not register fails, and the test with it. Isolated,
 * since the umask is the process's.
 */
@Isolated
class NativeHardeningTest {

    @Test
    void setsTheUmaskAndPutsItBack() {
        final int was = OwnerOnlyFiles.umask(0077);
        try {
            assertThat(OwnerOnlyFiles.umask(was)).isEqualTo(0077);
        } finally {
            OwnerOnlyFiles.umask(was);
        }
    }

    @Test
    void readsTheNoNewPrivilegesFlagTheKernelHolds() throws IOException {
        // Read only: the flag cannot be cleared once set.
        final boolean kernel =
                Files.readAllLines(Path.of("/proc/self/status")).stream()
                        .filter(line -> line.startsWith("NoNewPrivs:"))
                        .anyMatch(line -> line.endsWith("1"));

        assertThat(ProcessHardening.noNewPrivileges()).isEqualTo(kernel);
    }

    @Test
    void opensAPinnedDirectoryAndReadsAChildThroughIt() throws IOException {
        // The process's own directory, not /proc/self: a link, which a no-follow open refuses.
        final long pid = ProcessHandle.current().pid();

        try (LinuxReadDescriptor directory =
                        LinuxReadDescriptor.open(Path.of("/proc", Long.toString(pid)), true);
                LinuxReadDescriptor status = directory.child("status", false)) {
            assertThat(Files.readAllLines(status.path())).contains("Pid:\t" + pid);
        }
    }

    @Test
    void findsADefaultAccessListAndTakesItAway(@TempDir final Path folder) throws Exception {
        final Process put =
                new ProcessBuilder("setfacl", "-d", "-m", "o::rx", folder.toString())
                        .inheritIO()
                        .start();
        assertThat(put.waitFor()).as("setfacl").isZero();
        assertThat(DefaultAccessLists.on(folder)).as("the list setfacl put there").isTrue();

        DefaultAccessLists.remove(folder);

        assertThat(DefaultAccessLists.on(folder)).as("the list afterwards").isFalse();
    }
}
