package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.app.taskstate.ClaimFile.Stage;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests for {@link StateScan}, what an actual task name has left on this machine. */
class StateScanTest {

    private static final String NAME = "porelo-web-x";

    @TempDir Path dir;

    private StateScan scan() {
        return new StateScan(
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin")));
    }

    private static Claim claim(final String id) {
        return new Claim("web", "x", NAME, "first", Stage.RESERVED, id, 0, "");
    }

    /** Every index into the state paths, so that each one is tried on its own. */
    static IntStream everyStatePath() {
        return IntStream.range(0, 17);
    }

    @Test
    void theStatePathsAreTheSeventeenATaskMayLeave() {
        assertThat(scan().statePaths(NAME)).hasSize(17).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @MethodSource("everyStatePath")
    void aLinkInAnyStatePathIsRefused(final int index) throws IOException {
        final StateScan scan = scan();
        final Path path = scan.statePaths(NAME).get(index);
        Files.createDirectories(path.getParent());
        Files.createSymbolicLink(path, dir.resolve("elsewhere"));

        assertThatThrownBy(() -> scan.rejectLinks(claim("")))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> assertThat(taken.ownerProject).isEqualTo("web"));
    }

    @Test
    void noStateAtAllIsFreeAndHasNoLinks() throws IOException {
        final StateScan scan = scan();

        scan.rejectLinks(claim(""));
        assertThat(scan.retainedBy(NAME)).isNull();
    }

    @ParameterizedTest
    @MethodSource("everyStatePath")
    void anAbsentNamespaceIsNoProofOfAFreeOne(final int index) throws IOException {
        final StateScan scan = scan();
        final Path path = scan.statePaths(NAME).get(index);
        Files.createDirectories(path.getParent());
        Files.writeString(path, "left");

        assertThat(scan.retainedBy(NAME))
                .as("only " + path.getFileName() + " is there")
                .isEqualTo(new StateScan.Retained(path, StateScan.Hold.OWNERLESS));
    }

    @Test
    void aTransportRecordNamingTheTaskKeepsItsStateUnnamedAndOneNotReadingIsNamed()
            throws IOException {
        final StateScan scan = scan();
        final Path addresses =
                Files.createDirectories(dir.resolve("state/transport/scheme/addresses/web"));
        Files.writeString(addresses.resolve("other.json"), "{\"porelo-web-y\":\"a\"}");

        assertThat(scan.retainedBy(NAME)).as("another task's record").isNull();
        Files.writeString(addresses.resolve("named.json"), "{\"" + NAME + "\":\"a\"}");
        assertThat(scan.retainedBy(NAME))
                .as("a record naming it")
                .isEqualTo(new StateScan.Retained(null, StateScan.Hold.OWNERLESS));
        Files.writeString(addresses.resolve("named.json"), "[]");
        assertThat(scan.retainedBy(NAME))
                .as("a record that is no map")
                .isEqualTo(
                        new StateScan.Retained(
                                addresses.resolve("named.json"), StateScan.Hold.UNRECOGNIZED));
        Files.writeString(addresses.resolve("named.json"), "{");
        assertThat(scan.retainedBy(NAME))
                .as("a record that does not parse is named, not thrown")
                .isEqualTo(
                        new StateScan.Retained(
                                addresses.resolve("named.json"), StateScan.Hold.UNRECOGNIZED));
    }

    @Test
    void aTaskStatePathComesBeforeTheTransportRecords() throws IOException {
        final StateScan scan = scan();
        final Path old = dir.resolve("state/transport/scheme/addresses/web.json");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "{}");
        final Path mailbox = scan.statePaths(NAME).get(2);
        Files.createDirectories(mailbox);

        assertThat(scan.retainedBy(NAME))
                .isEqualTo(new StateScan.Retained(mailbox, StateScan.Hold.OWNERLESS));
    }

    @Test
    void aTaskAConversationStillListsKeepsItsNameThoughItHasNoAddressThere() throws IOException {
        // Handed to a new task, the name would carry the former one's account in the conversation.
        final StateScan scan = scan();
        final Path enrolled =
                Files.createDirectories(dir.resolve("state/transport/scheme/enrolled/web"));
        Files.writeString(enrolled.resolve("plan-1.json"), "{\"" + NAME + "\":\"" + NAME + "\"}");

        assertThat(scan.retainedBy(NAME))
                .isEqualTo(new StateScan.Retained(null, StateScan.Hold.OWNERLESS));
    }

    @Test
    void aVaultEntryIsTheTasksByItsScopeAlone() {
        assertThat(StateScan.scope(VaultNames.TASK_PREFIX + NAME + "/key", NAME)).isTrue();
        assertThat(StateScan.scope(VaultNames.TASK_PREFIX + NAME + "-other/key", NAME)).isFalse();
        assertThat(StateScan.scope(VaultNames.TRANSPORT_PREFIX + "scheme/task/" + NAME, NAME))
                .isTrue();
        assertThat(StateScan.scope(VaultNames.TRANSPORT_PREFIX + "scheme/person/" + NAME, NAME))
                .isFalse();
    }

    @Test
    void bothFoldersMustRecordTheSameIdAsTheClaim() throws IOException {
        final StateScan scan = scan();
        final Path state = scan.statePaths(NAME).get(0);
        final Path record = scan.statePaths(NAME).get(1);

        assertThat(scan.recorded(claim(""))).as("no folder records one").isNull();
        Files.createDirectories(state);
        Files.writeString(state.resolve(Sidecar.RECORDED_ID), "0123456789ab\n");
        assertThat(scan.recorded(claim(""))).isEqualTo("0123456789ab");
        assertThatThrownBy(() -> scan.recorded(claim("ba9876543210")))
                .as("a claim naming another id")
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
        Files.createDirectories(record);
        Files.writeString(record.resolve(Sidecar.RECORDED_ID), "0123456789ab\n");
        assertThat(scan.recorded(claim("0123456789ab")))
                .as("both folders record the claim's id")
                .isEqualTo("0123456789ab");
        Files.writeString(record.resolve(Sidecar.RECORDED_ID), "ba9876543210\n");
        assertThatThrownBy(() -> scan.recorded(claim("")))
                .as("the folders disagree")
                .isInstanceOf(TaskReservations.ContainerNameTaken.class);
    }
}
