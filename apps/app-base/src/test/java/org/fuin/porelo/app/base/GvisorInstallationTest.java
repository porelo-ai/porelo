package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.fuin.porelo.app.base.GvisorInstallation.Found;
import org.fuin.porelo.app.base.GvisorInstallation.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reads gVisor's folder. Harm where it is wrong: a task starts on a program somebody other than
 * root put there, or on a release too old for it.
 */
class GvisorInstallationTest {

    @TempDir Path machine;

    private Path directory;

    private final Map<Path, Map<String, Object>> overrides = new HashMap<>();

    @BeforeEach
    void installed() throws IOException {
        directory = machine.resolve("porelo-gvisor");
        release(GvisorInstallation.RELEASE);
        Files.createSymbolicLink(directory.resolve("current"), Path.of(GvisorInstallation.RELEASE));
        Files.writeString(machine.resolve("gvisor.conf"), "");
        Files.writeString(machine.resolve("gvisor.lock"), "");
        Files.createDirectory(machine.resolve("gvisor.d"));
    }

    private Path release(final String name) throws IOException {
        final Path files = directory.resolve(name);
        Files.createDirectories(files.resolve("gvisor-bin"));
        for (final String file : new String[] {"runsc", "containerd-shim-runsc-v1"}) {
            Files.writeString(files.resolve(file), "");
            assertThat(files.resolve(file).toFile().setExecutable(true)).isTrue();
        }
        Files.writeString(files.resolve("gvisor-bin/helper"), "");
        return files;
    }

    private void uses(final String target) throws IOException {
        Files.delete(directory.resolve("current"));
        Files.createSymbolicLink(directory.resolve("current"), Path.of(target));
    }

    private Map<String, Object> attributes(final Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(path.toString());
        }
        final Map<String, Object> override = overrides.get(path);
        if (override != null) {
            return override;
        }
        final int mode =
                Files.isSymbolicLink(path)
                        ? 0120777
                        : Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? 0040755 : 0100755;
        return Map.of("uid", 0, "mode", path.endsWith("gvisor.d") ? 0041777 : mode);
    }

    private Found read() {
        return new GvisorInstallation(
                        directory,
                        machine.resolve("gvisor.conf"),
                        machine.resolve("gvisor.lock"),
                        this::attributes)
                .read();
    }

    @Test
    void theNamedReleaseWithAllItsPartsIsInstalled() {
        final Found found = read();

        assertThat(found.state()).isEqualTo(State.INSTALLED);
        assertThat(found.release()).isEqualTo(GvisorInstallation.RELEASE);
        assertThat(found.older()).isFalse();
    }

    @Test
    void aMachineWithNothingOfItHasNone() {
        final Found found =
                new GvisorInstallation(
                                machine.resolve("a"),
                                machine.resolve("b"),
                                machine.resolve("empty/c"),
                                this::attributes)
                        .read();

        assertThat(found.state()).isEqualTo(State.ABSENT);
    }

    @Test
    void aReleaseOlderThanTheOldestAcceptedIsNoInstallationThough() throws IOException {
        release("20200101.0");
        uses("20200101.0");

        final Found found = read();

        assertThat(found.state()).isEqualTo(State.PARTIAL);
        assertThat(found.release()).isEqualTo("20200101.0");
        assertThat(found.missing()).containsExactly("gVisor " + GvisorInstallation.RELEASE);
    }

    @Test
    void aMissingPartIsNamed() throws IOException {
        Files.delete(directory.resolve(GvisorInstallation.RELEASE).resolve("runsc"));
        Files.delete(machine.resolve("gvisor.lock"));

        final Found found = read();

        assertThat(found.state()).isEqualTo(State.PARTIAL);
        assertThat(found.missing()).containsExactly("runsc", "feature lock");
    }

    @Test
    void missingRecordsDirectoryIsPartial() throws IOException {
        Files.delete(machine.resolve("gvisor.d"));
        assertThat(read().state()).isEqualTo(State.PARTIAL);
        assertThat(read().missing()).containsExactly("feature records directory");
    }

    @Test
    void unsafeRecordsDirectoryIsUnread() {
        final Path records = machine.resolve("gvisor.d");
        overrides.put(records, Map.of("uid", 1000, "mode", 0041777));
        assertThat(read().state()).isEqualTo(State.UNREAD);
        overrides.put(records, Map.of("uid", 0, "mode", 0040777));
        assertThat(read().state()).isEqualTo(State.UNREAD);
    }

    @Test
    void aFileThatIsNotRootsAloneIsNeverTrusted() {
        final Path runsc = directory.resolve(GvisorInstallation.RELEASE).resolve("runsc");
        overrides.put(runsc, Map.of("uid", 1000, "mode", 0100755));
        assertThat(read().state()).as("another owner").isEqualTo(State.UNREAD);
        assertThat(read().reason()).contains("runsc is not root's");

        overrides.put(runsc, Map.of("uid", 0, "mode", 0100775));
        assertThat(read().state()).as("written by a group").isEqualTo(State.UNREAD);

        overrides.clear();
        overrides.put(directory, Map.of("uid", 0, "mode", 0040777));
        assertThat(read().state()).as("a folder anybody writes").isEqualTo(State.UNREAD);
    }

    @Test
    void aLinkThatLeadsElsewhereIsNoRelease() throws IOException {
        uses("../elsewhere");

        assertThat(read().state()).isEqualTo(State.UNREAD);
    }

    @Test
    void releasesAreComparedByTheirDayThenTheirNumber() {
        assertThat(GvisorInstallation.compare("20261224.0", "20261207.9")).isPositive();
        assertThat(GvisorInstallation.compare("20261224.2", "20261224.10")).isNegative();
        assertThat(GvisorInstallation.compare("20261224.0", "20261224.0")).isZero();
    }
}
