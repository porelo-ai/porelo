package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a task gets Porelo's own files, its containers' storage or the person's keys. */
class ClosedDirectoriesTest {

    @TempDir Path temp;

    private Path dir;

    private Path kept;

    private Path mounts;

    @BeforeEach
    void aClosedDirectoryAndNoMounts() throws IOException {
        dir = temp.toRealPath();
        kept = Files.createDirectories(dir.resolve("home/kept"));
        mounts = Files.writeString(dir.resolve("mountinfo"), "");
    }

    private ClosedDirectories closed() {
        return new ClosedDirectories(List.of(kept), mounts);
    }

    @Test
    void theClosedOneWhatHoldsItAndWhatLiesInItAreClosed() throws IOException {
        final Path inside = Files.createDirectories(kept.resolve("deep/er"));

        assertThat(closed().holds(kept)).as("itself").isTrue();
        assertThat(closed().holds(dir.resolve("home"))).as("the directory above").isTrue();
        assertThat(closed().holds(inside)).as("a directory inside").isTrue();
    }

    @Test
    void aNeighborWithALongerNameIsOpen() throws IOException {
        assertThat(closed().holds(Files.createDirectory(dir.resolve("home/kept-too")))).isFalse();
    }

    @Test
    void oneThatDoesNotExistYetIsClosedToo() throws IOException {
        // Porelo would make its files in a directory a task already has.
        final Path later = dir.resolve("home/later/porelo");
        final Path above = Files.createDirectory(dir.resolve("home/later"));

        assertThat(new ClosedDirectories(List.of(later), mounts).holds(above)).isTrue();
    }

    @Test
    void whereALinkOfTheClosedOneLeadsIsClosed() throws IOException {
        final Path disk = Files.createDirectories(dir.resolve("disk/store"));
        Files.createSymbolicLink(kept.resolve("store"), disk);

        assertThat(closed().holds(disk)).as("what lies relocated").isTrue();
        assertThat(closed().holds(dir.resolve("disk"))).as("the directory above it").isTrue();
    }

    @Test
    void aMountBelowIsJudgedAsTheDirectoryItself() throws IOException {
        // The task gets everything mounted below its directory along with it.
        final Path open = Files.createDirectory(dir.resolve("open"));
        final Path below = Files.createDirectory(open.resolve("with blank"));
        Files.writeString(
                mounts,
                "36 35 98:0 / "
                        + below.toString().replace(" ", "\\040")
                        + " rw,noatime shared:1 - ext4 /dev/sda1 rw\n");

        assertThat(closed().holds(open)).as("a harmless mount below").isFalse();
        assertThat(new ClosedDirectories(List.of(below), mounts).holds(open))
                .as("a closed one mounted below")
                .isTrue();
    }

    /** Has the kernel say that a directory of the one file system is mounted at a second place. */
    private void mountedAgain(final Path source, final Path at) throws IOException {
        Files.writeString(
                mounts,
                "1 0 98:0 / / rw - ext4 /dev/sda1 rw\n"
                        + "36 1 98:0 "
                        + source
                        + " "
                        + at
                        + " rw - ext4 /dev/sda1 rw\n");
    }

    @Test
    void whatIsMountedASecondTimeIsClosedWhereverItComesFromInTheClosedOne() throws IOException {
        final Path inside = Files.createDirectories(kept.resolve("deep/er"));
        final Path open = Files.createDirectories(dir.resolve("open/at")).getParent();
        final Path at = open.resolve("at");

        mountedAgain(inside, at);
        assertThat(closed().holds(at)).as("a directory from inside").isTrue();
        assertThat(closed().holds(Files.createDirectory(at.resolve("sub"))))
                .as("below it")
                .isTrue();
        assertThat(closed().holds(open)).as("the directory it is mounted in").isTrue();

        mountedAgain(kept.getParent(), at);
        assertThat(closed().holds(at)).as("the directory above").isTrue();
        assertThat(closed().holds(Files.createDirectory(at.resolve("beside"))))
                .as("a neighbor of the closed one, seen there")
                .isFalse();

        mountedAgain(Files.createDirectory(dir.resolve("harmless")), at);
        assertThat(closed().holds(open)).as("a harmless one").isFalse();
    }

    @Test
    void whatIsMountedInTheClosedOneIsClosedWhereItComesFrom() throws IOException {
        final Path disk = Files.createDirectories(dir.resolve("disk/tasks"));
        mountedAgain(disk, Files.createDirectories(kept.resolve("deep/tasks")));

        assertThat(closed().holds(disk)).isTrue();
        assertThat(closed().holds(disk.getParent())).as("the directory above it").isTrue();
    }

    @Test
    void aStepBackBehindALinkGoesWhereTheSystemGoes() throws IOException {
        final Path far = Files.createDirectories(dir.resolve("far/away")).getParent();
        final Path really = Files.createDirectory(far.resolve("porelo"));
        final Path byName = Files.createDirectory(dir.resolve("porelo"));
        Files.createSymbolicLink(dir.resolve("link"), far.resolve("away"));

        for (final String name : List.of("porelo", "porelo/later")) {
            final ClosedDirectories closed =
                    new ClosedDirectories(List.of(dir.resolve("link/../" + name)), mounts);

            assertThat(closed.holds(really)).as(name).isTrue();
            assertThat(closed.holds(byName)).as("what only its name says").isFalse();
        }
    }

    @Test
    void aClosedOneThatCannotBeReadRefuses() throws IOException {
        Files.setPosixFilePermissions(kept, PosixFilePermissions.fromString("---------"));
        try {
            assertThatThrownBy(() -> closed().holds(Files.createDirectory(dir.resolve("open"))))
                    .isInstanceOf(ClosedDirectories.Unread.class);
        } finally {
            Files.setPosixFilePermissions(kept, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void mountsThatDoNotReadRefuse() throws IOException {
        Files.writeString(mounts, "nonsense\n");

        assertThatThrownBy(() -> closed().holds(Files.createDirectory(dir.resolve("open"))))
                .isInstanceOf(ClosedDirectories.Unread.class);
    }
}
