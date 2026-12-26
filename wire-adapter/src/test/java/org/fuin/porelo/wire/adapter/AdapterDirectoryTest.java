package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.HostSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link AdapterDirectory}. */
class AdapterDirectoryTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final Contract REVIEW = contract("review", "Review", 2, 0);

    private static final Contract BUILD = contract("build", "Build", 3, 0);

    @TempDir private Path temp;

    private static Contract contract(
            final String service, final String name, final int major, final int minor) {
        return new Contract(
                service, name, major, minor, List.of(new Function("read", true, 0, List.of("R"))));
    }

    private static String service(final Contract contract) {
        return "{\"name\":\""
                + contract.service()
                + "\",\"contract\":\""
                + contract.contract()
                + "\",\"version\":\""
                + contract.version()
                + "\",\"functions\":[\"read\"],\"credentialKinds\":[\"token\"]}";
    }

    private static String describing(final String name, final String... services) {
        return "{\"adapter\":\"" + name + "\",\"services\":[" + String.join(",", services) + "]}";
    }

    private Path install(final Path root, final String directory, final String answer)
            throws IOException {
        return script(root, directory, "cat <<'EOF'\n" + answer + "\nEOF\n");
    }

    /** An adapter that is the given script, in a directory only its owner may write. */
    private Path script(final Path root, final String directory, final String body)
            throws IOException {
        final Path folder = root.resolve(directory);
        Files.createDirectories(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        Files.writeString(file, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static int lines(final Path file) throws IOException {
        return Files.exists(file) ? Files.readAllLines(file).size() : 0;
    }

    @Test
    void an_adapter_with_two_services_is_found_for_each() throws IOException {
        final Path root = temp.resolve("adapters");
        install(root, "acme", describing("acme", service(REVIEW), service(BUILD)));
        final AdapterDirectory directory = new AdapterDirectory(List.of(root));

        assertThat(directory.serving("review", List.of(REVIEW), WAIT))
                .extracting(AdapterDirectory.Found::name)
                .containsExactly("acme");
        assertThat(directory.serving("build", List.of(BUILD), WAIT))
                .extracting(AdapterDirectory.Found::name)
                .containsExactly("acme");
        assertThat(directory.serving("transport", List.of(), WAIT)).isEmpty();
    }

    @Test
    void the_accounts_adapter_shadows_the_packaged_one_and_both_are_named() throws IOException {
        final Path mine = temp.resolve("mine");
        final Path packaged = temp.resolve("packaged");
        final Path ours = install(mine, "acme", describing("acme", service(REVIEW)));
        final Path theirs = install(packaged, "acme", describing("acme", service(REVIEW)));
        final AdapterDirectory directory = new AdapterDirectory(List.of(mine, packaged));

        assertThat(directory.executable("acme")).contains(ours);
        assertThat(directory.shadowed()).containsExactly(java.util.Map.entry(theirs, ours));
    }

    @Test
    void an_adapter_whose_describe_fails_is_listed_with_its_refusal() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path broken = install(root, "broken", "not json");

        final List<AdapterDirectory.Found> found =
                new AdapterDirectory(List.of(root)).serving("review", List.of(REVIEW), WAIT);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).usable()).isFalse();
        assertThat(found.get(0).refusal()).contains(broken.toString());
    }

    @Test
    void a_directory_named_otherwise_than_its_adapter_is_refused_by_name() throws IOException {
        final Path root = temp.resolve("adapters");
        install(root, "other", describing("acme", service(REVIEW)));

        final List<AdapterDirectory.Found> found = new AdapterDirectory(List.of(root)).all(WAIT);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).refusal()).contains("'acme'").contains("'other'");
    }

    @Test
    void a_service_Porelo_does_not_speak_refuses_only_that_service() throws IOException {
        final Path root = temp.resolve("adapters");
        final String newer = service(contract("build", "Build", 9, 0));
        install(root, "acme", describing("acme", service(REVIEW), newer));
        final AdapterDirectory directory = new AdapterDirectory(List.of(root));

        assertThat(directory.serving("review", List.of(REVIEW), WAIT).get(0).usable()).isTrue();
        assertThat(directory.serving("build", List.of(BUILD), WAIT).get(0).usable()).isFalse();
    }

    @Test
    void only_the_file_adapter_is_run_and_nothing_else_in_the_directory_is_read()
            throws IOException {
        final Path root = temp.resolve("adapters");
        install(root, "acme", describing("acme", service(REVIEW)));
        Files.createDirectories(root.resolve("acme/tree/deep"));
        Files.writeString(root.resolve("acme/bill.json"), "{");
        final Path stray = root.resolve("acme/other");
        Files.writeString(stray, "#!/bin/sh\nexit 1\n");

        assertThat(new AdapterDirectory(List.of(root)).serving("review", List.of(REVIEW), WAIT))
                .allMatch(AdapterDirectory.Found::usable);
    }

    @Test
    void a_program_left_flat_in_the_directory_is_not_an_adapter() throws IOException {
        final Path root = temp.resolve("adapters");
        Files.createDirectories(root);
        final Path flat = root.resolve("acme");
        Files.writeString(flat, "#!/bin/sh\n");
        Files.setPosixFilePermissions(flat, PosixFilePermissions.fromString("rwx------"));

        assertThat(new AdapterDirectory(List.of(root)).all(WAIT)).isEmpty();
    }

    @Test
    void an_unchanged_adapter_is_described_once_and_a_changed_one_again() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path log = temp.resolve("log");
        final String answer = describing("acme", service(REVIEW));
        final Path file =
                script(
                        root,
                        "acme",
                        "echo run >> '" + log + "'\ncat <<'EOF'\n" + answer + "\nEOF\n");
        final AdapterDirectory directory = new AdapterDirectory(List.of(root));

        directory.all(WAIT);
        directory.all(WAIT);
        assertThat(lines(log)).as("two asks of an unchanged file").isEqualTo(1);

        Files.writeString(file, Files.readString(file) + "# changed\n");
        directory.all(WAIT);
        assertThat(lines(log)).as("the file changed in size").isEqualTo(2);
    }

    @Test
    void an_adapter_is_started_with_only_the_chosen_environment() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path seen = temp.resolve("env");
        final String answer = describing("acme", service(REVIEW));
        script(root, "acme", "env > '" + seen + "'\ncat <<'EOF'\n" + answer + "\nEOF\n");

        assertThat(new AdapterDirectory(List.of(root)).all(WAIT))
                .allMatch(AdapterDirectory.Found::usable);

        final List<String> names =
                Files.readAllLines(seen).stream()
                        .map(line -> line.substring(0, Math.max(0, line.indexOf('='))))
                        .filter(name -> !List.of("PWD", "SHLVL", "_", "OLDPWD").contains(name))
                        .toList();
        assertThat(names)
                .as("nothing of the caller's outside the chosen list")
                .isSubsetOf(ChosenEnvironment.PASSED)
                .doesNotContain(
                        "JAVA_HOME", "SURE" + "FIRE_TEST_CLASS_PATH", "MAVEN_CMD_LINE_ARGS");
    }

    @Test
    void an_adapter_that_needs_the_home_describes_itself_as_with_every_verb() throws IOException {
        final Path root = temp.resolve("adapters");
        final String answer = describing("acme", service(REVIEW));
        script(root, "acme", "[ -n \"$HOME\" ] || exit 1\ncat <<'EOF'\n" + answer + "\nEOF\n");

        assertThat(new AdapterDirectory(List.of(root)).all(WAIT))
                .allMatch(AdapterDirectory.Found::usable);
    }

    @Test
    void a_describe_of_more_than_64_KiB_is_refused_saying_so() throws IOException {
        final Path root = temp.resolve("adapters");
        script(root, "big", "head -c 70000 /dev/zero | tr '\\0' 'x'\n");

        final List<AdapterDirectory.Found> found = new AdapterDirectory(List.of(root)).all(WAIT);

        assertThat(found.get(0).usable()).isFalse();
        assertThat(found.get(0).refusal()).contains("65536 bytes").contains("too large");
    }

    @Test
    void a_describe_that_takes_longer_than_its_bound_is_refused_saying_so() throws IOException {
        final Path root = temp.resolve("adapters");
        script(root, "slow", "sleep 30\n");

        final List<AdapterDirectory.Found> found =
                new AdapterDirectory(List.of(root)).all(Duration.ofSeconds(1));

        assertThat(found.get(0).usable()).isFalse();
        assertThat(found.get(0).refusal()).contains("did not describe itself within 1 seconds");
    }

    @Test
    void a_describe_that_failed_is_not_kept_so_the_next_ask_runs_it_again() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path ready = temp.resolve("ready");
        final String answer = describing("acme", service(REVIEW));
        script(
                root,
                "acme",
                "[ -e '" + ready + "' ] || exit 3\ncat <<'EOF'\n" + answer + "\nEOF\n");
        final AdapterDirectory directory = new AdapterDirectory(List.of(root));

        assertThat(directory.all(WAIT).get(0).usable()).isFalse();
        Files.writeString(ready, "");
        assertThat(directory.all(WAIT).get(0).usable()).as("the file is unchanged").isTrue();
    }

    @Test
    void an_adapter_that_is_not_executable_is_refused_and_still_shadows_the_packaged_one()
            throws IOException {
        final Path mine = temp.resolve("mine");
        final Path packaged = temp.resolve("packaged");
        final Path ours = install(mine, "acme", describing("acme", service(REVIEW)));
        Files.setPosixFilePermissions(ours, PosixFilePermissions.fromString("rw-------"));
        final Path theirs = install(packaged, "acme", describing("acme", service(REVIEW)));
        final AdapterDirectory directory = new AdapterDirectory(List.of(mine, packaged));

        final List<AdapterDirectory.Found> found = directory.all(WAIT);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).executable()).isEqualTo(ours);
        assertThat(found.get(0).refusal()).contains("not executable");
        assertThat(directory.shadowed()).containsExactly(java.util.Map.entry(theirs, ours));
        assertThat(directory.executable("acme")).isEmpty();
    }

    @Test
    void an_adapter_that_is_not_a_regular_file_is_refused() throws IOException {
        final Path root = temp.resolve("adapters");
        Files.createDirectories(root.resolve("acme/adapter"));

        final List<AdapterDirectory.Found> found = new AdapterDirectory(List.of(root)).all(WAIT);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).refusal()).contains("not a regular file");
    }

    @Test
    void
            an_adapter_or_its_directory_that_others_may_write_is_refused_and_one_its_group_may_write_is_taken()
                    throws IOException {
        final Path root = temp.resolve("adapters");
        final Path file =
                install(root, "filewritable", describing("filewritable", service(REVIEW)));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx---rwx"));
        final Path other = install(root, "dirwritable", describing("dirwritable", service(REVIEW)));
        Files.setPosixFilePermissions(
                other.getParent(), PosixFilePermissions.fromString("rwxr-xrwx"));
        install(root, "fine", describing("fine", service(REVIEW)));
        final Path grouped = install(root, "grouped", describing("grouped", service(REVIEW)));
        Files.setPosixFilePermissions(grouped, PosixFilePermissions.fromString("rwxrwx---"));
        Files.setPosixFilePermissions(
                grouped.getParent(), PosixFilePermissions.fromString("rwxrwx---"));

        final List<AdapterDirectory.Found> found = new AdapterDirectory(List.of(root)).all(WAIT);

        assertThat(found)
                .extracting(AdapterDirectory.Found::name, AdapterDirectory.Found::usable)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("dirwritable", false),
                        org.assertj.core.groups.Tuple.tuple("filewritable", false),
                        org.assertj.core.groups.Tuple.tuple("fine", true),
                        org.assertj.core.groups.Tuple.tuple("grouped", true));
        assertThat(found.get(0).refusal()).contains("writable by others");
        assertThat(found.get(1).refusal()).contains("writable by others");
    }

    @Test
    void a_link_to_an_adapter_inside_its_root_is_taken_and_one_leaving_it_is_refused()
            throws IOException {
        final Path root = temp.resolve("adapters");
        final Path outside =
                install(temp.resolve("elsewhere"), "real", describing("out", service(REVIEW)));
        final Path inside = install(root, "target", describing("link", service(REVIEW)));
        final Path outLink = root.resolve("out");
        Files.createDirectories(outLink);
        Files.setPosixFilePermissions(outLink, PosixFilePermissions.fromString("rwx------"));
        Files.createSymbolicLink(outLink.resolve("adapter"), outside);
        final Path inLink = root.resolve("link");
        Files.createDirectories(inLink);
        Files.setPosixFilePermissions(inLink, PosixFilePermissions.fromString("rwx------"));
        Files.createSymbolicLink(inLink.resolve("adapter"), inside);

        final List<AdapterDirectory.Found> found = new AdapterDirectory(List.of(root)).all(WAIT);

        assertThat(found)
                .extracting(AdapterDirectory.Found::name, AdapterDirectory.Found::usable)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("link", true),
                        org.assertj.core.groups.Tuple.tuple("out", false));
        assertThat(
                        found.stream()
                                .filter(each -> each.name().equals("out"))
                                .findFirst()
                                .get()
                                .refusal())
                .contains("leaves");
    }

    @Test
    void a_root_that_exists_and_cannot_be_listed_fails_loudly() throws IOException {
        final Path root = temp.resolve("adapters");
        Files.writeString(root, "a file where the directory belongs");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new AdapterDirectory(List.of(root)).all(WAIT))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .hasMessageContaining(root.toString());
    }

    /** A review contract at major 2, minor 2. */
    private static final Contract REVIEW_2_2 = contract("review", "Review", 2, 2);

    private static String serviceAtMinor(final int minor) {
        return service(contract("review", "Review", 2, minor));
    }

    @Test
    void an_adapter_one_minor_older_is_found_usable_and_one_minor_newer_refused_with_both_versions()
            throws IOException {
        final Path root = temp.resolve("adapters");
        install(root, "older", describing("older", serviceAtMinor(1)));
        install(root, "newer", describing("newer", serviceAtMinor(3)));
        install(root, "plain", describing("plain", service(REVIEW)));

        final List<AdapterDirectory.Found> found =
                new AdapterDirectory(List.of(root)).serving("review", List.of(REVIEW_2_2), WAIT);

        assertThat(found)
                .filteredOn(AdapterDirectory.Found::usable)
                .extracting(AdapterDirectory.Found::name)
                .containsExactlyInAnyOrder("older", "plain");
        assertThat(found)
                .filteredOn(each -> !each.usable())
                .singleElement()
                .satisfies(
                        refused ->
                                assertThat(refused.refusal())
                                        .contains(
                                                "describes Review 2.3; this Porelo serves Review 2.0"
                                                        + " to 2.2"));
    }

    // Harm: an adapter that is only asked what it is takes the machine's memory.
    @Test
    void an_adapter_describes_itself_under_a_bound_of_memory() throws IOException {
        final Path root = temp.resolve("adapters");
        script(
                root,
                "acme",
                "[ \"$(ulimit -d)\" = 1048576 ] || exit 3\ncat <<'EOF'\n"
                        + describing("acme", service(REVIEW))
                        + "\nEOF\n");

        assertThat(new AdapterDirectory(List.of(root)).serving("review", List.of(REVIEW), WAIT))
                .hasSize(1)
                .allMatch(AdapterDirectory.Found::usable);
    }

    // Harm: an adapter the account broke is replaced by a packaged one, and nothing says so.
    @Test
    void anAdapterWhoseDirectoryCannotBeReadIsRefusedAndShadowsThePackagedOne() throws IOException {
        final Path mine = temp.resolve("mine");
        final Path packaged = temp.resolve("packaged");
        final Path ours = install(mine, "acme", describing("acme", service(REVIEW)));
        install(packaged, "acme", describing("acme", service(REVIEW)));
        final AdapterDirectory directory = new AdapterDirectory(List.of(mine, packaged));
        Files.setPosixFilePermissions(
                ours.getParent(), PosixFilePermissions.fromString("rw-------"));

        final List<AdapterDirectory.Found> found;
        try {
            found = directory.all(WAIT);
            assertThat(directory.executable("acme")).isEmpty();
        } finally {
            Files.setPosixFilePermissions(
                    ours.getParent(), PosixFilePermissions.fromString("rwx------"));
        }

        assertThat(found).hasSize(1);
        assertThat(found.get(0).executable()).isEqualTo(ours);
        assertThat(found.get(0).refusal()).contains("cannot be read");
    }

    // Harm: an adapter others could have changed is replaced by a packaged one, and nothing says
    // so.
    @Test
    void anAdapterOthersMayWriteIsRefusedAndShadowsThePackagedOne() throws IOException {
        final Path mine = temp.resolve("mine");
        final Path packaged = temp.resolve("packaged");
        final Path ours = install(mine, "acme", describing("acme", service(REVIEW)));
        install(packaged, "acme", describing("acme", service(REVIEW)));
        Files.setPosixFilePermissions(ours, PosixFilePermissions.fromString("rwx---rwx"));

        final List<AdapterDirectory.Found> found =
                new AdapterDirectory(List.of(mine, packaged)).all(WAIT);

        assertThat(found).hasSize(1);
        assertThat(found.get(0).executable()).isEqualTo(ours);
        assertThat(found.get(0).refusal()).contains("writable by others");
    }

    // Harm: a program that somebody else could have changed is run and given a token.
    @Test
    void anAdapterTheRuleOfItsSystemRefusesIsNotRun() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path ran = temp.resolve("ran");
        script(root, "acme", "touch '" + ran + "'\n");

        final List<AdapterDirectory.Found> found =
                new AdapterDirectory(
                                List.of(root), HostSystem.MACOS, file -> "others may write " + file)
                        .all(WAIT);

        assertThat(found.get(0).refusal()).contains("others may write");
        assertThat(ran).doesNotExist();
    }

    @Test
    void windowsRunsTheFileWithItsEndingAlone() throws IOException {
        final Path root = temp.resolve("adapters");
        final Path file = install(root, "acme", describing("acme", service(REVIEW)));
        final AdapterDirectory directory =
                new AdapterDirectory(List.of(root), HostSystem.WINDOWS, each -> null);
        assertThat(directory.executable("acme")).as("without the ending").isEmpty();

        final Path program = Files.move(file, file.resolveSibling("adapter.exe"));

        assertThat(directory.executable("acme")).contains(program);
    }

    @Test
    void theSecondPlaceIsBesideTheRunningProgramThatALinkLeadsTo() throws IOException {
        final Path program = Files.createDirectories(temp.resolve("app")).resolve("porelo-client");
        Files.writeString(program, "");
        final Path link = Files.createSymbolicLink(temp.resolve("link"), program);

        assertThat(AdapterDirectory.packaged(HostSystem.MACOS, () -> Optional.of(link.toString())))
                .isEqualTo(program.toRealPath().resolveSibling("adapters"));
        assertThat(AdapterDirectory.packaged(HostSystem.LINUX, Optional::empty))
                .isEqualTo(AdapterDirectory.PACKAGED);
    }

    // Harm: a downloaded app, which macOS starts through a link above it, has no adapter at all.
    @Test
    void aProgramStartedThroughALinkAboveItFindsItsAdaptersAndNoLinkedOne() throws IOException {
        final Path app = Files.createDirectories(temp.toRealPath().resolve("real").resolve("app"));
        Files.writeString(app.resolve("porelo-client"), "");
        final Path adapters = app.resolve("adapters");
        final Path adapter = install(adapters, "acme", describing("acme", service(REVIEW)));
        final Path elsewhere = temp.toRealPath().resolve("elsewhere");
        install(elsewhere, "linked", describing("linked", service(REVIEW)));
        Files.createSymbolicLink(adapters.resolve("linked"), elsewhere.resolve("linked"));
        final Path above =
                Files.createSymbolicLink(temp.resolve("above"), app.getParent())
                        .resolve("app")
                        .resolve("porelo-client");
        // The rule of these systems takes a program by its own path alone.
        final AdapterDirectory directory =
                new AdapterDirectory(
                        List.of(
                                AdapterDirectory.packaged(
                                        HostSystem.MACOS, () -> Optional.of(above.toString()))),
                        HostSystem.MACOS,
                        file -> {
                            try {
                                return file.toRealPath().equals(file) ? null : file + " is a link";
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });

        assertThat(directory.executable("acme")).contains(adapter);
        assertThat(directory.executable("linked")).isEmpty();
        assertThat(directory.all(WAIT))
                .extracting(AdapterDirectory.Found::usable)
                .containsExactly(true, false);
    }

    @Test
    void theAccountsOwnPlaceFollowsItsSystem() {
        final Path home = Path.of("/home/person");
        final java.util.Map<String, String> set =
                java.util.Map.of("LOCALAPPDATA", "/local", "XDG_DATA_HOME", "/data");

        assertThat(AdapterDirectory.dataHome(HostSystem.WINDOWS, set::get, home))
                .isEqualTo(Path.of("/local/porelo"));
        assertThat(AdapterDirectory.dataHome(HostSystem.WINDOWS, name -> null, home))
                .isEqualTo(home.resolve("AppData/Local/porelo"));
        assertThat(AdapterDirectory.dataHome(HostSystem.MACOS, name -> null, home))
                .isEqualTo(home.resolve(".local/share/porelo"));
    }
}
