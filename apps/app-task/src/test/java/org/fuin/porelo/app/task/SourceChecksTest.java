package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.RepositoryAddress;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.SourceRemote;
import org.fuin.porelo.gate.SubtreeHistory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whether each source of a checkout can take part in a start; the sources are real repositories.
 */
class SourceChecksTest {

    private static final String TASK = "porelo/t";

    /** A remote address; the runner answers for it from the repository it stands for. */
    private static final String FORGE = "https://forge.example/acme/lib.git";

    @TempDir Path dir;

    private final CommandRunner real = new ProcessCommandRunner();

    private final List<String> asked = new CopyOnWriteArrayList<>();

    private final Map<String, SourceChecks.Confirmed> confirmed = new HashMap<>();

    private String refusedPush = "";

    private UpstreamProbe.Cause cause = UpstreamProbe.Cause.UNREADABLE;

    private boolean covered = true;

    private boolean credentialMissing;

    private Path one;

    private Path two;

    private String split;

    @BeforeEach
    void sources() {
        one = repository("one");
        two = repository("two");
        split = git(one, "rev-parse", "HEAD");
        git(one, "commit", "-q", "--allow-empty", "-m", "later");
    }

    @Test
    void theChecksOfAMadeCheckoutTakeTheOrderItsSourcesWereChosenIn() {
        assertThat(
                        SourceChecks.inOrderOf(
                                List.of(named("app"), named("lib"), named("zoo")),
                                List.of("zoo", "app", "lib")))
                .extracting(SourceChecks.Check::directory)
                .containsExactly("zoo", "app", "lib");
        assertThat(SourceChecks.inOrderOf(List.of(named("app"), named("lib")), List.of()))
                .as("a checkout nobody chose sources for")
                .extracting(SourceChecks.Check::directory)
                .containsExactly("app", "lib");
    }

    private static SourceChecks.Check named(final String directory) {
        return new SourceChecks.Check(
                directory, null, null, SourceChecks.Outcome.READY, null, "", null, null, "", "");
    }

    @Test
    void aSourceThatCannotTakePartIsNeverRecorded() {
        final SourceChecks.Check refused =
                new SourceChecks.Check(
                        "lib",
                        "/srv/lib.git",
                        "main",
                        SourceChecks.Outcome.ADDRESS_UNCONFIRMED,
                        null,
                        "",
                        null,
                        null,
                        "a".repeat(40),
                        "c".repeat(40));

        assertThatThrownBy(
                        () -> SourceChecks.recorded("c".repeat(40), List.of(refused), "porelo/t"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCheckoutWithoutASubtreeHasNoSourceEvenWithASubmodule() {
        assertThat(
                        check(
                                new SubtreeHistory.Reading(
                                        "c", List.of(), List.of(), List.of("m"), false)))
                .isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    void aConfirmedSourceOnThisMachineIsReadyWithItsPushUnchecked() {
        confirmed.put("lib", at(one));

        final SourceChecks.Check check = only(check(reading(found("lib", split))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(check.pushChecked()).isFalse();
        assertThat(check.address()).isEqualTo(one.toString());
        assertThat(check.split()).isEqualTo(split);
        assertThat(asked).noneMatch(command -> command.contains(" push "));
    }

    @Test
    void anAddressARemoteSuggestsIsNamedAndNeverAsked() {
        final SourceChecks.Check check =
                only(
                        check(
                                reading(
                                        found(
                                                "lib",
                                                split,
                                                true,
                                                new SubtreeHistory.Remote(
                                                        "up", one.toString(), "main")))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.ADDRESS_UNCONFIRMED);
        assertThat(check.address()).isEqualTo(one.toString());
        assertThat(check.branch()).isEqualTo("main");
        assertThat(check.detail()).contains("porelo task subtree-source keep 'lib'");
        assertThat(asked).isEmpty();
    }

    @Test
    void withoutOneAddressToSuggestItIsUnknown() {
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
        assertThat(
                        only(check(
                                        reading(
                                                found(
                                                        "lib",
                                                        split,
                                                        true,
                                                        new SubtreeHistory.Remote(
                                                                "a", one.toString(), null),
                                                        new SubtreeHistory.Remote(
                                                                "b", two.toString(), null)))))
                                .outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
    }

    @Test
    void anAddressThatDoesNotHoldItsCommitIsNotItsAddress() {
        confirmed.put("lib", at(two));

        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
    }

    @Test
    void aWholeHistoryIsRefused() {
        confirmed.put("lib", at(one));

        assertThat(only(check(reading(found("lib", split, false)))).outcome())
                .isEqualTo(SourceChecks.Outcome.NOT_SQUASHED);
    }

    @Test
    void aSubmoduleBesideASubtreeIsRefusedAndNoSourceIsAsked() {
        confirmed.put("lib", at(one));

        final List<SourceChecks.Check> checks =
                check(
                        new SubtreeHistory.Reading(
                                "c",
                                List.of(found("lib", split)),
                                List.of(),
                                List.of("vendored"),
                                false));

        assertThat(checks)
                .extracting(SourceChecks.Check::directory, SourceChecks.Check::outcome)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("lib", SourceChecks.Outcome.READY),
                        org.assertj.core.groups.Tuple.tuple(
                                "vendored", SourceChecks.Outcome.SUBMODULE));
        assertThat(SourceChecks.ready(checks)).isFalse();
        assertThat(asked).isEmpty();
    }

    @Test
    void aSubtreeOnlyTheCheckoutHasIsNotOnTheBase() {
        final List<SourceChecks.Check> checks =
                checks().of(
                                new SourceChecks.Asked(
                                        reading(), reading(found("lib", split)), List.of(), TASK));

        assertThat(only(checks).outcome()).isEqualTo(SourceChecks.Outcome.NOT_ON_BASE);
    }

    @Test
    void sourcesThatWouldMeetAreRefused() {
        confirmed.put("a", at(one));
        confirmed.put("b", at(one));
        assertThat(check(reading(found("a", split), found("b", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one address")
                .containsOnly(SourceChecks.Outcome.NOT_ALLOWED)
                .hasSize(2);

        confirmed.put("b", at(two));
        confirmed.put("a/b", at(two));
        assertThat(check(reading(found("a", split), found("a/b", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one directory in the other")
                .containsOnly(SourceChecks.Outcome.NOT_ALLOWED)
                .hasSize(2);

        confirmed.put("A", at(two));
        assertThat(check(reading(found("a", split), found("A", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one directory in other letters")
                .containsOnly(SourceChecks.Outcome.DIRECTORY_TAKEN)
                .hasSize(2);

        assertThat(
                        only(checks().of(
                                                new SourceChecks.Asked(
                                                        reading(found("a", split)),
                                                        null,
                                                        List.of(one.toString()),
                                                        TASK)))
                                .outcome())
                .as("the checkout's own address")
                .isEqualTo(SourceChecks.Outcome.NOT_ALLOWED);
        assertThat(asked).isEmpty();
    }

    @Test
    void aBranchThatIsMissingOrTakenIsSaid() {
        confirmed.put("lib", new SourceChecks.Confirmed(one.toString(), "gone"));
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.UNKNOWN_BRANCH);

        confirmed.put("lib", at(one));
        git(one, "branch", TASK);
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.BRANCH_TAKEN);
    }

    @Test
    void aPathWithoutARepositoryIsUnreadableInOurOwnWords() {
        confirmed.put("lib", at(dir.resolve("none")));

        final SourceChecks.Check check = only(check(reading(found("lib", split))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNREADABLE);
        assertThat(check.detail()).doesNotContain("fatal");
    }

    @Test
    void aForgesAnswerToAPushCountsOnlyWhereAnAdapterCoversIt() {
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        assertThat(only(check(reading(found("lib", split)))).pushChecked()).isTrue();

        covered = false;
        final SourceChecks.Check plain = only(check(reading(found("lib", split))));
        assertThat(plain.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(plain.pushChecked()).isFalse();
    }

    @Test
    void aForgeThatTakesNoPushRefusesTheStartWithoutItsWords() {
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        refusedPush = "marker-said: the requested URL returned error: 403";
        cause = UpstreamProbe.Cause.KEY_REFUSED;

        final SourceChecks.Check check = only(check(reading(found("lib", split))));
        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.PUSH_REFUSED);
        assertThat(check.detail()).doesNotContain("marker-said");
        assertThat(check.asMap().toString()).doesNotContain("marker-said");

        credentialMissing = true;
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.CREDENTIAL_MISSING);

        cause = UpstreamProbe.Cause.UNKNOWN_HOST_KEY;
        final SourceChecks.Check unmet = only(check(reading(found("lib", split))));
        assertThat(unmet.outcome()).isEqualTo(SourceChecks.Outcome.UNKNOWN_HOST_KEY);
        assertThat(unmet.host()).isEqualTo("forge.example");
    }

    @Test
    void theAddressIsNotInWhatAMistakenLogLineWouldPrint() {
        confirmed.put("lib", at(one));

        assertThat(only(check(reading(found("lib", split)))).toString())
                .doesNotContain(one.toString());
        assertThat(at(one).toString()).doesNotContain(one.toString());
    }

    private List<SourceChecks.Check> check(final SubtreeHistory.Reading reading) {
        return checks().of(new SourceChecks.Asked(reading, null, List.of(), TASK));
    }

    private SourceChecks checks() {
        final CommandRunner runner =
                command -> {
                    final String line = String.join(" ", command.arguments());
                    asked.add(line);
                    if (line.contains(" push ") && !refusedPush.isEmpty()) {
                        return new CommandResult(command, 128, "", refusedPush, false);
                    }
                    // The forge's address stands for the repository on this machine.
                    final List<String> mapped =
                            command.arguments().stream()
                                    .map(each -> each.equals(FORGE) ? one.toString() : each)
                                    .toList();
                    return real.run(
                            new Command(
                                            mapped,
                                            command.workingDirectory(),
                                            command.environment(),
                                            command.input(),
                                            true)
                                    .withEnvironment(Map.of("GIT_ALLOW_PROTOCOL", "file")));
                };
        return new SourceChecks(
                new SourceChecks.Parts(
                        new SourceRemote(
                                runner,
                                url -> GitCredentials.Lease.EMPTY,
                                UnaryOperator.identity(),
                                Duration.ofSeconds(30)),
                        confirmed::get,
                        (address, said) -> new UpstreamProbe.Answer(cause, "our words", ""),
                        address -> covered,
                        address -> credentialMissing ? missing(address) : null,
                        RepositoryAddress::sameUpstream));
    }

    private static MissingCredential missing(final String address) {
        return new MissingCredential(
                "git",
                null,
                new CredentialNeed(
                        Credential.Instance.at("git", address),
                        "git",
                        null,
                        NeedCredentials.PERSON,
                        null,
                        null),
                "",
                List.of("porelo", "credentials", "declare"),
                "ask-again");
    }

    private static SourceChecks.Check only(final List<SourceChecks.Check> checks) {
        assertThat(checks).hasSize(1);
        return checks.getFirst();
    }

    private static SourceChecks.Confirmed at(final Path repository) {
        return new SourceChecks.Confirmed(repository.toString(), "main");
    }

    private static SubtreeHistory.Reading reading(final SubtreeHistory.Found... found) {
        return new SubtreeHistory.Reading("c", List.of(found), List.of(), List.of(), false);
    }

    private static SubtreeHistory.Found found(final String directory, final String split) {
        return found(directory, split, true);
    }

    private static SubtreeHistory.Found found(
            final String directory,
            final String split,
            final boolean squashed,
            final SubtreeHistory.Remote... remotes) {
        return new SubtreeHistory.Found(directory, split, "c", squashed, List.of(remotes));
    }

    private Path repository(final String name) {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "commit", "-q", "--allow-empty", "-m", name);
        assertThat(Files.isDirectory(made.resolve(".git"))).isTrue();
        return made;
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .in(where)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_AUTHOR_NAME", "T",
                                                "GIT_AUTHOR_EMAIL", "t@example.org",
                                                "GIT_COMMITTER_NAME", "T",
                                                "GIT_COMMITTER_EMAIL", "t@example.org")))
                .standardOutput()
                .strip();
    }
}
