package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link TaskRecords} alone, over a temporary directory: each record's file name, content and
 * the mode it has today, and a profile that cannot be written.
 */
class TaskRecordsTest {

    private static final String CONTAINER = "porelo-p-work";

    private final RecordedNotices notices = new RecordedNotices();

    private PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(xdg, dir.resolve("bin")),
                arguments -> {
                    throw new AssertionError("a record must never attach");
                });
    }

    private Path state(final PoreloContext context) throws Exception {
        return Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
    }

    private static TaskProfile profile(final boolean stopOnExit, final boolean endWithAgent) {
        return new TaskProfile(
                TaskProfile.VERSION,
                "agent-a",
                TaskMode.AGENT,
                "echo marker",
                "refs/x",
                "2026-01-01T00:00:00Z",
                "deny",
                null,
                null,
                null,
                null,
                0,
                null,
                TaskProfile.FROM_AGENT,
                null,
                null,
                null,
                null,
                null,
                stopOnExit,
                endWithAgent);
    }

    @Test
    void theProfileIsWrittenOwnerOnlyAsTheTaskFile(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path state = state(context);

        new TaskRecords(context).writeProfile(CONTAINER, profile(false, false), notices);

        final Path file = state.resolve(TaskProfile.FILE);
        assertThat(Files.readString(file)).contains("\"agent\"").contains("agent-a");
        assertThat(Files.getPosixFilePermissions(file))
                .isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aProfileThatCannotBeWrittenIsOnlyWarnedAboutWithoutASessionEnd(@TempDir final Path dir) {
        final PoreloContext context = context(dir);

        new TaskRecords(context).writeProfile(CONTAINER, profile(false, false), notices);

        assertThat(notices.lines)
                .singleElement()
                .asString()
                .startsWith("porelo: could not record what this task is: ");
    }

    @Test
    void aProfileThatCannotBeWrittenIsNoStartWhenASessionEndWasChosen(@TempDir final Path dir) {
        final PoreloContext context = context(dir);
        final TaskRecords records = new TaskRecords(context);

        assertThatThrownBy(() -> records.writeProfile(CONTAINER, profile(true, false), notices))
                .isInstanceOf(TaskRecords.ProfileNotKept.class)
                .hasMessageStartingWith("could not record what this task is (")
                .hasMessageEndingWith(
                        "), so --stop-on-exit could not be kept; nothing was started");
        assertThatThrownBy(() -> records.writeProfile(CONTAINER, profile(false, true), notices))
                .isInstanceOf(TaskRecords.ProfileNotKept.class)
                .hasMessageContaining("), so --end-with-agent could not be kept");
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aProfileThatCannotBeWrittenIsNoStartWhenTheTaskShouldEndByItself(@TempDir final Path dir) {
        final TaskRecords records = new TaskRecords(context(dir));
        final TaskProfile profile =
                new TaskProfile(
                        TaskProfile.VERSION,
                        "agent-a",
                        TaskMode.UNATTENDED,
                        "echo marker",
                        "refs/x",
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        org.fuin.porelo.wire.WhenSettled.STOP,
                        null,
                        null);

        assertThatThrownBy(() -> records.writeProfile(CONTAINER, profile, notices))
                .isInstanceOf(TaskRecords.ProfileNotKept.class)
                .hasMessageContaining("), so --end-when-settled could not be kept");
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void theResumeRecordIsWrittenOwnerOnlyAndNothingWithoutAHelper(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path state = state(context);
        final TaskRecords records = new TaskRecords(context);

        records.writeResumeRecord(CONTAINER, List.of(), notices);
        assertThat(state.resolve(TaskHelpers.FILE)).doesNotExist();

        records.writeResumeRecord(
                CONTAINER,
                List.of(
                        new TaskHelpers.Helper(
                                "gate", List.of("echo", "marker"), Map.of("A", "b"), "before")),
                notices);

        final Path file = state.resolve(TaskHelpers.FILE);
        assertThat(TaskHelpers.readFrom(state).helpers()).hasSize(1);
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void aStartWhosePortsCannotBeRecordedIsRefused(@TempDir final Path dir) {
        // Harm: porelod has the ports held again from this record alone.
        final TaskRecords records = new TaskRecords(context(dir));

        assertThatThrownBy(() -> records.portsRecorded(CONTAINER, List.of()))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("could not be recorded");
    }

    @Test
    void aReaderOfTheResumeRecordNeverReadsHalfOfItsNextWriting(@TempDir final Path dir)
            throws Exception {
        // Harm: porelod stops a healthy task whose record it read while it was replaced.
        final TaskHelpers before =
                new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "ports", List.of("a"), Map.of(), TaskHelpers.BEFORE)));
        before.writeTo(dir);
        final String whole = Files.readString(dir.resolve(TaskHelpers.FILE));

        try (java.io.InputStream reading = Files.newInputStream(dir.resolve(TaskHelpers.FILE))) {
            new TaskHelpers(List.of()).writeTo(dir);

            assertThat(new String(reading.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo(whole);
        }
        try (java.util.stream.Stream<Path> left = Files.list(dir)) {
            assertThat(left).containsExactly(dir.resolve(TaskHelpers.FILE));
        }
    }

    @Test
    void theParametersAreWrittenWithTheirOriginAndNothingWhenThereAreNone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path state = state(context);
        final TaskRecords records = new TaskRecords(context);

        records.writeParameters(CONTAINER, Map.of(), notices);
        assertThat(state.resolve("parameters.json")).doesNotExist();

        records.writeParameters(
                CONTAINER,
                Map.of("ticket", new Parameters.Given(List.of("A-1"), "the command line")),
                notices);

        // The order of an entry's two keys is a map's, so the content is read, not compared.
        assertThat(Json.parse(Files.readString(state.resolve("parameters.json"))))
                .isEqualTo(
                        Map.of(
                                "ticket",
                                Map.of("values", List.of("A-1"), "origin", "the command line")));
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void theCredentialsAreWrittenByNameAndDestination(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path state = state(context);
        final TaskRecords records = new TaskRecords(context);

        records.writeCredentials(CONTAINER, Map.of(), notices);
        assertThat(state.resolve("credentials.json")).doesNotExist();

        final Map<String, String> given = new LinkedHashMap<>();
        given.put("token", "env");
        records.writeCredentials(CONTAINER, given, notices);

        assertThat(Files.readString(state.resolve("credentials.json")))
                .isEqualTo("{\"token\":\"env\"}");
        assertThat(notices.lines).isEmpty();
    }

    @Test
    void parametersAndCredentialsThatCannotBeWrittenAreWarnedAbout(@TempDir final Path dir) {
        final TaskRecords records = new TaskRecords(context(dir));

        records.writeParameters(
                CONTAINER, Map.of("t", new Parameters.Given(List.of("1"), "o")), notices);
        records.writeCredentials(CONTAINER, Map.of("token", "env"), notices);

        assertThat(notices.lines).hasSize(2);
        assertThat(notices.lines.get(0))
                .startsWith("porelo: could not record the values this task was started with: ");
        assertThat(notices.lines.get(1))
                .startsWith("porelo: could not record which credentials this task holds: ");
    }

    @Test
    void theCertifiersAreWrittenBesideTheTimeTheirCertificateHolds(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path state = state(context);

        final Path file =
                new TaskRecords(context)
                        .writeCertifiers(
                                CONTAINER,
                                "marker signers",
                                Instant.parse("2030-01-01T00:00:00Z"),
                                false);

        assertThat(file).isEqualTo(state.resolve("certifiers"));
        assertThat(Files.readString(file)).isEqualTo("marker signers");
        assertThat(Files.readString(state.resolve("certified-until")))
                .isEqualTo("2030-01-01T00:00:00Z");
        assertThat(TaskState.meantToEnd(state)).as("nobody said so").isFalse();
    }
}
