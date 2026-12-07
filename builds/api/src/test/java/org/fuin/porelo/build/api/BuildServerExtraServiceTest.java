package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A service an adapter serves beyond Porelo's own, through {@link ExtraService}. */
class BuildServerExtraServiceTest {

    @TempDir Path directory;

    @Test
    void anExtraServiceTheDescribeNamesIsServedAndItsMethodsAreRegistered() throws Exception {
        try (BuildServer server =
                new BuildServer(
                        new FakeLedgerAdapter(),
                        directory.resolve("r.sock"),
                        List.of(FakeLedgerAdapter.SERVICE))) {
            assertThat(server.methodNames())
                    .contains("org.fuin.porelo.Ledger1.Tally", "org.fuin.porelo.Ledger1.Leak");
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(
                                client.call(
                                        "org.fuin.porelo.Ledger1.Tally",
                                        Map.of("api", "https://forge.example/")))
                        .containsEntry("lent", false);
            }
        }
    }

    @Test
    void anExtraContractHeldAtAnotherVersionIsRefused() {
        final ExtraService other =
                new ExtraService() {
                    @Override
                    public ServiceContract contract() {
                        return new ServiceContract(
                                "ledger", "Ledger", 2, FakeLedgerAdapter.LEDGER.functions());
                    }

                    @Override
                    public String idl() {
                        return "interface org.fuin.porelo.Ledger2\n";
                    }

                    @Override
                    public void register(
                            final org.fuin.porelo.wire.varlink.VarlinkServer server,
                            final org.fuin.porelo.wire.adapter.AdapterDescription description) {
                        // Never reached: the describe is refused first.
                    }
                };
        assertThatThrownBy(
                        () ->
                                new BuildServer(
                                        new FakeLedgerAdapter(),
                                        directory.resolve("r.sock"),
                                        List.of(other)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.VERSION_UNKNOWN));
    }

    @Test
    void aDescribedServiceNeitherPorelosNorExtraIsRefusedAtStart() {
        assertThatThrownBy(
                        () -> new BuildServer(new FakeLedgerAdapter(), directory.resolve("r.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("describes a ledger service it does not implement");
    }

    @Test
    void anExtraContractNamedLikeOneOfPorelosOrAnotherExtraIsRefused() {
        final ExtraService review =
                service(
                        new ServiceContract(
                                "review", "Review", 9, FakeLedgerAdapter.LEDGER.functions()));
        assertThatThrownBy(
                        () ->
                                new BuildServer(
                                        new FakeLedgerAdapter(),
                                        directory.resolve("r.sock"),
                                        List.of(review)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("review");
        assertThatThrownBy(
                        () ->
                                new BuildServer(
                                        new FakeLedgerAdapter(),
                                        directory.resolve("r.sock"),
                                        List.of(
                                                FakeLedgerAdapter.SERVICE,
                                                FakeLedgerAdapter.SERVICE)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger");
    }

    @Test
    void theNotSupportedAnErrorCarriesIsTheContractsOwn() {
        final VarlinkException error = BuildServer.notSupported(FakeLedgerAdapter.LEDGER, "tally");
        assertThat(error.getErrorName()).isEqualTo("org.fuin.porelo.Ledger1.NotSupported");
        assertThat(error.getParameters()).containsEntry("function", "tally");
    }

    private static ExtraService service(final ServiceContract contract) {
        return new ExtraService() {
            @Override
            public ServiceContract contract() {
                return contract;
            }

            @Override
            public String idl() {
                return "";
            }

            @Override
            public void register(
                    final org.fuin.porelo.wire.varlink.VarlinkServer server,
                    final org.fuin.porelo.wire.adapter.AdapterDescription description) {
                // Never reached.
            }
        };
    }
}
