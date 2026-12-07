package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.build.api.BuildReaderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How an installed adapter's {@code describe} mode is read: bounded in time and in size. */
class ForgeAdaptersTest {

    private static final Duration WAIT = Duration.ofSeconds(2);

    @TempDir Path dir;

    private ForgeAdapters adapters() {
        return new ForgeAdapters(List.of(dir));
    }

    private void script(final String name, final String body) throws IOException {
        final Path folder = Files.createDirectories(dir.resolve(name));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void anAdapterThatNeverClosesItsOutputIsGivenUpOnAtTheWait() throws IOException {
        script("silent", "sleep 30");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> adapters().describe("silent", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("did not describe itself within");
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void aChildHoldingTheOutputAfterTheAdapterEndedIsGivenUpOnAndEnded() throws Exception {
        final Path pidFile = dir.resolve("child.pid");
        script("forking", "(sleep 30 & echo $! > '" + pidFile + "')");
        final long started = System.nanoTime();

        assertThatThrownBy(() -> adapters().describe("forking", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("did not describe itself within");
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isLessThan(Duration.ofSeconds(10));
        final long child = Long.parseLong(Files.readString(pidFile).strip());
        for (int i = 0;
                i < 50 && ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false);
                i++) {
            Thread.sleep(100);
        }
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false))
                .as("the child that held the output is ended")
                .isFalse();
    }

    // Harm: an adapter that serves issues alone is missing from the listing, and no credential
    // is found for it, since its kinds are read from its describe.
    @Test
    void anAdapterThatServesIssuesAloneIsListedWithItsService() throws IOException {
        final String describe =
                org.fuin.porelo.wire.Json.write(
                        org.fuin.porelo.wire.adapter.AdapterDescription.of(
                                        "tracker",
                                        List.of(),
                                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                                org.fuin.porelo.build.api.ForgeContracts.ISSUES,
                                                List.of("token"),
                                                "read"))
                                .asMap());
        script("tracker", "cat <<'EOF'\n" + describe + "\nEOF");

        assertThat(adapters().described(WAIT))
                .filteredOn(row -> row.name().equals("tracker"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.refused()).as("refused: %s", row.refused()).isNull();
                            assertThat(row.description()).isNotNull();
                            assertThat(
                                            java.util.Objects.requireNonNull(row.description())
                                                    .service("issues"))
                                    .isPresent();
                        });
    }

    // Harm: an adapter that serves only a directory or an administration service is missing from
    // `porelo forge list`, and a credential recorded for it is refused as of an unknown adapter.
    @Test
    void anAdapterThatServesNeitherReviewNorBuildIsListedWithItsServices() throws IOException {
        final String describe =
                org.fuin.porelo.wire.Json.write(
                        org.fuin.porelo.wire.adapter.AdapterDescription.of(
                                        "people",
                                        List.of(),
                                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                                org.fuin.porelo.build.api.ForgeContracts.DIRECTORY,
                                                List.of("token"),
                                                "keys"),
                                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                                org.fuin.porelo.build.api.ForgeContracts.ADMIN,
                                                List.of("token"),
                                                "deploy-keys"))
                                .asMap());
        script("people", "cat <<'EOF'\n" + describe + "\nEOF");
        script("tracker", "cat <<'EOF'\n" + issuesOnly() + "\nEOF");

        final List<ForgeAdapters.Described> described = adapters().described(WAIT);

        assertThat(described)
                .filteredOn(row -> row.name().equals("people"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.refused()).as("refused: %s", row.refused()).isNull();
                            final var description =
                                    java.util.Objects.requireNonNull(row.description());
                            assertThat(description.service("directory")).isPresent();
                            assertThat(description.service("admin")).isPresent();
                            assertThat(row.servesForge())
                                    .as("a directory and admin adapter is no forge adapter")
                                    .isFalse();
                        });
        assertThat(described)
                .filteredOn(ForgeAdapters.Described::servesForge)
                .extracting(ForgeAdapters.Described::name)
                .containsExactly("git", "packages", "tracker");
        assertThat(adapters().names())
                .as("the names of the forge adapters only")
                .containsExactly("tracker");
    }

    // Harm: an adapter whose describe cannot be read is left out of the listing, so the person
    // never learns why it does nothing.
    @Test
    void anAdapterRefusedAsAWholeIsListedWithItsRefusal() throws IOException {
        script("broken", "echo 'not json'");

        assertThat(adapters().described(WAIT))
                .filteredOn(row -> row.name().equals("broken"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.description()).isNull();
                            assertThat(row.refused()).isNotBlank();
                            assertThat(row.servesForge())
                                    .as("refused as a whole, it may serve anything")
                                    .isTrue();
                        });
    }

    private static String issuesOnly() {
        return org.fuin.porelo.wire.Json.write(
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                                "tracker",
                                List.of(),
                                org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                        org.fuin.porelo.build.api.ForgeContracts.ISSUES,
                                        List.of("token"),
                                        "read"))
                        .asMap());
    }

    @Test
    void aDescribeOverTheBoundIsTooLargeNotLate() throws IOException {
        script("large", "head -c 70000 /dev/zero | tr '\\0' 'x'");

        assertThatThrownBy(() -> adapters().describe("large", WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("too large")
                .hasMessageNotContaining("in time");
    }

    @Test
    void aDirectoryThatCannotBeListedIsSaidInTheReadersOwnException() throws IOException {
        final Path root = dir.resolve("file");
        Files.writeString(root, "a file where the directory belongs");
        final ForgeAdapters broken = new ForgeAdapters(List.of(root));

        assertThatThrownBy(broken::names)
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("Cannot list " + root);
        assertThatThrownBy(() -> broken.described(WAIT))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("Cannot list " + root);
    }
}
