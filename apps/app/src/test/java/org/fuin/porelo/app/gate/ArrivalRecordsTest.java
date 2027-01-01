package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ArrivalRecords}. */
class ArrivalRecordsTest {

    private final List<String> recorded = new ArrayList<>();

    private final List<Map<String, Object>> values = new ArrayList<>();

    private static final TaskProtection HELD = TaskProtection.of("standard", List.of());

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-31T03:00:00Z"), ZoneOffset.UTC);

    @Test
    void everyArrivalIsRecordedWithItsVerdictAndTheVerdictStands() throws Exception {
        final GitHttpServer.Arrivals accepting =
                ArrivalRecords.recording(
                        (old, commit) -> null,
                        "demo",
                        "porelo-demo-fix",
                        () -> HELD,
                        this::record,
                        clock);
        final GitHttpServer.Arrivals refusing =
                ArrivalRecords.recording(
                        (old, commit) -> "commit " + commit + " is not signed",
                        "demo",
                        "porelo-demo-fix",
                        () -> HELD,
                        this::record,
                        clock);

        assertThat(accepting.judge("a1", "b2")).isNull();
        assertThat(refusing.judge("b2", "c3")).isEqualTo("commit c3 is not signed");

        assertThat(recorded)
                .containsExactly(
                        "arrived|demo|porelo-demo-fix|a1..b2 arrived 2026-10-31T03:00:00Z: accepted"
                                + "|task demo/porelo-demo-fix",
                        "arrived|demo|porelo-demo-fix|b2..c3 arrived 2026-10-31T03:00:00Z: refused,"
                                + " commit c3 is not signed|task demo/porelo-demo-fix");
    }

    @Test
    void aPushOfATaskWithoutACertificateIsAcceptedAndRecordedAsUnsigned() throws Exception {
        // A bare 'accepted' would read as judged by a certificate that does not exist.
        final GitHttpServer.Arrivals unjudged =
                ArrivalRecords.unjudged(
                        null, "demo", "porelo-demo-fix", () -> HELD, this::record, clock);

        assertThat(unjudged.judge("a1", "b2")).as("accepted, as before").isNull();

        assertThat(recorded)
                .containsExactly(
                        "arrived|demo|porelo-demo-fix|a1..b2 arrived 2026-10-31T03:00:00Z:"
                                + " accepted, unsigned|task demo/porelo-demo-fix");
    }

    @Test
    void theTrailerJudgesRefusalHoldsWithOrWithoutACertificate() throws Exception {
        // Most tasks have no certificate: their push still leaves only with its trailers named.
        final GitHttpServer.Arrivals byTrailers = (old, commit) -> "commit " + commit + " lacks it";
        final List<String> signedAsked = new ArrayList<>();

        assertThat(
                        ArrivalRecords.unjudged(
                                        byTrailers,
                                        "demo",
                                        "porelo-demo-fix",
                                        () -> HELD,
                                        this::record,
                                        clock)
                                .judge("a1", "b2"))
                .as("refused without a certificate")
                .isEqualTo("commit b2 lacks it");
        assertThat(recorded.getLast()).as("recorded as refused").contains("refused, commit b2");
        assertThat(
                        ArrivalRecords.inOrder(
                                        byTrailers,
                                        (old, commit) -> {
                                            signedAsked.add(commit);
                                            return null;
                                        })
                                .judge("b2", "c3"))
                .as("refused with one, though its signature holds")
                .isEqualTo("commit c3 lacks it");
        assertThat(signedAsked).as("the first refusal wins").isEmpty();
        assertThat(
                        ArrivalRecords.inOrder((old, commit) -> null, (old, commit) -> "unsigned")
                                .judge("c3", "d4"))
                .as("both must hold")
                .isEqualTo("unsigned");
    }

    @Test
    void theVerdictOfAWaitingCommitIsReadBackForItsReview() {
        // Read back so a person sees an unsigned push as one before approving it.
        final java.util.List<java.util.Map<String, Object>> lines =
                java.util.List.of(
                        line("arrived", "demo", "fix", "0..b2 arrived t: accepted, unsigned"),
                        line("arrived", "demo", "fix", "b2..c3 arrived t: accepted"),
                        line("arrived", "other", "fix", "c3..d4 arrived t: accepted"),
                        line("approved", "demo", "fix", "c3..d4 arrived t: accepted"));

        assertThat(ArrivalVerdicts.of(lines, "demo", "fix", "b2"))
                .isEqualTo(ArrivalRecords.ACCEPTED_UNSIGNED);
        assertThat(ArrivalVerdicts.of(lines, "demo", "fix", "c3")).isEqualTo("accepted");
        assertThat(ArrivalVerdicts.of(lines, "demo", "fix", "d4"))
                .as("only an arrival this project's gate recorded counts")
                .isNull();
    }

    // Harm: the work of a weaker task reads as an ordinary task's once its name is taken again.
    @Test
    void aWaitingPushKeepsHowItsOwnTaskWasHeldWhenTheNameIsTakenAgain() throws Exception {
        arrives("a1", "b2", TaskProtection.of("standard", List.of("gate")));
        arrives("b2", "c3", TaskProtection.of("gvisor", List.of("security_label")));
        arrives("c3", "d4", TaskProtection.UNKNOWN);
        final List<Map<String, Object>> lines = new ArrayList<>();
        for (int i = 0; i < recorded.size(); i++) {
            final String[] parts = recorded.get(i).split("\\|");
            final Map<String, Object> line =
                    new java.util.HashMap<>(line(parts[0], parts[1], parts[2], parts[3]));
            line.put("values", values.get(i));
            lines.add(line);
        }

        assertThat(ArrivalVerdicts.protection(lines, "demo", "fix", "b2"))
                .as("the first task's push, after a later task of its name pushed")
                .isEqualTo(new TaskProtection("standard", List.of("gate"), true));
        assertThat(ArrivalVerdicts.protection(lines, "demo", "fix", "c3"))
                .isEqualTo(new TaskProtection("gvisor", List.of("security_label"), false));
        assertThat(ArrivalVerdicts.protection(lines, "demo", "fix-rescued", "c3"))
                .as("rescued work arrived under its task's own name")
                .isEqualTo(new TaskProtection("gvisor", List.of("security_label"), false));
    }

    // Harm: a push whose facts were never written is approved as an ordinary task's work.
    @Test
    void aPushWithoutRecordedFactsIsWeakerAndStillAccepted() throws Exception {
        arrives("c3", "d4", TaskProtection.UNKNOWN);

        assertThat(values).as("nothing known is nothing written").containsExactly(Map.of());
        assertThat(
                        ArrivalVerdicts.protection(
                                List.of(
                                        line(
                                                "arrived",
                                                "demo",
                                                "fix",
                                                "c3..d4 arrived t: accepted")),
                                "demo",
                                "fix",
                                "d4"))
                .isEqualTo(TaskProtection.UNKNOWN);
        assertThat(ArrivalVerdicts.protection(List.of(), "demo", "fix", "d4").weaker())
                .as("no arrival at all")
                .isTrue();
    }

    private void arrives(final String old, final String commit, final TaskProtection held)
            throws Exception {
        assertThat(
                        ArrivalRecords.unjudged(
                                        null, "demo", "fix", () -> held, this::record, clock)
                                .judge(old, commit))
                .as("accepted whatever is known")
                .isNull();
    }

    private static java.util.Map<String, Object> line(
            String kind, String project, String task, String detail) {
        return java.util.Map.of("kind", kind, "project", project, "task", task, "detail", detail);
    }

    private void record(
            String kind,
            String project,
            String task,
            String detail,
            org.fuin.porelo.contracts.http.Caller by,
            java.util.Map<String, Object> facts) {
        values.add(facts);
        recorded.add(
                kind
                        + "|"
                        + project
                        + "|"
                        + task
                        + "|"
                        + detail
                        + "|"
                        + org.fuin.porelo.app.base.EventLog.by(by));
    }

    // Harm: the first push of an ordinary task, sent before its start ended, reads as weaker, or a
    // removed task's record speaks for the new one of its name.
    @Test
    void aPushBeforeTheWorkRecordIsWrittenIsHeldByTheContainersLabelAndTheLacksFile(
            @TempDir final Path dir) throws Exception {
        final String container = "porelo-demo-fix";
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task running =
                new RecordingRuntime.Task(container, "c0ffee".repeat(10));
        running.running = true;
        running.labels.put("org.fuin.porelo.runtime", "standard");
        runtime.state().tasks.put(container, running);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        org.fuin.porelo.app.TaskIdentityFixture.record(
                context.paths(), container, "demo", "fix", "c0ffee".repeat(10));
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        final Path records = Files.createDirectories(context.paths().tasks().workRecords());
        Files.writeString(
                records.resolve(container + ".removed-1.json"),
                "{\"runtime\":\"standard\",\"lacks\":[\"gate\"]}");
        final var held = ArrivalRecords.held(context, "demo", "fix");

        assertThat(held.get())
                .as("no lacks file yet")
                .isEqualTo(TaskProtection.of("standard", null));
        Files.writeString(state.resolve("lacks"), "");
        assertThat(held.get()).as("both are there").isEqualTo(HELD);

        Files.writeString(
                context.paths().tasks().workRecord(container),
                "{\"runtime\":\"standard\",\"lacks\":[\"gate\"]}");
        assertThat(held.get().weaker()).as("its work record, once written").isTrue();
    }
}
