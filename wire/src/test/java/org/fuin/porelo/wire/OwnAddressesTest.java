package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link OwnAddresses}: an address wrongly taken for the task's own is never counted. */
class OwnAddressesTest {

    /** As a container on a user-mode network shows it, the main table and the local one alike. */
    private static final String TABLE =
            """
            Main:
              +-- 0.0.0.0/0 3 0 5
                 |-- 0.0.0.0
                    /0 universe UNICAST
                 +-- 192.168.122.0/24 2 0 2
                    |-- 192.168.122.0
                       /24 link UNICAST
            Local:
              +-- 0.0.0.0/0 3 0 5
                 +-- 127.0.0.0/8 2 0 2
                    +-- 127.0.0.0/31 1 0 0
                       |-- 127.0.0.0
                          /8 host LOCAL
                       |-- 127.0.0.1
                          /32 host LOCAL
                    |-- 127.255.255.255
                       /32 link BROADCAST
                 +-- 192.168.122.0/24 2 0 2
                    |-- 192.168.122.1
                       /32 link UNICAST
                    |-- 192.168.122.55
                       /32 host LOCAL
                    |-- 192.168.122.255
                       /32 link BROADCAST
            """;

    @Test
    void onlyAnAddressTheKernelCallsLocalIsTheNetworksOwn() {
        assertThat(OwnAddresses.of(TABLE)).containsExactlyInAnyOrder("127.0.0.1", "192.168.122.55");
        assertThat(OwnAddresses.of("")).isEmpty();
    }

    @Test
    void theRecordIsTheAccountsOwnAndGoneOnceForgotten(@TempDir final Path state) throws Exception {
        OwnAddresses.write(state, Set.of("192.168.122.55", "127.0.0.1"));

        assertThat(OwnAddresses.read(state))
                .containsExactlyInAnyOrder("127.0.0.1", "192.168.122.55");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(state.resolve(OwnAddresses.FILE))))
                .isEqualTo("rw-------");

        OwnAddresses.write(state, Set.of());
        assertThat(OwnAddresses.read(state)).isEmpty();

        OwnAddresses.forget(state);
        assertThat(state).isEmptyDirectory();
        assertThat(OwnAddresses.read(state)).isEmpty();
    }
}
