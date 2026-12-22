package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.testing.Adapters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link TransportDirectory}. */
class TransportDirectoryTest {

    @TempDir private Path temp;

    private Path adapter(final Path root, final String name, final boolean executable)
            throws IOException {
        final Path file = Adapters.file(root, name);
        Files.writeString(file, TransportFixture.standIn(file));
        Files.setPosixFilePermissions(
                file, PosixFilePermissions.fromString(executable ? "rwx------" : "rw-------"));
        return file;
    }

    @Test
    void finds_a_transport_by_the_name_of_its_directory() throws IOException {
        final Path packaged = temp.resolve("libexec");
        adapter(packaged, "local", true);

        final TransportDirectory directory = new TransportDirectory(List.of(packaged));

        assertThat(directory.byName()).containsOnlyKeys("local");
        assertThat(directory.find("local")).isNotNull();
        assertThat(directory.find("git")).isNull();
    }

    @Test
    void ignores_what_is_not_a_transport() throws IOException {
        final Path packaged = temp.resolve("libexec");
        adapter(packaged, "local", true);
        adapter(packaged, "half-installed", false);
        Files.createDirectories(packaged.resolve("empty"));
        Files.writeString(packaged.resolve("notes.txt"), "x");
        // A program left flat, where transports used to be found.
        final Path flat = packaged.resolve("porelo-message-transport-old");
        Files.writeString(flat, TransportFixture.standIn(adapter(temp.resolve("x"), "old", true)));
        Files.setPosixFilePermissions(flat, PosixFilePermissions.fromString("rwx------"));

        assertThat(new TransportDirectory(List.of(packaged)).byName()).containsOnlyKeys("local");
    }

    @Test
    void an_adapter_that_offers_no_transport_is_not_one() throws IOException {
        final Path packaged = temp.resolve("libexec");
        final Path other = Adapters.file(packaged, "other");
        Files.writeString(
                other,
                "#!/bin/sh\ncat <<'EOF'\n"
                        + "{\"adapter\":\"other\",\"services\":[{\"name\":\"review\",\"contract\":\"Review\","
                        + "\"version\":\"2.0\",\"functions\":[\"read\"],\"credentialKinds\":[\"token\"]}]}\nEOF\n");
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("rwx------"));
        adapter(packaged, "local", true);

        assertThat(new TransportDirectory(List.of(packaged)).byName()).containsOnlyKeys("local");
    }

    /**
     * An operator trying an adapter of their own must not have to remove the packaged one, and what
     * they put nearer has to win - otherwise "I replaced it" silently means "I did not".
     */
    @Test
    void a_transport_of_ones_own_shadows_the_packaged_one() throws IOException {
        final Path mine = temp.resolve("data").resolve("adapters");
        final Path packaged = temp.resolve("libexec");
        final Path ours = adapter(mine, "local", true);
        adapter(packaged, "local", true);

        final TransportDirectory directory = new TransportDirectory(List.of(mine, packaged));

        assertThat(directory.find("local")).isEqualTo(ours);
    }

    @Test
    void a_transport_whose_describe_fails_is_listed_refused() throws IOException {
        final Path root = temp.resolve("libexec");
        final Path broken = Adapters.file(root, "broken");
        Files.writeString(broken, "#!/bin/sh\nexit 3\n");
        Files.setPosixFilePermissions(broken, PosixFilePermissions.fromString("rwx------"));

        final TransportDirectory directory = new TransportDirectory(List.of(root));

        assertThat(directory.byName()).isEmpty();
        assertThat(directory.found())
                .singleElement()
                .satisfies(found -> assertThat(found.refusal()).contains(broken.toString()));
    }

    @Test
    void a_machine_with_no_transports_answers_empty() {
        assertThat(new TransportDirectory(List.of(temp.resolve("nothing"))).byName()).isEmpty();
    }

    @Test
    void a_directory_that_cannot_be_listed_is_said_in_the_directorys_own_exception()
            throws IOException {
        final Path root = temp.resolve("file");
        Files.writeString(root, "a file where the directory belongs");
        final TransportDirectory directory = new TransportDirectory(List.of(root));

        org.assertj.core.api.Assertions.assertThatThrownBy(directory::found)
                .isInstanceOf(TransportDirectory.Unreadable.class)
                .hasMessageContaining("Cannot list " + root);
        org.assertj.core.api.Assertions.assertThatThrownBy(directory::byName)
                .isInstanceOf(TransportDirectory.Unreadable.class);
    }
}
