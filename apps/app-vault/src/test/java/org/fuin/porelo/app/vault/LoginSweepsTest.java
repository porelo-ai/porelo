package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import org.fuin.porelo.app.account.FileLocks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class LoginSweepsTest {

    private Path copy(Path base, String name, boolean old) throws Exception {
        final Path directory = Files.createDirectory(base.resolve(name));
        Files.writeString(directory.resolve("token"), "fake-token");
        Files.createFile(directory.resolve(LoginSweeps.HELD));
        if (old) {
            Files.setLastModifiedTime(
                    directory, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        }
        return directory;
    }

    private void sweep(Path base) {
        LoginSweeps.sweepLeftoverCopies(base, new PrintWriter(new StringWriter()));
    }

    @Test
    void deletesOnlyASettledCopyWithAFreeLock(@TempDir Path base) throws Exception {
        final Path free = copy(base, "porelo-login-11", true);
        final Path fresh = copy(base, "porelo-login-22", false);
        final Path held = copy(base, "porelo-login-33", true);
        final Path unmarked = Files.createDirectory(base.resolve("porelo-login-44"));
        Files.writeString(unmarked.resolve("token"), "fake-token");
        Files.setLastModifiedTime(
                unmarked, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
        final Path oldName = copy(base, "porelo-login-watch55", true);

        FileLocks.holding(
                held.resolve(LoginSweeps.HELD),
                () -> {
                    sweep(base);
                    assertThat(held).exists();
                    return true;
                });

        assertThat(free).doesNotExist();
        assertThat(fresh).exists();
        assertThat(unmarked).exists();
        assertThat(oldName).exists();
        sweep(base);
        assertThat(held).as("the same copy once its lock is free").doesNotExist();
    }

    @Test
    void sparesALinkAndItsTarget(@TempDir Path base) throws Exception {
        final Path target = copy(base, "unrelated", true);
        final Path link = Files.createSymbolicLink(base.resolve("porelo-login-66"), target);

        sweep(base);

        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(target.resolve("token")).hasContent("fake-token");
    }

    @Test
    void sparesACopyWhoseOwnerIsNotTheAccount(@TempDir Path base) throws Exception {
        final Path other = copy(base, "porelo-login-77", true);
        final String account = System.getProperty("user.name");
        // The owner on disk stays real; the sweep's account is different, without requiring root.
        System.setProperty("user.name", Files.getOwner(other).getName() + "-other");
        try {
            sweep(base);
        } finally {
            if (account == null) System.clearProperty("user.name");
            else System.setProperty("user.name", account);
        }

        assertThat(other.resolve("token")).hasContent("fake-token");
    }
}
