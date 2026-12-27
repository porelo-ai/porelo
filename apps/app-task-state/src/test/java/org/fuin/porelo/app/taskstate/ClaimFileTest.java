package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.app.taskstate.ClaimFile.Stage;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link ClaimFile}, the file an actual task name's claim is kept in: what is written is
 * read back, and nothing else is read as a claim.
 */
// The umask is the process's: no other test may make a file while the mode test runs.
@Isolated
class ClaimFileTest {

    private static final String NAME = "porelo-web-x";

    @TempDir Path dir;

    private ClaimFile claims() {
        return new ClaimFile(
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin")));
    }

    private static Claim reserved() {
        return new Claim("web", "x", NAME, "first", Stage.RESERVED, "", 0, "");
    }

    @Test
    void aWrittenClaimReadsBackAsItWasWritten() throws IOException {
        final ClaimFile claims = claims();
        final Claim created =
                new Claim(
                        "web",
                        "x",
                        NAME,
                        "first",
                        Stage.CREATED,
                        "0123456789ab",
                        42,
                        "2026-01-01T00:00:00Z");

        claims.write(reserved(), false);
        claims.write(created, true);

        assertThat(claims.required(NAME)).isEqualTo(created);
        assertThat(claims.claimed(name -> true)).containsExactly(NAME);
        assertThat(claims.claimKey(NAME))
                .as("the key a thread's leases are kept under")
                .isEqualTo(claims.claim(NAME).toAbsolutePath().normalize());
    }

    @Test
    void theFileIsVersionOneWithEveryFieldAsText() throws IOException {
        final ClaimFile claims = claims();
        claims.write(reserved(), false);

        assertThat(Files.readString(claims.claim(NAME)))
                .isEqualTo(
                        "{\"version\":1,\"project\":\"web\",\"task\":\"x\",\"container\":\""
                                + NAME
                                + "\",\"attempt\":\"first\",\"stage\":\"RESERVED\",\"id\":\"\","
                                + "\"pid\":\"0\",\"started\":\"\"}\n");
    }

    @Test
    void aSecondClaimOfAFreshNameIsRefusedAndReplacingNeedsOne() throws IOException {
        final ClaimFile claims = claims();

        assertThatThrownBy(() -> claims.write(reserved(), true))
                .as("a replacement where no claim is")
                .isInstanceOf(NoSuchFileException.class);
        claims.write(reserved(), false);
        assertThatThrownBy(() -> claims.write(reserved(), false))
                .as("a fresh claim where one is")
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        try (var files = Files.list(claims.claim(NAME).getParent())) {
            assertThat(files.map(file -> file.getFileName().toString()).toList())
                    .as("no temporary file is left")
                    .containsExactly(NAME + ".json");
        }
    }

    @Test
    void aLinkIsNoClaim() throws IOException {
        final ClaimFile claims = claims();
        claims.write(reserved(), false);
        final Path real = dir.resolve("real.json");
        Files.move(claims.claim(NAME), real);
        Files.createSymbolicLink(claims.claim(NAME), real);

        assertThatThrownBy(() -> claims.required(NAME))
                .isInstanceOf(IOException.class)
                .hasMessage("Invalid task claim: " + NAME);
        assertThat(claims.known(NAME)).isNull();
    }

    @Test
    void aFileOverTheLimitIsNoClaim() throws IOException {
        final ClaimFile claims = claims();
        claims.write(reserved(), false);
        final String text = Files.readString(claims.claim(NAME));
        Files.writeString(
                claims.claim(NAME),
                text.strip() + " ".repeat(ClaimFile.MOST_BYTES - text.strip().length() + 1));

        assertThat(Files.size(claims.claim(NAME))).isEqualTo(ClaimFile.MOST_BYTES + 1L);
        assertThatThrownBy(() -> claims.required(NAME))
                .isInstanceOf(IOException.class)
                .hasMessage("Invalid task claim: " + NAME);
    }

    @Test
    void aClaimAtTheLimitStillReads() throws IOException {
        final ClaimFile claims = claims();
        claims.write(reserved(), false);
        final String text = Files.readString(claims.claim(NAME)).strip();
        Files.writeString(
                claims.claim(NAME), text + " ".repeat(ClaimFile.MOST_BYTES - text.length()));

        assertThat(claims.required(NAME)).isEqualTo(reserved());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"container\":\"porelo-web-y\"",
                "\"stage\":\"CREATED\"",
                "\"pid\":\"-1\"",
                "\"id\":\"NOT-HEX\"",
                "\"attempt\":\" \""
            })
    void aContradictoryClaimIsRefusedInOneMessage(final String field) throws IOException {
        final ClaimFile claims = claims();
        claims.write(reserved(), false);
        final String key = field.substring(0, field.indexOf(':') + 1);
        final String text = Files.readString(claims.claim(NAME));
        final int start = text.indexOf(key);
        final int end = text.indexOf("\"", start + key.length() + 1) + 1;
        Files.writeString(
                claims.claim(NAME), text.substring(0, start) + field + text.substring(end));

        assertThatThrownBy(() -> claims.required(NAME))
                .isInstanceOf(IOException.class)
                .hasMessage("Contradictory task claim: " + NAME);
    }

    @Test
    void anUnreadableClaimIsTakenWithoutAnOwnerAndAnAbsentOneIsNone() throws IOException {
        final ClaimFile claims = claims();

        assertThat(claims.read(NAME, "web", "x")).as("no claim").isNull();
        Files.createDirectories(claims.claim(NAME).getParent());
        Files.writeString(claims.claim(NAME), "{\"version\":2}");

        assertThatThrownBy(() -> claims.read(NAME, "web", "x"))
                .isInstanceOfSatisfying(
                        TaskReservations.ContainerNameTaken.class,
                        taken -> {
                            assertThat(taken.ownerProject).isNull();
                            assertThat(taken.ownerTask).isNull();
                        });
    }

    @Test
    void aNameThatIsNoActualTaskNameIsRefusedBeforeAnyPath() {
        assertThatThrownBy(() -> claims().claim("../escape"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid actual task name");
    }

    @ParameterizedTest(name = "umask {0}")
    @ValueSource(ints = {0000, 0002, 0022})
    void theClaimIsTheOwnersAloneWhateverTheUmask(final int umask) throws Exception {
        final ClaimFile claims = claims();
        Umask.under(umask, () -> claims.write(reserved(), false));

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(claims.claim(NAME))))
                .isEqualTo("rw-------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(claims.claim(NAME).getParent())))
                .isEqualTo("rwx------");
    }

    @Test
    void aClaimedBranchReadsBackAndStaysWhenAnotherProcessTakesTheClaimOver() throws IOException {
        final ClaimFile claims = claims();
        final Claim claimed =
                reserved()
                        .on(
                                new ClaimFile.Branch(
                                        "shop", "porelo/x", "https://forge.example/uc/shop.git"));
        claims.write(claimed, false);

        assertThat(claims.required(NAME)).isEqualTo(claimed);
        assertThat(claimed.held(0, "").branch()).isEqualTo(claimed.branch());
        final Path file = claims.claim(NAME);
        Files.writeString(file, Files.readString(file).replace("\"repository\":\"shop\",", ""));
        assertThatThrownBy(() -> claims.required(NAME))
                .as("a branch of no repository")
                .isInstanceOf(IOException.class);
    }
}
