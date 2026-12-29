package org.fuin.porelo.organization.gittree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;

/** Real reads must measure their steps, including the failing step, without logging their data. */
@Isolated("Installs the process's journal and telemetry")
@Execution(ExecutionMode.SAME_THREAD)
class OrganizationReadTimingsTest {
    @TempDir Path dir;
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));
    private final Telemetry before = RunningTelemetry.install(telemetry);

    private final StepLog.Installed journal =
            StepLog.install(
                    StepLog.of(
                            "porelo",
                            new PrintStream(printed, true, StandardCharsets.UTF_8)::println));

    @AfterEach
    void restore() {
        journal.close();
        RunningTelemetry.install(before);
        telemetry.close();
    }

    @Test
    void aFreshOrganizationMeasuresTheWaitFetchAndCheckInOneLine() throws Exception {
        final GitTreeFixture fixture = new GitTreeFixture(dir);
        fixture.found("owner-marker");

        command(() -> assertThat(fixture.read().whole()).isTrue());

        assertThat(printed.toString(StandardCharsets.UTF_8).lines()).hasSize(1);
        assertThat(duration("wait")).isPositive();
        assertThat(duration("fetch")).isPositive();
        assertThat(duration("check")).isPositive();
        assertThat(duration("read")).isPositive();
        assertThat(printed.toString(StandardCharsets.UTF_8))
                .contains("outcome=success exit=0")
                .contains("results=checked")
                .doesNotContain("owner-marker", dir.toString(), fixture.key("owner-marker"));
    }

    @Test
    void aKeptReadMeasuresOnlyReadingAndNeverFetchesOrChecks() throws Exception {
        final GitTreeFixture fixture = new GitTreeFixture(dir);
        fixture.found("owner-marker");
        fixture.read();
        final GitTreeStore store =
                GitTreeStore.at(
                        new org.fuin.porelo.core.process.ProcessCommandRunner(),
                        dir.resolve("organization").toString(),
                        "acme",
                        "forge.example",
                        org.fuin.porelo.organization.access.FetchAccess.NONE,
                        dir.resolve("state"));

        command(() -> assertThat(store.lastChecked()).isPresent());

        assertThat(duration("read")).isPositive();
        assertThat(duration("fetch")).isZero();
        assertThat(duration("check")).isZero();
        assertThat(printed.toString(StandardCharsets.UTF_8)).contains("results=kept");
        assertThat(printed.toString(StandardCharsets.UTF_8).lines()).hasSize(1);
    }

    @Test
    void aFetchThatFailsStillHasItsDurationAndNoRemoteDiagnostic() throws Exception {
        final GitTreeFixture fixture = new GitTreeFixture(dir);
        fixture.found("owner-marker");
        final var failing =
                new org.fuin.porelo.testing.OpeningRunner(
                        new org.fuin.porelo.core.process.ProcessCommandRunner(),
                        command -> {
                            if (command.arguments().contains("fetch")) {
                                throw new UncheckedIOException(
                                        new IOException(
                                                "diagnostic-marker user@forge.example /home/user"));
                            }
                            return new org.fuin.porelo.core.process.ProcessCommandRunner()
                                    .run(command);
                        });

        assertThatThrownBy(() -> command(() -> fixture.readWith(failing, "failed-state")))
                .isInstanceOf(UncheckedIOException.class);

        assertThat(duration("fetch")).isPositive();
        assertThat(duration("read")).isZero();
        assertThat(printed.toString(StandardCharsets.UTF_8))
                .contains("outcome=failed")
                .doesNotContain("diagnostic-marker", "user@", "/home/user");
    }

    private long duration(String name) {
        final java.util.regex.Matcher value =
                java.util.regex.Pattern.compile("\\b" + name + "_ns=(\\d+)")
                        .matcher(printed.toString(StandardCharsets.UTF_8));
        assertThat(value.find()).as("%s in %s", name, printed).isTrue();
        return Long.parseLong(value.group(1));
    }

    private static void command(Work work) {
        ReadTimings.command(
                () -> {
                    try {
                        work.run();
                        return 0;
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
    }

    @FunctionalInterface
    private interface Work {
        void run() throws IOException;
    }
}
