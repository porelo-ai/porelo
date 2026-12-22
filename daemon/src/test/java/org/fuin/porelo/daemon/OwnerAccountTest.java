package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.SocketPeer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The owner's login, named by the owner of the daemon's socket directory. */
class OwnerAccountTest {

    @TempDir Path dir;

    @Test
    void theOwnerIsNamedAsTheSystemNamesTheSocketDirectorysOwner() throws IOException {
        final Path socket = dir.resolve("porelo").resolve("porelod.sock");

        // Not made yet, as at a first start: the directory above it names the owner.
        assertThat(OwnerAccount.of(socket, SocketPeer.ownUid()))
                .isEqualTo(new Caller.Owner(Files.getOwner(dir).getName()));
        Files.createDirectory(socket.getParent());
        assertThat(OwnerAccount.of(socket, SocketPeer.ownUid()))
                .isEqualTo(new Caller.Owner(Files.getOwner(socket.getParent()).getName()));
    }

    @Test
    void aDirectoryOfAnotherUidStopsTheStart() {
        assertThatThrownBy(() -> OwnerAccount.of(dir.resolve("d.sock"), SocketPeer.ownUid() + 1))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("is not this uid's");
    }

    @Test
    void aSymlinkedSocketDirectoryStopsTheStart() throws IOException {
        final Path real = Files.createDirectory(dir.resolve("real"));
        final Path link = Files.createSymbolicLink(dir.resolve("porelo"), real);

        assertThatThrownBy(() -> OwnerAccount.of(link.resolve("porelod.sock"), SocketPeer.ownUid()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("is a link");
    }

    @Test
    void aUidTheSystemNamesOnlyByItsNumberStopsTheStart() throws IOException {
        assertThatThrownBy(() -> OwnerAccount.named("1234", 1234))
                .isInstanceOf(IOException.class)
                .hasMessage("The system holds no login for uid 1234");
        assertThatThrownBy(() -> OwnerAccount.named(" ", 1234)).isInstanceOf(IOException.class);
        assertThat(OwnerAccount.named("person", 1234)).isEqualTo(new Caller.Owner("person"));
    }
}
