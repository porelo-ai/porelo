package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Harm: another account of the computer reads what is the person's alone. */
@EnabledOnOs(value = OS.WINDOWS, disabledReason = "asks Windows itself")
class OwnerOnlyPathsOnWindowsTest {

    @TempDir private Path folder;

    @Test
    void aFileMadeForItsOwnerHoldsUntilAnotherAccountMayReadIt() throws IOException {
        final Path file = OwnerOnlyPaths.create(folder, "a-", ".b");
        Files.writeString(file, "text");
        assertThat(file).content().isEqualTo("text");
        assertThat(OwnerOnlyPaths.holds(file)).isTrue();
        assertThat(OwnerOnlyPaths.owned(file)).isTrue();
        assertThatThrownBy(() -> OwnerOnlyPaths.create(file))
                .isInstanceOf(FileAlreadyExistsException.class);

        // Every account that signs in, by its number, since its name follows Windows' language.
        icacls(file, "/grant", "*S-1-5-11:(R)");

        assertThat(OwnerOnlyPaths.holds(file)).isFalse();
    }

    @Test
    void anOrdinaryFolderDoesNotHoldUntilItIsClosed() throws IOException {
        final Path ordinary = Files.createDirectory(folder.resolve("ordinary"));
        icacls(ordinary, "/grant", "*S-1-5-11:(OI)(CI)(R)");
        assertThat(OwnerOnlyPaths.holds(ordinary)).isFalse();

        OwnerOnlyPaths.close(ordinary);

        assertThat(OwnerOnlyPaths.holds(ordinary)).isTrue();
        Files.writeString(ordinary.resolve("within"), "text");
        assertThat(ordinary.resolve("within")).content().isEqualTo("text");
    }

    private static void icacls(final Path file, final String... rest) {
        final java.util.List<String> words =
                new java.util.ArrayList<>(java.util.List.of("icacls.exe", file.toString()));
        words.addAll(java.util.List.of(rest));
        new ProcessCommandRunner(Duration.ofSeconds(30)).runOrFail(Command.of(words));
    }
}
