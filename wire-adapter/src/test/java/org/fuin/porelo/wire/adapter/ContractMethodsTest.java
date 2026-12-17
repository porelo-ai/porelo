package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ContractMethods}: one table per contract, held to its text. */
class ContractMethodsTest {

    /** A fixture contract at major 2, minor 1, whose minor 1 added the optional "fork". */
    private static final ServiceContract FIXTURE =
            new ServiceContract(
                    "fixture",
                    "Fixture",
                    2,
                    1,
                    List.of(
                            Function.mandatory("read", "Read"),
                            Function.optionalSince(1, "fork", "Fork")));

    private static final String IDL =
            """
            interface org.fuin.porelo.Fixture2

            # Reads.
            method Read(name: string) -> (text: string)

            # Forks.
            method Fork(name: string) -> (copy: string)

            error NotSupported(function: string)
            """;

    @TempDir Path directory;

    private static ContractMethods table(final AtomicInteger forks) {
        return ContractMethods.of(FIXTURE)
                .handle("Read", (caller, parameters, replies) -> replies.last(Map.of("text", "r")))
                .handle(
                        "Fork",
                        (caller, parameters, replies) -> {
                            forks.incrementAndGet();
                            replies.last(Map.of("copy", "c"));
                        });
    }

    private static AdapterDescription describing(final String... functions) {
        return AdapterDescription.of(
                "acme", List.of(), AdapterDescription.Service.of(FIXTURE, List.of(), functions));
    }

    @Test
    void aFunctionAddedToTheContractIsServedByOneHandlerAndRefusedWhereTheDescribeLeavesItOut()
            throws Exception {
        final AtomicInteger forks = new AtomicInteger();
        for (final boolean described : List.of(true, false)) {
            final AdapterDescription description =
                    described ? describing("read", "fork") : describing("read");
            try (VarlinkServer server =
                    new VarlinkServer(
                            directory.resolve(described + ".sock"), AdapterProtocol.INTERFACE)) {
                table(forks).register(server, IDL, description);
                Thread.ofPlatform().daemon().start(server::run);
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    assertThat(client.call(FIXTURE.wireName("Read"), Map.of("name", "n")))
                            .containsEntry("text", "r");
                    if (described) {
                        assertThat(client.call(FIXTURE.wireName("Fork"), Map.of("name", "n")))
                                .containsEntry("copy", "c");
                    } else {
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        FIXTURE.wireName("Fork"),
                                                        Map.of("name", "n")))
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(
                                                            "org.fuin.porelo.Fixture2.NotSupported");
                                            assertThat(refused.getParameters())
                                                    .containsEntry("function", "fork");
                                        });
                    }
                }
            }
        }
        assertThat(forks).as("the handler ran only where the describe named fork").hasValue(1);
    }

    @Test
    void theTableAndTheTextAgree() {
        assertThat(ContractMethods.differences(FIXTURE, IDL)).isEmpty();
    }

    @Test
    void aMethodInTheTableTheTextLacksIsNamed() {
        final String without = IDL.replace("method Fork(name: string) -> (copy: string)\n", "");

        assertThat(ContractMethods.differences(FIXTURE, without))
                .containsExactly(
                        "The contract Fixture lists the method Fork, which its .varlink file does"
                                + " not declare");
    }

    @Test
    void aMethodInTheTextTheTableLacksIsNamed() {
        final String more = IDL + "\nmethod Merge(name: string) -> ()\n";

        assertThat(ContractMethods.differences(FIXTURE, more))
                .containsExactly(
                        "The .varlink file of Fixture declares the method Merge, which no function"
                                + " of the contract covers");
    }

    @Test
    void registeringATableThatDisagreesWithItsTextIsRefusedBeforeAnythingIsServed()
            throws Exception {
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("d.sock"), AdapterProtocol.INTERFACE)) {
            final ContractMethods methods = table(new AtomicInteger());
            final String more = IDL + "\nmethod Merge(name: string) -> ()\n";

            assertThatThrownBy(() -> methods.register(server, more, describing("read")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Merge");
            assertThat(server.methodNames())
                    .noneMatch(name -> name.startsWith("org.fuin.porelo.Fixture2"));
        }
    }

    @Test
    void aTableRefusesAMethodTheContractHasNotAMethodHandledTwiceAndAMethodLeftWithoutAHandler()
            throws Exception {
        assertThatThrownBy(
                        () ->
                                ContractMethods.of(FIXTURE)
                                        .handle("Merge", (caller, parameters, replies) -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Merge");
        assertThatThrownBy(
                        () ->
                                ContractMethods.of(FIXTURE)
                                        .handle("Read", (caller, parameters, replies) -> {})
                                        .handle("Read", (caller, parameters, replies) -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("twice");
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("m.sock"), AdapterProtocol.INTERFACE)) {
            final ContractMethods half =
                    ContractMethods.of(FIXTURE).handle("Read", (caller, parameters, replies) -> {});
            assertThatThrownBy(() -> half.register(server, IDL, describing("read")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Fork");
        }
    }

    @Test
    void aClientNamesAMethodAndTheFunctionItNeedsIsReadFromTheContract() {
        final AdapterDescription description = describing("read");

        assertThat(description.requireCall(FIXTURE, "Read"))
                .isEqualTo("org.fuin.porelo.Fixture2.Read");
        assertThat(description.serves(FIXTURE, "Fork")).isFalse();
        assertThatThrownBy(() -> description.requireCall(FIXTURE, "Fork"))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        refused -> assertThat(refused.function()).isEqualTo("fork"));
        assertThatThrownBy(() -> description.requireCall(FIXTURE, "Merge"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
