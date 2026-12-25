package org.fuin.porelo.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests for {@link EgressInterfaces}: an interface left out is a way past the firewall. */
class EgressInterfacesTest {

    /** The kernel's table with a row for each name. */
    private static String table(final String... names) {
        final StringBuilder table =
                new StringBuilder(
                        "Inter-|   Receive                |  Transmit\n"
                                + " face |bytes    packets errs |bytes    packets errs\n");
        for (final String name : names) {
            table.append("  ")
                    .append(name)
                    .append(":       0       0    0       70       1    0\n");
        }
        return table.toString();
    }

    @Test
    void namesEveryInterfaceButTheLoopbackSorted() throws IOException {
        assertThat(EgressInterfaces.of(table("wlp1s0", "lo", "eth0.7", "enp0s3")))
                .as("each is a way out of the task")
                .containsExactly("enp0s3", "eth0.7", "wlp1s0");
    }

    @Test
    void aNamespaceWithNothingButItsLoopbackIsRefused() {
        assertThatThrownBy(() -> EgressInterfaces.of(table("lo")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no network interface but its loopback");
        assertThatThrownBy(() -> EgressInterfaces.of(""))
                .as("a table that could not be read is not one without interfaces to hold")
                .isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "lo:1",
                "eth0:1",
                "a\"b",
                "eth0;",
                "eth*",
                "a b",
                "abcdefghijklmnop",
                "eth\u00e9",
                ""
            })
    void aNameARulesetMayNotCarryIsRefusedWhereverItComesFrom(
            final String name, @TempDir final Path state) throws IOException {
        assertThatThrownBy(() -> EgressInterfaces.of(table("eth0", name)))
                .as("read in the task's namespace")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("may not carry");
        Files.writeString(state.resolve(EgressInterfaces.FILE), "eth0\n" + name + "\n");
        assertThatThrownBy(() -> EgressInterfaces.read(state))
                .as("read from the record")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("may not carry");
    }

    @Test
    void whatWasRecordedIsReadBackAndIsTheAccountsAlone(@TempDir final Path state)
            throws IOException {
        EgressInterfaces.write(state, List.of("eth0", "wg0"));
        EgressInterfaces.write(state, List.of("enp0s3", "eth0"));

        assertThat(EgressInterfaces.read(state)).containsExactly("enp0s3", "eth0");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(
                                        state.resolve(EgressInterfaces.FILE))))
                .isEqualTo("rw-------");
    }

    @Test
    void aRecordThatIsMissingEmptyOrNamesOneTwiceIsRefused(@TempDir final Path state)
            throws IOException {
        assertThatThrownBy(() -> EgressInterfaces.read(state)).isInstanceOf(IOException.class);
        for (final String record : List.of("", "\n", "eth0\neth0\n")) {
            Files.writeString(state.resolve(EgressInterfaces.FILE), record);
            assertThatThrownBy(() -> EgressInterfaces.read(state))
                    .as("'%s' says not which interfaces the rules stand on", record)
                    .isInstanceOf(IOException.class);
        }
    }

    @Test
    void fillsTheNamesInWhereTheRulesetNamesTheirPlace() throws IOException {
        assertThat(EgressInterfaces.filled("devices = { @INTERFACES@ }", List.of("eth0", "wg0")))
                .isEqualTo("devices = { \"eth0\", \"wg0\" }");
    }

    @ParameterizedTest
    @ValueSource(strings = {"table inet porelo {}", "@INTERFACES@ @INTERFACES@"})
    void aRulesetWithoutOnePlaceForTheNamesIsRefused(final String ruleset) {
        assertThatThrownBy(() -> EgressInterfaces.filled(ruleset, List.of("eth0")))
                .as("loaded, it would stand on no interface of the task")
                .isInstanceOf(IOException.class);
    }
}
