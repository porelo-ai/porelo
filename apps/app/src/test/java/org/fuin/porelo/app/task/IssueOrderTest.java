package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ForgeIssuesRefused;
import org.fuin.porelo.build.api.TrackerIssue;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reads the issue a start names, with the person's credential, and gives the task its text. */
class IssueOrderTest {

    private static final String ADDRESS = "https://tracker.example/";
    private static final String TOKEN = "tracker-token-marker";

    @TempDir Path dir;

    private final List<ForgeAccess> lent = new ArrayList<>();
    private final List<Path> sockets = new ArrayList<>();
    private final List<String> screened = new ArrayList<>();
    private boolean reads = true;
    private RuntimeException failing;
    private IssueOrder.Screen filter =
            (peer, text) -> {
                screened.add(peer + " " + text);
                return Optional.empty();
            };

    private static Project project(final String more) {
        return ProjectReader.read(
                new StringReader(
                        """
                        project:
                          name: "uc"
                          security_class: "online"
                          upstream: "git@forge.example:example/uc.git"
                        image:
                          from: "ubuntu:24.04"
                        """
                                + more),
                "test.yml");
    }

    private static final String ISSUES =
            """
            issues:
              adapter: "tracker"
              address: "https://tracker.example/"
              scope: "PROJ"
            """;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0,
                name -> "TRACKER_TOKEN".equals(name) ? TOKEN : null);
    }

    private static Credential credential(final String id, final Credential.Scope exception) {
        return credential(id, exception, "token");
    }

    private static Credential credential(
            final String id, final Credential.Scope exception, final String kind) {
        return new Credential(
                id,
                new Credential.Instance("tracker", ADDRESS, null),
                exception,
                NeedCredentials.PERSON,
                "basic".equals(kind) ? new Credential.Account(null, "robin") : null,
                kind,
                Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                "TRACKER_TOKEN",
                null,
                false);
    }

    private static ForgeAdapters.Described described() {
        return new ForgeAdapters.Described(
                "tracker",
                false,
                AdapterDescription.of(
                        "tracker",
                        List.of("https://<host>/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, List.of("token"), "read"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ISSUES, List.of("token", "basic"), "read")),
                null);
    }

    private static TrackerIssue issue(final String body) {
        return new TrackerIssue(
                "PROJ-7",
                "https://tracker.example/browse/PROJ-7",
                "Make the start read its order",
                body,
                "open",
                List.of(),
                "story",
                List.of("core"),
                List.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                "v1",
                "2026-01-01T00:00:00Z",
                null,
                null,
                null,
                null,
                Map.of(),
                "PROJ",
                7L);
    }

    private IssueOrder order(final List<Credential> credentials, final TrackerIssue answer) {
        final IssueOrder.Opening opening =
                (context, adapter, socket) -> {
                    if (failing instanceof BuildReaderException ex) {
                        throw ex;
                    }
                    sockets.add(socket);
                    try {
                        // What an adapter leaves beside its socket.
                        java.nio.file.Files.writeString(
                                socket.resolveSibling("adapter.log"), "echo marker\n");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    return new IssueOrder.Tracker() {
                        @Override
                        public boolean reads() {
                            return reads;
                        }

                        @Override
                        public TrackerIssue issue(
                                final ForgeAccess access, final String reference) {
                            lent.add(access);
                            if (failing != null) {
                                throw failing;
                            }
                            return answer;
                        }

                        @Override
                        public void close() {}
                    };
                };
        final PoreloContext context = context();
        return new IssueOrder(
                context,
                opening,
                (peer, text) -> filter.refuse(peer, text),
                () ->
                        new NeedCredentials(
                                context,
                                () -> new CredentialRegistry(credentials),
                                () -> List.of(described())));
    }

    // Harm: a task starts without its order, or with words its tracker never held.
    @Test
    void givesTheIssueTextReadWithTheCredentialTheNeedFinds() throws Exception {
        final String text =
                order(List.of(credential("robin-tracker", null)), issue("The whole order.\n"))
                        .text(project(ISSUES), "PROJ-7");

        assertThat(text)
                .startsWith("# Make the start read its order\n")
                .contains("- Reference: PROJ-7", "- State: open", "The whole order.");
        assertThat(lent).containsExactly(new ForgeAccess(ADDRESS, TOKEN));
        assertThat(screened)
                .as("the text the task is given, from the tracker's host")
                .containsExactly("tracker.example " + text);
    }

    // Harm: the token a tracker echoes in an issue's body reaches the task.
    @Test
    void theTokenNeverReachesTheGivenText() throws Exception {
        final String text =
                order(List.of(credential("robin-tracker", null)), issue("echo " + TOKEN + "\n"))
                        .text(project(ISSUES), "PROJ-7");

        assertThat(text).doesNotContain(TOKEN).contains("echo [token]");
        assertThat(screened).singleElement().asString().doesNotContain(TOKEN);
    }

    // Harm: a credential kept for reviews alone is lent to the issue tracker.
    @Test
    void aCredentialForReviewsAloneDoesNotReadIssuesAtTheSameInstance() {
        final IssueOrder order =
                order(
                        List.of(
                                credential(
                                        "review-only",
                                        new Credential.Scope("review", List.of("read")))),
                        issue("x\n"));

        assertThatThrownBy(() -> order.text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED))
                .hasMessageContaining("tracker@https://tracker.example/")
                .hasMessageNotContaining(TOKEN);
        assertThat(lent).isEmpty();
    }

    @Test
    void aMissingCredentialRefusesByNameBeforeTheTrackerIsAsked() {
        assertThatThrownBy(() -> order(List.of(), issue("x\n")).text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED))
                .hasMessageContaining("no credential reads the issues at tracker@");
        assertThat(lent).isEmpty();
    }

    @Test
    void aReferenceTheTrackerDoesNotKnowRefusesByName() {
        failing = new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-404"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("does not know issue PROJ-404 (NoSuchIssue)")
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void eachRefusalOfTheTrackerSaysItsReasonAndNeverTheToken() {
        failing = ForgeIssuesRefused.refused("echoed " + TOKEN, null);

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .hasMessageContaining(
                        "refused to read issue PROJ-7 (Refused, field echoed [token])")
                .hasMessageNotContaining(TOKEN);
        failing = new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .hasMessageContaining("cannot be reached to read issue PROJ-7 (Unreachable)");
        failing = new ForgeIssuesRefused(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .hasMessageContaining("refused the credential's token");
    }

    // Harm: a body too large for a given file still fills the filter's mailbox.
    @Test
    void anIssueOverTheGivenFileBoundIsRefusedBeforeTheFilterSeesIt() {
        assertThatThrownBy(
                        () ->
                                order(
                                                List.of(credential("robin-tracker", null)),
                                                issue(
                                                        "x"
                                                                .repeat(
                                                                        org.fuin.porelo.app.base
                                                                                        .TaskGiven
                                                                                        .MOST
                                                                                + 1)))
                                        .text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("more than the 1 MiB");
        assertThat(screened).as("the filter never sees it").isEmpty();
    }

    // Harm: the screening runs with the peer "null".
    @Test
    void anIssuesAddressWithoutAHostIsRefusedByName() {
        final Project project =
                project(ISSUES).toBuilder()
                        .issues(
                                new org.fuin.porelo.core.project.IssuesInstance(
                                        "tracker", "file:///tracker/", null, "PROJ"))
                        .build();

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project, "PROJ-7"))
                .hasMessageContaining("'issues.address' names no host");
        assertThat(lent).isEmpty();
    }

    // Harm: a user and token pair is lent as if it were a token alone.
    @Test
    void aBasicCredentialIsRefusedByNameAsTheContractLendsATokenAlone() {
        assertThatThrownBy(
                        () ->
                                order(
                                                List.of(credential("robin-jira", null, "basic")),
                                                issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED))
                .hasMessageContaining("'robin-jira'")
                .hasMessageContaining("is of kind basic");
        assertThat(lent).isEmpty();
    }

    // Harm: what an adapter left in its run directory stays behind.
    @Test
    void theAdaptersRunDirectoryIsRemovedWhole() throws Exception {
        order(List.of(credential("robin-tracker", null)), issue("x\n"))
                .text(project(ISSUES), "PROJ-7");

        assertThat(sockets)
                .singleElement()
                .satisfies(s -> assertThat(s.getParent()).doesNotExist());
    }

    // Harm: an adapter that cannot read an issue is reported as a missing credential.
    @Test
    void anAdapterThatReadsNoIssueRefusesByNameBeforeACredentialIsLookedFor() {
        reads = false;

        assertThatThrownBy(() -> order(List.of(), issue("x\n")).text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("the adapter tracker does not read an issue");
        assertThat(lent).isEmpty();
    }

    @Test
    void anAdapterNotInstalledOrServingNoIssuesRefusesByNameBeforeACredentialIsLookedFor() {
        failing = new BuildReaderException("The adapter tracker offers no issues service");

        assertThatThrownBy(() -> order(List.of(), issue("x\n")).text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("tracker@https://tracker.example/ cannot be read")
                .hasMessageContaining("offers no issues service");
    }

    @Test
    void anAdapterAnsweringThatItDoesNotReadIsRefusedByName() {
        failing =
                new org.fuin.porelo.wire.adapter.FunctionNotSupported("tracker", "issues", "read");

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("answered that it does not read an issue");
    }

    // Harm: the tracker's own reference, which can hold anything, is printed unscrubbed.
    @Test
    void aWithheldIssueIsNamedByTheCallersReferenceNeverTheAdapters() {
        filter = (peer, text) -> Optional.of("rule-7");
        final TrackerIssue echoed = issue("x\n");
        final TrackerIssue named =
                new TrackerIssue(
                        TOKEN,
                        echoed.url(),
                        echoed.title(),
                        echoed.body(),
                        echoed.state(),
                        echoed.transitions(),
                        echoed.type(),
                        echoed.labels(),
                        echoed.assignees(),
                        echoed.fields(),
                        echoed.parent(),
                        echoed.children(),
                        echoed.blockedBy(),
                        echoed.version(),
                        echoed.updated(),
                        echoed.author(),
                        echoed.authorStanding(),
                        echoed.archived(),
                        echoed.closed(),
                        echoed.fieldsSet(),
                        echoed.scope(),
                        echoed.number());

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), named)
                                        .text(project(ISSUES), "PROJ-7"))
                .hasMessageContaining("withheld issue PROJ-7")
                .hasMessageNotContaining(TOKEN);
    }

    // Harm: a reference the contract refuses crashes the start after the token was read.
    @Test
    void aReferenceTheContractRefusesIsAUsageErrorBeforeAnythingIsAsked() {
        for (final String bad : List.of("PROJ 7", "PROJ?1", "P".repeat(65))) {
            final IssueOrder order =
                    order(List.of(credential("robin-tracker", null)), issue("x\n"));
            assertThatThrownBy(() -> order.text(project(ISSUES), bad))
                    .as(bad)
                    .isInstanceOfSatisfying(
                            IssueOrder.Refused.class,
                            ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.WRONG_USE));
            assertThatThrownBy(() -> order.plan(project(ISSUES), bad))
                    .as("a dry run: " + bad)
                    .isInstanceOfSatisfying(
                            IssueOrder.Refused.class,
                            ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.WRONG_USE));
        }
        assertThat(sockets).as("no adapter started").isEmpty();
        assertThat(lent).isEmpty();
    }

    // Harm: a token beside a user and password pair is never chosen.
    @Test
    void aTokenBesideABasicCredentialIsChosen() throws Exception {
        order(
                        List.of(
                                credential("robin-jira", null, "basic"),
                                credential("robin-tracker", null)),
                        issue("x\n"))
                .text(project(ISSUES), "PROJ-7");

        assertThat(lent).containsExactly(new ForgeAccess(ADDRESS, TOKEN));
    }

    @Test
    void theCredentialTheProjectNamesIsTheOneLent() throws Exception {
        final Credential other =
                new Credential(
                        "other-tracker",
                        new Credential.Instance("tracker", ADDRESS, null),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "OTHER_TOKEN",
                        null,
                        false);

        order(List.of(other, credential("robin-tracker", null)), issue("x\n"))
                .text(
                        project(
                                ISSUES.replace(
                                        "  scope:", "  credential: \"robin-tracker\"\n  scope:")),
                        "PROJ-7");

        assertThat(lent).containsExactly(new ForgeAccess(ADDRESS, TOKEN));
    }

    @Test
    void aProjectNamingNoTrackerRefusesByName() {
        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(""), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_UNREADABLE))
                .hasMessageContaining("names no issue tracker under 'issues'");
    }

    // Harm: an issue's text steers the task past the screening a review comment passes.
    @Test
    void theIssuePassesTheMessageFilterAsAReviewCommentDoesAndIsWithheldWhenRefused() {
        filter = (peer, text) -> Optional.of("rule-7");

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_WITHHELD))
                .hasMessageContaining("withheld issue PROJ-7 by its rule rule-7");
    }

    @Test
    void anIssueTheFilterCannotJudgeIsWithheld() {
        filter =
                (peer, text) -> {
                    throw new IOException("no message filter is installed to check it");
                };

        assertThatThrownBy(
                        () ->
                                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                                        .text(project(ISSUES), "PROJ-7"))
                .isInstanceOfSatisfying(
                        IssueOrder.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(StartRefusal.ISSUE_WITHHELD))
                .hasMessageContaining("could not be checked by the message filter");
    }

    @Test
    void aProjectThatTrustsItsReviewCommentsTrustsItsIssuesAlike() throws Exception {
        filter =
                (peer, text) -> {
                    throw new AssertionError("a trusted project's issue is not filtered");
                };

        final String text =
                order(List.of(credential("robin-tracker", null)), issue("x\n"))
                        .text(
                                project(
                                        ISSUES
                                                + """
                                                reviews:
                                                  adapter: "tracker"
                                                  address: "https://tracker.example/"
                                                  comments: "trusted"
                                                """),
                                "PROJ-7");

        assertThat(text).contains("PROJ-7");
    }
}
