package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests what makes a container the task's own. Harm: another task's data. */
class ContainerRecordsTest {

    private static final String ID = "12ab".repeat(16);

    private static final String HOLDER = "77ab".repeat(16);

    private static final String NETWORK = "99cd".repeat(16);

    @TempDir private Path directory;

    private Path folder;

    private ContainerRecords records;

    @BeforeEach
    void create() throws IOException {
        folder = directory.resolve("records");
        records = ContainerRecords.create(folder);
    }

    private static ContainerRecord record(final String id, final String name) {
        return new ContainerRecord(
                id,
                name,
                "postgres:16",
                TestServer.POSTGRES,
                List.of("entry", ""),
                List.of("-x"),
                "",
                "/srv",
                Map.of("a", "", "b", "c=d"),
                List.of(80),
                Map.of(5432, 0),
                Map.of(5432, 40_001),
                true,
                HOLDER,
                new NetworkRecord.Joined(NETWORK, "net", List.of("one", "two"), "10.89.0.2"),
                "waiting-0123456789abcdef",
                List.of("a.b"),
                List.of("one"),
                17,
                ContainerState.STARTED);
    }

    @Test
    void aRecordIsThisAccountsAloneAndReadAgainAsItWas() throws IOException {
        records.put(record(ID, "db"));

        assertThat(ContainerRecords.open(folder).all()).isEqualTo(List.of(record(ID, "db")));
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(folder.resolve(ID + ".json"))))
                .isEqualTo("rw-------");
    }

    // Harm: a database starts at once, before the script it is to run is there.
    @Test
    void theFolderAContainerWaitsForIsOpenInsideAndGoesWithIt() throws IOException {
        final String waiting = records.waiting();
        final Path made = records.waiting(waiting);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(made)))
                .isEqualTo("rwxr-xr-x");
        assertThat(made).isEmptyDirectory();
        assertThat(ContainerRecords.open(folder).all()).isEmpty();

        records.go(waiting);

        assertThat(made.resolve("go")).isEmptyFile();
        records.waited(waiting);
        assertThat(folder).isEmptyDirectory();
    }

    @Test
    void aContainerIsFoundByIdNameAndTheBeginningOfItsId() {
        records.put(record(ID, "db"));
        records.put(record("12ac".repeat(16), "cache"));

        assertThat(records.find(ID).name()).isEqualTo("db");
        assertThat(records.find("db").name()).isEqualTo("db");
        assertThat(records.find("/db").name()).isEqualTo("db");
        assertThat(records.find("12ab").name()).isEqualTo("db");
        assertThatThrownBy(() -> records.find("12a"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("more than one");
        for (final String other : List.of("", "d", "13", "../db", ID + "0", HOLDER, "77ab")) {
            assertThatThrownBy(() -> records.find(other))
                    .as(other)
                    .isInstanceOf(Refused.class)
                    .hasMessageContaining("No such container");
        }
    }

    // Harm: containers that are there count as none, and nobody ends them.
    @Test
    void whatCannotBeReadIsNeverTakenAsNoContainer() throws IOException {
        records.put(record(ID, "db"));
        final Path file = folder.resolve(ID + ".json");
        final String good = Files.readString(file);
        for (final String bad :
                List.of(
                        "",
                        "{}",
                        good.substring(0, good.length() / 2),
                        good.replace("STARTED", "OTHER"),
                        good.replace(ID, "34ab".repeat(16)),
                        good.replace("\"created\"", "\"more\":1,\"created\""))) {
            Files.writeString(file, bad);
            assertThatThrownBy(() -> ContainerRecords.open(folder))
                    .as(bad)
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> ContainerRecords.open(directory.resolve("none")))
                .isInstanceOf(IOException.class);
    }

    private static NetworkRecord network(final String id, final String name) {
        return new NetworkRecord(
                new Engine.Network(
                        id,
                        "beside-0123456789ab-0123456789abcdef",
                        "por0123456789ab",
                        List.of("10.89.0.1", "fd00::1")),
                name,
                Map.of("a", ""),
                17,
                false);
    }

    @Test
    void aNetworkLiesBesideTheContainersAndIsFoundAsTheyAre() throws IOException {
        records.put(record(ID, "db"));
        records.networks().put(network(NETWORK, "net"));
        records.networks().put(network("99ce".repeat(16), "other"));

        final ContainerRecords read = ContainerRecords.open(folder);

        assertThat(read.all()).as("the containers alone").isEqualTo(List.of(record(ID, "db")));
        assertThat(read.networks().find(NETWORK)).isEqualTo(network(NETWORK, "net"));
        assertThat(read.networks().find("net").id()).isEqualTo(NETWORK);
        assertThat(read.networks().find("99cd").id()).isEqualTo(NETWORK);
        assertThatThrownBy(() -> read.networks().find("99"))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("more than one");
        for (final String other : List.of("", "ne", "/net", "podman", ID)) {
            assertThatThrownBy(() -> read.networks().find(other))
                    .as(other)
                    .isInstanceOf(Refused.class)
                    .hasMessageContaining("No such network");
        }
    }

    // Harm: a record somebody changed has podman or nft told of a network that is not Porelo's.
    @Test
    void aNetworkOfAnotherFormIsNoRecord() throws IOException {
        records.networks().put(network(NETWORK, "net"));
        final Path file = folder.resolve("network-" + NETWORK + ".json");
        final String good = Files.readString(file);
        for (final String bad :
                List.of(
                        "{}",
                        good.replace("por0123456789ab", "eth0"),
                        good.replace("beside-0123456789ab-0123456789abcdef", "podman"),
                        good.replace(NETWORK, "99ce".repeat(16)),
                        good.replace("\"created\"", "\"more\":1,\"created\""))) {
            Files.writeString(file, bad);
            assertThatThrownBy(() -> ContainerRecords.open(folder))
                    .as(bad)
                    .isInstanceOf(IOException.class);
        }
    }

    @Test
    void aRemovalThatWasCutOffIsFinishedAtTheNextReading() throws IOException {
        records.put(record(ID, "db").with(ContainerState.REMOVED));
        records.networks().put(network(NETWORK, "net").gone());

        final ContainerRecords read = ContainerRecords.open(folder);
        assertThat(read.all()).isEmpty();
        assertThat(read.networks().all()).isEmpty();
        assertThat(folder.resolve("network-" + NETWORK + ".json")).doesNotExist();
        assertThat(folder.resolve(ID + ".json")).doesNotExist();
    }
}
