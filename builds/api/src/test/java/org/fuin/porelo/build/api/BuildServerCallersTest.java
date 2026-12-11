package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which callers an adapter's server answers: its owner alone, at every method it registers. */
class BuildServerCallersTest {

    @TempDir Path directory;

    @Test
    void everyMethodOfABuildDirectoryAndAdminAdapterIsTheOwners() {
        try (BuildServer server =
                new BuildServer(new FakeForgeReader(), directory.resolve("f.sock"))) {
            everyMethodIsTheOwners(server.varlink(), BuildProtocol.INTERFACE + ".Head");
        }
    }

    @Test
    void everyMethodOfAReviewAdapterIsTheOwners() {
        try (BuildServer server =
                new BuildServer(new FakeReviewReader(), directory.resolve("r.sock"))) {
            everyMethodIsTheOwners(server.varlink(), ReviewProtocol.INTERFACE + ".PullRequest");
        }
    }

    @Test
    void everyMethodOfAnExtraServiceIsTheOwners() {
        try (BuildServer server =
                new BuildServer(
                        new FakeLedgerAdapter(),
                        directory.resolve("l.sock"),
                        List.of(FakeLedgerAdapter.SERVICE))) {
            everyMethodIsTheOwners(server.varlink(), "org.fuin.porelo.Ledger1.Tally");
        }
    }

    /**
     * Holds every method a server registered, the service's own aside, to its owner, and the server
     * to refusing a registration that names no callers.
     */
    static void everyMethodIsTheOwners(final VarlinkServer server, final String among) {
        final List<String> own =
                server.methodNames().stream()
                        .filter(name -> !name.startsWith("org.varlink.service."))
                        .sorted()
                        .toList();
        assertThat(own).contains(among);
        for (final String name : own) {
            assertThat(server.allowedOf(name)).as(name).contains(Allowed.OWNER);
        }
        final Allowed none = null;
        assertThatThrownBy(
                        () -> server.method("Planted", none, (caller, parameters, replies) -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(
                        org.fuin.porelo.wire.adapter.AdapterProtocol.INTERFACE + ".Planted")
                .hasMessageContaining("without saying which callers it answers");
    }
}
