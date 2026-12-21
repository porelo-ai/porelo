package org.fuin.porelo.organization.forge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What an installed adapter says at its handshake is checked against what it was chosen for. */
class InstalledForgeAdapterTest {

    @TempDir Path directory;

    private InstalledForgeAdapter adapter(
            final java.util.function.Predicate<AdapterDescription> covering) throws IOException {
        new StubForgeFixture(directory).adapter("");
        return new InstalledForgeAdapter(
                org.fuin.porelo.testing.Adapters.catalogOf(
                        directory.resolve(StubReader.FORGE), StubReader.FORGE),
                StubReader.FORGE,
                Files.createDirectories(directory.resolve("sockets")),
                LimitFactors.DEFAULT,
                covering,
                address -> () -> {});
    }

    @Test
    void anAdapterWhoseHandshakeDescribeDoesNotCoverTheAddressIsRefusedBeforeAnythingIsAsked()
            throws IOException {
        final List<String> asked = new ArrayList<>();
        final InstalledForgeAdapter refusing = adapter(described -> false);

        for (final Runnable service :
                List.<Runnable>of(
                        () -> refusing.directory(reader -> asked.add("directory")),
                        () -> refusing.review(reader -> asked.add("review")),
                        () -> refusing.admin(writer -> asked.add("admin")))) {
            assertThatThrownBy(service::run)
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("no longer describes the address");
        }
        assertThat(asked).as("no question reached an adapter that does not cover").isEmpty();
    }

    @Test
    void anAdapterWhoseHandshakeDescribeCoversTheAddressIsAskedAsBefore() throws IOException {
        final List<String> seen = new ArrayList<>();

        final InstalledForgeAdapter covering =
                adapter(
                        described -> {
                            seen.add(described.adapter());
                            return true;
                        });

        final String revision =
                covering.<String>directory(
                        reader ->
                                reader.revision(
                                        new ForgeAccess("https://forge.example", "marker"),
                                        "https://forge.example/acme/app"));

        assertThat(revision).isEqualTo("c".repeat(40));
        assertThat(seen).containsExactly(StubReader.FORGE);
    }
}
