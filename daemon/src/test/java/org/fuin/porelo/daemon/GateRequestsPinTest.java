package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what the gate's review and approval methods answer on the wire: to a good call, to one
 * without its optional fields, to a value of the wrong type, with each error they raise and its
 * fields, and which of two wrong fields a call is refused for.
 *
 * <p>How a call is read may change behind these methods; what a client sees must not. The gate is a
 * real mirror holding one waiting push of a recorded task, in a project's second repository whose
 * upstream is a local bare repository.
 */
class GateRequestsPinTest {

    private static final String INVALID = "InvalidParameter";

    /** Read as an option by git; harmless if it ever ran. */
    private static final String OPTION = "--upload-pack=echo marker";

    private static final String OTHER = "b".repeat(40);

    @TempDir Path dir;

    private PoreloContext context;

    private Path mirror;

    private Path upstream;

    private Path work;

    private String head;

    @BeforeEach
    void waiting() throws Exception {
        upstream = dir.resolve("backend.git");
        git(dir, "init", "-q", "--bare", "-b", "main", upstream.toString());
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "%s"
                """
                        .formatted(upstream));
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), file + "\n");
        context = context();
        final Project project =
                org.fuin.porelo.app.model.GateSupport.project(ProjectReader.plain(), file);
        mirror =
                org.fuin.porelo.app.model.GateSupport.gate(
                                context,
                                project,
                                java.util.Objects.requireNonNull(
                                        project.repository("backend"), "backend"),
                                null,
                                null)
                        .mirror();
        git(dir, "init", "-q", "--bare", "-b", "main", mirror.toString());
        work = dir.resolve("work");
        git(dir, "init", "-q", "-b", "main", work.toString());
        commit(work, "the work");
        head = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/t");
        final String container = TaskRunner.of(context).containerName(project, "t");
        record(container);
        new Mailbox(context.paths().messaging().mailbox(container)).create();
    }

    // Harm: a push waiting at the gate is no longer listed, or a wrong field lists another gate's.
    @Test
    void pendingListsTheWaitingPushAndRefusesAWrongTypedFieldByName() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> answer =
                            call(
                                    client,
                                    "Pending",
                                    Map.of("project", "uc", "repository", "backend"));
                    assertThat(answer).containsOnlyKeys("mirror", "mode", "seededFrom", "pending");
                    assertThat((List<?>) answer.get("pending")).hasSize(1);
                    final Map<?, ?> row = (Map<?, ?>) ((List<?>) answer.get("pending")).getFirst();
                    assertThat(row.get("name")).isEqualTo("t");
                    assertThat(row.get("commit")).isEqualTo(head);
                    assertThat(row.get("alreadyUpstream")).isEqualTo(false);
                    assertThat(
                                    steady(
                                            outcome(
                                                    client,
                                                    "Pending",
                                                    Map.of(
                                                            "project",
                                                            "uc",
                                                            "repository",
                                                            "backend",
                                                            "upstream",
                                                            5))))
                            .as("an upstream of another type")
                            .isEqualTo(new Outcome(INVALID, Map.of("parameter", "upstream")));
                    assertThat(outcome(client, "Pending", Map.of("project", "uc", "repository", 5)))
                            .as("a repository of another type")
                            .isEqualTo(new Outcome(INVALID, Map.of("parameter", "repository")));
                    gateFields(client, "Pending", Map.of());
                });
    }

    // Harm: work of a task with less protection is approved as any other, or a later task of the
    // same name changes what its push says.
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void pendingAndReviewSayHowTheTaskWasHeldWhenItsPushArrived() throws Exception {
        final Map<String, Object> asked =
                Map.of("project", "uc", "repository", "backend", "name", "t");
        serving(
                client -> {
                    assertThat(waiting(client))
                            .as("a push whose arrival says nothing of it")
                            .containsEntry("weaker", true)
                            .doesNotContainKeys("runtime", "lacks");
                    assertThat(call(client, "Review", asked))
                            .as("its review")
                            .containsEntry("weaker", true)
                            .doesNotContainKeys("runtime", "lacks");

                    EventLog.record(
                            context,
                            EventLog.ARRIVED,
                            "uc",
                            "t",
                            "0..%s arrived 2026-01-01T00:00:00Z: signed".formatted(head),
                            org.fuin.porelo.app.base.AccountOwner.current(),
                            Map.of("runtime", "standard", "lacks", "gate"));
                    assertThat(waiting(client))
                            .as("as its arrival recorded it")
                            .containsEntry("runtime", "standard")
                            .containsEntry("lacks", List.of("gate"))
                            .containsEntry("weaker", true);

                    EventLog.record(
                            context,
                            EventLog.ARRIVED,
                            "uc",
                            "t",
                            "0..%s arrived 2026-01-01T00:00:01Z: signed".formatted(head),
                            org.fuin.porelo.app.base.AccountOwner.current(),
                            Map.of("runtime", "standard", "lacks", ""));
                    assertThat(call(client, "Review", asked))
                            .as("its newest arrival")
                            .containsEntry("runtime", "standard")
                            .containsEntry("lacks", List.of())
                            .containsEntry("weaker", false);
                });
    }

    @SuppressWarnings("unchecked") // the one row of a Pending answer
    private static Map<String, Object> waiting(final DaemonClient client) throws Exception {
        return (Map<String, Object>)
                ((List<?>)
                                call(
                                                client,
                                                "Pending",
                                                Map.of("project", "uc", "repository", "backend"))
                                        .get("pending"))
                        .getFirst();
    }

    // Harm: a review shows another push's work, or a wrong field picks another base unseen.
    @Test
    void reviewAnswersThePushAndRefusesWrongTypedFieldsByName() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of("project", "uc", "repository", "backend", "name", "t");
                    final Map<String, Object> answer = call(client, "Review", asked);
                    assertThat(answer)
                            .containsEntry("commit", head)
                            .containsKeys("diff", "log", "commits", "files");
                    assertThat(call(client, "Review", with(asked, Map.of("against", "  "))))
                            .as("a blank base is none")
                            .isEqualTo(answer);
                    for (final Map.Entry<String, Object> wrong :
                            Map.<String, Object>of(
                                            "against", 5, "ignoreLineEndings", "yes", "upstream", 5)
                                    .entrySet()) {
                        assertThat(
                                        outcome(
                                                client,
                                                "Review",
                                                with(
                                                        asked,
                                                        Map.of(wrong.getKey(), wrong.getValue()))))
                                .as("Review with " + wrong)
                                .isEqualTo(
                                        new Outcome(INVALID, Map.of("parameter", wrong.getKey())));
                    }
                    assertThat(
                                    outcome(
                                            client,
                                            "Review",
                                            with(asked, Map.of("against", "no-such-base"))))
                            .as("a base that names nothing is refused, never taken as none")
                            .extracting(Outcome::error)
                            .isEqualTo("Failed");
                    assertThat(
                                    outcome(
                                            client,
                                            "Review",
                                            Map.of("project", "uc", "repository", "backend")))
                            .as("a name absent is refused as one of another type is")
                            .isEqualTo(new Outcome(INVALID, Map.of("parameter", "name")))
                            .isEqualTo(
                                    outcome(
                                            client,
                                            "Review",
                                            Map.of(
                                                    "project",
                                                    "uc",
                                                    "repository",
                                                    "backend",
                                                    "name",
                                                    5)));
                    gateFields(client, "Review", Map.of("name", "t"));
                });
    }

    // Harm: a page of another commit or base than the review's, or a page of a malformed call.
    @Test
    void reviewPageRefusesEachMalformedFieldInTheOrderItReadsThem() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked = new LinkedHashMap<>();
                    asked.put("project", "uc");
                    asked.put("repository", "backend");
                    asked.put("name", "t");
                    asked.put("commit", head);
                    asked.put("against", "");
                    asked.put("ignoreLineEndings", false);
                    asked.put("part", "commits");
                    asked.put("from", 0);
                    assertThat(call(client, "ReviewPage", asked)).containsOnlyKeys("commits");
                    assertThat(
                                    call(
                                            client,
                                            "ReviewPage",
                                            with(asked, Map.of("commit", " " + head + "\n"))))
                            .as("the commit is taken stripped")
                            .containsOnlyKeys("commits");

                    invalid(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("part", "all", "from", "x")),
                            "part");
                    invalid(client, "ReviewPage", without(asked, "part"), "part");
                    invalid(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("from", "x", "against", 5)),
                            "from");
                    invalid(client, "ReviewPage", without(asked, "from"), "from");
                    invalid(client, "ReviewPage", with(asked, Map.of("from", 0.5)), "from");
                    invalid(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("against", "main", "ignoreLineEndings", 1)),
                            "against");
                    invalid(client, "ReviewPage", without(asked, "against"), "against");
                    invalid(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("against", "a".repeat(39))),
                            "against");
                    invalid(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("ignoreLineEndings", "false", "project", "")),
                            "ignoreLineEndings");
                    invalid(
                            client,
                            "ReviewPage",
                            without(asked, "ignoreLineEndings"),
                            "ignoreLineEndings");
                    error(
                            client,
                            "ReviewPage",
                            with(asked, Map.of("commit", OTHER)),
                            "MovedSinceReview",
                            Map.of("name", "t", "reviewed", OTHER, "now", head));
                    invalid(client, "ReviewPage", with(asked, Map.of("commit", 5)), "commit");
                    gateFields(
                            client, "ReviewPage", without(without(asked, "project"), "repository"));
                });
    }

    // Harm: an approval forwards a commit nobody named or reviewed, or onto a branch nobody chose.
    @Test
    void approveRefusesACommitNotNamedOrMovedAndForwardsTheOneNamed() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of("project", "uc", "repository", "backend", "name", "t");
                    for (final Map<String, Object> commit :
                            List.<Map<String, Object>>of(
                                    Map.of(), Map.of("commit", "  "), Map.of("commit", ""))) {
                        error(
                                client,
                                "Approve",
                                with(asked, commit),
                                "CommitNotNamed",
                                Map.of("name", "t", "waiting", head));
                    }
                    invalid(client, "Approve", with(asked, Map.of("commit", 5)), "commit");
                    invalid(
                            client,
                            "Approve",
                            with(asked, Map.of("commit", head, "signed", "yes")),
                            "signed");
                    invalid(
                            client,
                            "Approve",
                            with(asked, Map.of("commit", head, "branch", 5)),
                            "branch");
                    error(
                            client,
                            "Approve",
                            with(asked, Map.of("commit", OTHER)),
                            "MovedSinceReview",
                            Map.of("name", "t", "reviewed", OTHER, "now", head));
                    gateFields(client, "Approve", Map.of("name", "t", "commit", head));
                    assertThat(
                                    call(
                                            client,
                                            "Approve",
                                            with(asked, Map.of("commit", " " + head + " "))))
                            .as("forwarded onto the task's own branch, unsigned")
                            .isEqualTo(Map.of("forwarded", "t", "branch", "porelo/t"));
                    assertThat(git(upstream, "rev-parse", "refs/heads/porelo/t")).isEqualTo(head);
                });
    }

    // Harm: an approval replaces work on a branch it did not grow from.
    @Test
    void approveOntoABranchHoldingOtherWorkIsBranchMoved() throws Exception {
        final Path other = dir.resolve("other");
        git(dir, "init", "-q", "-b", "main", other.toString());
        commit(other, "other work");
        final String theirs = git(other, "rev-parse", "HEAD");
        git(other, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        serving(
                client ->
                        error(
                                client,
                                "Approve",
                                Map.of(
                                        "project",
                                        "uc",
                                        "repository",
                                        "backend",
                                        "name",
                                        "t",
                                        "commit",
                                        head,
                                        "branch",
                                        "main"),
                                "BranchMoved",
                                Map.of("branch", "main", "now", theirs)));
    }

    // Harm: a bundle of another push than the one named, or one that ignores what it was asked.
    @Test
    void pendingBundleBundlesThePushAndIgnoresItsBranchButRefusesOneOfAnotherType()
            throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of("project", "uc", "repository", "backend", "name", "t");
                    final Map<String, Object> answer = call(client, "PendingBundle", asked);
                    assertThat(answer).containsOnlyKeys("bundle", "bytes");
                    invalid(client, "PendingBundle", with(asked, Map.of("branch", 5)), "branch");
                    assertThat(call(client, "PendingBundle", with(asked, Map.of("branch", "main"))))
                            .isEqualTo(answer);
                    invalid(
                            client,
                            "PendingBundle",
                            Map.of("project", "uc", "repository", "backend"),
                            "name");
                    invalid(client, "PendingBundle", with(asked, Map.of("name", 5)), "name");
                    gateFields(client, "PendingBundle", Map.of("name", "t"));
                });
    }

    // Harm: a push cleared as landed that no branch named holds, or one named by a wrong field.
    @Test
    void landedRefusesAMalformedBranchOrNameAndClearsAPushTheUpstreamHolds() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of("project", "uc", "repository", "backend", "name", "t");
                    // The contract's branch is required: left out, it is refused as the call is
                    // read.
                    invalid(client, "Landed", asked, "branch");
                    invalid(client, "Landed", with(asked, Map.of("branch", 5)), "branch");
                    invalid(
                            client,
                            "Landed",
                            with(asked, Map.of("name", 5, "branch", "main")),
                            "name");
                    error(
                            client,
                            "Landed",
                            with(asked, Map.of("branch", "")),
                            "BranchRequired",
                            Map.of("name", "t"));
                    gateFields(client, "Landed", Map.of("name", "t", "branch", "main"));
                    assertThat(call(client, "Landed", with(asked, Map.of("branch", "main"))))
                            .as("not yet on the upstream's main")
                            .containsEntry("landed", false);
                    git(work, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
                    assertThat(call(client, "Landed", with(asked, Map.of("branch", "main"))))
                            .isEqualTo(Map.of("landed", true, "commit", head, "detail", ""));
                });
    }

    // Harm: work the upstream already holds is discarded without force, or a wrong-typed force
    // is read as anything at all.
    @Test
    void rejectRefusesWorkTheUpstreamHoldsUnlessForcedAndDiscardsTheRest() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of(
                                    "project",
                                    "uc",
                                    "repository",
                                    "backend",
                                    "name",
                                    "t",
                                    "reviewed",
                                    head);
                    gateFields(client, "Reject", Map.of("name", "t", "reviewed", head));
                    invalid(
                            client,
                            "Reject",
                            Map.of("project", "uc", "repository", "backend", "name", "t"),
                            "reviewed");
                    invalid(client, "Reject", with(asked, Map.of("reviewed", 5)), "reviewed");
                    // Harm: a push nobody reviewed is discarded in place of the one that was.
                    error(
                            client,
                            "Reject",
                            with(asked, Map.of("reviewed", OTHER)),
                            "NewerPushWaits",
                            Map.of("name", "t", "reviewed", OTHER, "now", head));
                    // What the gate last measured: the upstream holds the work.
                    new org.fuin.porelo.app.model.UpstreamRecords(
                                    context.paths().projects().upstreamRecords())
                            .putMeasured(
                                    org.fuin.porelo.app.model.GateSupport.recordKey(
                                            "uc", "backend"),
                                    new org.fuin.porelo.gate.UpstreamDistance.Distance(
                                            0,
                                            java.time.Instant.now(),
                                            org.fuin.porelo.gate.UpstreamDistance.Reason.MEASURED,
                                            null,
                                            List.of("t"),
                                            null),
                                    mirror);
                    error(client, "Reject", asked, "AlreadyUpstream", Map.of("name", "t"));
                    invalid(
                            client,
                            "Reject",
                            with(asked, Map.of("force", "yes", "reason", "done")),
                            "force");
                    invalid(client, "Reject", with(asked, Map.of("reason", 5)), "reason");
                    assertThat(
                                    call(
                                            client,
                                            "Reject",
                                            with(asked, Map.of("force", true, "reason", "done"))))
                            .isEqualTo(Map.of("rejected", "t", "told", true));
                });
    }

    // Harm: the arrivals of one repository are answered for another, or a wrong field fails.
    @Test
    void arrivalsRefusesAWrongTypedProjectAsOneLeftOut() throws Exception {
        serving(
                client -> {
                    assertThat(
                                    call(
                                            client,
                                            "Arrivals",
                                            Map.of("project", "uc", "repository", "backend")))
                            .containsKeys("state", "entries");
                    assertThat(outcome(client, "Arrivals", Map.of("project", 5, "repository", 5)))
                            .isEqualTo(outcome(client, "Arrivals", Map.of()));
                });
    }

    // Harm: a trial push is attempted with a source nobody named, or to no upstream.
    @Test
    void credentialTryPushRefusesAMalformedFieldThenASourceNotNamedBeforeAnythingElse()
            throws Exception {
        serving(
                client -> {
                    final Map<String, Object> asked =
                            Map.of(
                                    "project",
                                    "uc",
                                    "repository",
                                    "backend",
                                    "source",
                                    "FILE",
                                    "refspec",
                                    "main:refs/heads/main",
                                    "id",
                                    "key");
                    invalid(client, "CredentialTryPush", Map.of(), "project");
                    invalid(
                            client,
                            "CredentialTryPush",
                            with(asked, Map.of("source", 5)),
                            "source");
                    invalid(
                            client,
                            "CredentialTryPush",
                            with(asked, Map.of("repository", 5)),
                            "repository");
                    invalid(
                            client,
                            "CredentialTryPush",
                            with(asked, Map.of("refspec", 5, "id", 5)),
                            "refspec");
                    invalid(client, "CredentialTryPush", with(asked, Map.of("id", 5)), "id");
                    final Map<String, Object> source =
                            Map.of("message", "source must be AGENT or FILE");
                    error(
                            client,
                            "CredentialTryPush",
                            with(asked, Map.of("source", "file", "project", "nope")),
                            "Failed",
                            source);
                    error(
                            client,
                            "CredentialTryPush",
                            with(asked, Map.of("source", "", "project", "nope")),
                            "Failed",
                            source);
                    final Outcome trial = outcome(client, "CredentialTryPush", asked);
                    assertThat(trial.error())
                            .as("a local upstream is no SSH repository")
                            .isEqualTo("Failed");
                });
    }

    // Harm: a method without fields starts refusing a client that sends one it does not know.
    @Test
    void adaptersAnswersAnExtraFieldAsItAnswersNone() throws Exception {
        serving(
                client ->
                        assertThat(outcome(client, "Adapters", Map.of("unknown", 5)))
                                .isEqualTo(outcome(client, "Adapters", Map.of())));
    }

    /**
     * Pins the fields every gate method reads to open its gate, in their order: a project it must
     * send as text and name, then one it knows, then an upstream that is no option to git.
     */
    private void gateFields(
            final DaemonClient client, final String method, final Map<String, Object> rest) {
        final Map<String, Object> named = with(rest, Map.of("repository", "backend"));
        invalid(client, method, named, "project");
        invalid(client, method, with(named, Map.of("project", 5, "upstream", OPTION)), "project");
        error(client, method, with(named, Map.of("project", "")), "ProjectRequired", Map.of());
        assertThat(
                        outcome(
                                client,
                                method,
                                with(named, Map.of("project", "nope", "upstream", OPTION))))
                .as(method + " of a project nobody knows")
                .extracting(Outcome::error)
                .isEqualTo("Failed");
        invalid(
                client,
                method,
                with(named, Map.of("project", "uc", "upstream", OPTION)),
                "upstream");
        assertThat(runnerSaw(OPTION)).as("git never runs with the option").isFalse();
    }

    /** A Pending outcome without how long each push has waited, which the clock moves. */
    private static Outcome steady(final Outcome outcome) {
        if (!(outcome.fields().get("pending") instanceof List<?> rows)) {
            return outcome;
        }
        final Map<String, Object> fields = new LinkedHashMap<>(outcome.fields());
        fields.put(
                "pending",
                rows.stream()
                        .map(
                                row -> {
                                    final Map<Object, Object> kept =
                                            new LinkedHashMap<>((Map<?, ?>) row);
                                    kept.remove("waiting");
                                    return kept;
                                })
                        .toList());
        return new Outcome(outcome.error(), fields);
    }

    private boolean runnerSaw(final String text) {
        return ran.stream().anyMatch(line -> line.contains(text));
    }

    /** Every command the daemon ran, as it described it. */
    private final List<String> ran = java.util.Collections.synchronizedList(new ArrayList<>());

    /** A reply or a refusal, compared as a client sees either. */
    private record Outcome(@Nullable String error, Map<String, Object> fields) {}

    private static Outcome outcome(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        try {
            return new Outcome(null, call(client, method, fields));
        } catch (ContractException ex) {
            return new Outcome(ex.error(), ex.parameters());
        }
    }

    private static Map<String, Object> with(
            final Map<String, Object> fields, final Map<String, Object> more) {
        final Map<String, Object> all = new LinkedHashMap<>(fields);
        all.putAll(more);
        return all;
    }

    private static Map<String, Object> without(
            final Map<String, Object> fields, final String name) {
        final Map<String, Object> all = new LinkedHashMap<>(fields);
        all.remove(name);
        return all;
    }

    private static Map<String, Object> call(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        return client.answer(method, fields, java.time.Duration.ofMinutes(2));
    }

    private static ContractException refused(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        final Outcome outcome = outcome(client, method, fields);
        assertThat(outcome.error()).as(method + " " + fields + " is refused").isNotNull();
        return new ContractException(
                java.util.Objects.requireNonNull(outcome.error()), 400, outcome.fields());
    }

    private static void invalid(
            final DaemonClient client,
            final String method,
            final Map<String, Object> fields,
            final String field) {
        final ContractException refused = refused(client, method, fields);
        assertThat(refused.error()).as(method + " " + fields).isEqualTo(INVALID);
        assertThat(refused.parameters())
                .as(method + " " + fields + " names the field it cannot read")
                .isEqualTo(Map.of("parameter", field));
    }

    private static void error(
            final DaemonClient client,
            final String method,
            final Map<String, Object> fields,
            final String error,
            final Map<String, Object> parameters) {
        final ContractException refused = refused(client, method, fields);
        assertThat(refused.error()).as(method + " " + fields).isEqualTo(error);
        assertThat(refused.parameters()).as(method + " " + fields).isEqualTo(parameters);
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        // Git for real, so the gate reads a real mirror; nothing else runs, podman least of all.
        final FakeCommandRunner others = new FakeCommandRunner();
        final ProcessCommandRunner real = new ProcessCommandRunner();
        return new PoreloContext(
                        command -> {
                            ran.add(command.describe());
                            return GitCalls.isGit(command)
                                    ? real.run(gitAlone(command))
                                    : others.run(command);
                        },
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** The command with git kept from the machine's own configuration. */
    private static Command gitAlone(final Command command) {
        final Map<String, String> environment = new LinkedHashMap<>(command.environment());
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        return command.withEnvironment(environment);
    }

    private void record(final String container) throws Exception {
        final Path state = context.paths().tasks().taskRecord(container);
        Sidecar.recordId(state, "a".repeat(64));
        Files.setPosixFilePermissions(
                state, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "ruleset.nft",
                        "porelo",
                        context.paths().tasks().containerState(container).toString(),
                        "t",
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
    }

    private static void commit(final Path in, final String message) {
        git(
                in,
                "-c",
                "user.email=t@example.com",
                "-c",
                "user.name=T",
                "commit",
                "-q",
                "--allow-empty",
                "-m",
                message);
    }

    private static String git(final Path in, final String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git", "-C", in.toString()));
        command.addAll(List.of(arguments));
        final CommandResult result =
                new ProcessCommandRunner()
                        .run(
                                new Command(
                                        command,
                                        null,
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1"),
                                        null));
        assertThat(result.successful())
                .as(String.join(" ", command) + ": " + result.standardError())
                .isTrue();
        return result.standardOutput().strip();
    }
}
