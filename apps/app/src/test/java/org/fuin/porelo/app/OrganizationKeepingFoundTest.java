package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.fuin.porelo.app.gate.ScannerImportWorker;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.gittree.GitTreeKeeping;
import org.junit.jupiter.api.Test;

/**
 * Harm guarded: the program composed without its organization adapter, or with a second one, so
 * that a command finds none or another than the Git adapter at the moment it lends credentials.
 */
class OrganizationKeepingFoundTest {

    private final ByteArrayOutputStream said = new ByteArrayOutputStream();

    private final PrintStream err = new PrintStream(said, true, StandardCharsets.UTF_8);

    private String said() {
        return said.toString(StandardCharsets.UTF_8);
    }

    @Test
    void the_program_is_composed_with_the_git_adapter_alone() {
        assertThat(OrganizationKeeping.found()).isInstanceOf(GitTreeKeeping.class);
    }

    @Test
    void the_start_check_lets_the_program_run() {
        assertThat(PoreloCli.refusedStart(new String[] {"org"}, OrganizationKeeping::found, err))
                .isZero();
        assertThat(said()).isEmpty();
    }

    @Test
    void a_program_built_with_no_adapter_refuses_at_start() {
        assertThat(
                        PoreloCli.refusedStart(
                                new String[] {"org"},
                                () -> OrganizationKeeping.one(List.of()),
                                err))
                .isEqualTo(70);

        assertThat(said())
                .startsWith("porelo: ")
                .contains("no organization adapter")
                .endsWith(System.lineSeparator());
    }

    @Test
    void a_program_built_with_two_adapters_refuses_at_start_naming_them() {
        final List<OrganizationKeeping> two = List.of(new GitTreeKeeping(), new GitTreeKeeping());

        assertThat(
                        PoreloCli.refusedStart(
                                new String[] {"org"}, () -> OrganizationKeeping.one(two), err))
                .isEqualTo(70);

        assertThat(said())
                .startsWith("porelo: ")
                .contains("2 organization adapters")
                .contains(GitTreeKeeping.class.getName());
    }

    @Test
    void the_scanner_worker_starts_without_asking_for_the_adapter() {
        assertThat(
                        PoreloCli.refusedStart(
                                new String[] {ScannerImportWorker.MODE},
                                () -> OrganizationKeeping.one(List.of()),
                                err))
                .isZero();
        assertThat(said()).isEmpty();
    }
}
