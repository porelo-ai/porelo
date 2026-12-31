package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.hardening.AccessList.Entry;
import org.fuin.porelo.core.hardening.AccessList.Tag;
import org.fuin.porelo.core.hardening.DirectoryAccess.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a list is read or written otherwise than the system means it, and opens a directory. */
class DirectoryAccessTest {

    private static final long SOMEBODY = 101000;

    @TempDir Path dir;

    private Path folder;

    private final DirectoryAccess access = DirectoryAccess.ofSystem();

    @BeforeEach
    void aFolder() throws Exception {
        folder = Files.createDirectory(dir.resolve("folder"));
        run("chmod", "750", folder.toString());
    }

    @Test
    void aFolderWithoutListsHasNone() throws Exception {
        try (LinuxReadDescriptor open = LinuxReadDescriptor.open(folder, true)) {
            assertThat(access.read(open, Kind.ACCESS)).as("its own").isNull();
            assertThat(access.read(open, Kind.INHERITED)).as("the inherited one").isNull();
            access.removeInherited(open);
        }
    }

    @Test
    void whatTheSystemsOwnToolSetReadsAsItMeansIt() throws Exception {
        run("setfacl", "-m", "u:" + SOMEBODY + ":rwx,m::r-x", folder.toString());

        try (LinuxReadDescriptor open = LinuxReadDescriptor.open(folder, true)) {
            assertThat(Objects.requireNonNull(access.read(open, Kind.ACCESS)).entries())
                    .containsExactly(
                            new Entry(Tag.OWNER, 0, 7),
                            new Entry(Tag.USER, SOMEBODY, 7),
                            new Entry(Tag.OWNING_GROUP, 0, 5),
                            new Entry(Tag.MASK, 0, 5),
                            new Entry(Tag.OTHERS, 0, 0));
        }
    }

    @Test
    void whatIsWrittenIsWhatTheSystemsOwnToolReads() throws Exception {
        final AccessList list =
                AccessList.of(Files.getPosixFilePermissions(folder))
                        .with(new Entry(Tag.USER, SOMEBODY, 7))
                        .with(new Entry(Tag.MASK, 0, 7));
        try (LinuxReadDescriptor open = LinuxReadDescriptor.open(folder, true)) {
            access.write(open, Kind.ACCESS, list);
            access.write(open, Kind.INHERITED, list);

            assertThat(run("getfacl", "-n", "-c", "-E", "-p", folder.toString()).lines())
                    .filteredOn(line -> !line.isBlank())
                    .containsExactly(
                            "user::rwx",
                            "user:" + SOMEBODY + ":rwx",
                            "group::r-x",
                            "mask::rwx",
                            "other::---",
                            "default:user::rwx",
                            "default:user:" + SOMEBODY + ":rwx",
                            "default:group::r-x",
                            "default:mask::rwx",
                            "default:other::---");

            access.removeInherited(open);
            assertThat(access.read(open, Kind.INHERITED)).as("the inherited one").isNull();
            assertThat(access.read(open, Kind.ACCESS)).as("its own stays").isEqualTo(list);
        }
    }

    @Test
    void theOpenFolderIsChangedAndNotItsReplacement() throws Exception {
        try (LinuxReadDescriptor open = LinuxReadDescriptor.open(folder, true)) {
            Files.move(folder, dir.resolve("moved"));
            Files.createDirectory(folder);

            access.write(
                    open,
                    Kind.ACCESS,
                    AccessList.of(Files.getPosixFilePermissions(folder))
                            .with(new Entry(Tag.USER, SOMEBODY, 7))
                            .with(new Entry(Tag.MASK, 0, 7)));
        }

        try (LinuxReadDescriptor replacement = LinuxReadDescriptor.open(folder, true)) {
            assertThat(access.read(replacement, Kind.ACCESS)).as("the replacement").isNull();
        }
        try (LinuxReadDescriptor moved = LinuxReadDescriptor.open(dir.resolve("moved"), true)) {
            assertThat(String.valueOf(access.read(moved, Kind.ACCESS)))
                    .as("the one that was open")
                    .contains(String.valueOf(SOMEBODY));
        }
    }

    private static String run(final String... command) throws Exception {
        final Process process =
                new ProcessBuilder(List.of(command)).redirectErrorStream(true).start();
        final String said =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("%s ended", command[0]).isTrue();
        assertThat(process.exitValue()).as("%s said: %s", command[0], said).isZero();
        return said;
    }
}
