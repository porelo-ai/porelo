package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a start lacks of the person is said before anything is made, with the line that helps. */
class StartNeedsTest {

    private static final String SHOP = "https://forge.example/you/shop.git";

    private static final URI PULL_REQUEST = URI.create("https://forge.example/you/shop/pull/7");

    @TempDir Path dir;

    private boolean elsewhere;

    private @Nullable Path agent = Path.of("/run/agent.sock");

    private boolean certifies = true;

    private boolean another;

    private final List<Credential> records = new ArrayList<>();

    private List<String> functions = List.of("read", "comment", "sign-in");

    private List<ForgeAdapters.Described> adapters() {
        return List.of(
                new ForgeAdapters.Described("git", true, ForgeContracts.GIT, null),
                new ForgeAdapters.Described(
                        "forge-a",
                        false,
                        AdapterDescription.of(
                                "forge-a",
                                List.of("https://forge.example/"),
                                AdapterDescription.Service.of(
                                        ForgeContracts.REVIEW,
                                        List.of("token"),
                                        functions.toArray(String[]::new))),
                        null));
    }

    private StartNeeds needs() {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0);
        return new StartNeeds(
                new StartNeeds.Parts() {
                    @Override
                    public boolean certifiedElsewhere() {
                        return elsewhere;
                    }

                    @Override
                    public @Nullable Path agent() {
                        return agent;
                    }

                    @Override
                    public boolean certifies(final Path asked) {
                        return certifies;
                    }

                    @Override
                    public boolean holdsAnother() {
                        return another;
                    }

                    @Override
                    public Path home() {
                        return Path.of("/home/you");
                    }

                    @Override
                    public NeedCredentials credentials() {
                        return new NeedCredentials(
                                context,
                                () -> new CredentialRegistry(records),
                                StartNeedsTest.this::adapters);
                    }

                    @Override
                    public List<ForgeAdapters.Described> adapters() {
                        return StartNeedsTest.this.adapters();
                    }
                });
    }

    private StartNeeds.Missing onlineLacks(final String address) {
        final StartNeeds.Missing missing =
                catchThrowableOfType(StartNeeds.Missing.class, () -> needs().refuseOnline(address));
        assertThat(missing).as("an online start to %s", address).isNotNull();
        return missing;
    }

    private void stored(final String address) {
        records.add(
                TestCredentials.of(
                        "at-forge-example",
                        "token",
                        address,
                        null,
                        "git",
                        Credential.Source.VAULT));
    }

    // Harm: an online task starts unsigned, so its comments are held and nobody is told.
    @Test
    void withoutAKeyThatCertifiesTheLineThatAddsOneIsNamedBeforeAnyCredential() {
        certifies = false;

        final StartNeeds.Missing none = onlineLacks(SHOP);
        assertThat(none.reason()).isEqualTo(StartRefusal.CERTIFICATION_REFUSED);
        assertThat(none.need()).isNull();
        assertThat(none.command()).containsExactly("ssh-add", "/home/you/.ssh/id_ed25519");
        assertThat(none).hasMessageContaining("ssh-add /home/you/.ssh/id_ed25519");

        another = true;
        assertThat(onlineLacks(SHOP))
                .as("a key of another kind")
                .hasMessageContaining("another kind")
                .hasMessageContaining("Ed25519");

        agent = null;
        assertThat(onlineLacks(SHOP)).hasMessageContaining("SSH_AUTH_SOCK");
    }

    // Harm: a start on a host is refused for a key only the person's own computer holds.
    @Test
    void whereThePersonsComputerCertifiesNoKeyIsAskedHere() {
        certifies = false;
        elsewhere = true;

        assertThatCode(() -> needs().refuseOnline("/srv/shop.git")).doesNotThrowAnyException();
    }

    // Harm: the task works for an hour and its first push is refused.
    @Test
    void aForgeNoCredentialPushesToIsNamedWithItsOwnSignInUntilOneIsStored() {
        final StartNeeds.Missing missing = onlineLacks(SHOP);
        assertThat(missing.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(missing.need()).isEqualTo(StartNeeds.Need.PUSH);
        assertThat(missing.address()).isEqualTo("https://forge.example/");
        assertThat(missing.command())
                .containsExactly(
                        "porelo",
                        "credentials",
                        "sign-in",
                        "--instance",
                        "forge-a@https://forge.example/");

        stored("https://forge.example/");
        assertThatCode(() -> needs().refuseOnline(SHOP)).doesNotThrowAnyException();
    }

    // Harm: the line names a sign-in the adapter does not have, or replaces a stored record.
    @Test
    void withoutASignInTheLineStoresATokenUnderAnIdNoRecordHas() {
        functions = List.of("read", "comment");
        assertThat(onlineLacks(SHOP).command())
                .contains("declare", "forge-a@https://forge.example/", "at-forge-example");

        stored("https://elsewhere.example/");
        assertThat(onlineLacks(SHOP).command()).contains("at-forge-example-2");

        assertThat(onlineLacks("https://unknown.example/you/shop.git").command())
                .as("no adapter covers it")
                .contains("declare", "git@https://unknown.example/");
    }

    // Harm: a repository on this machine, or one the key opens, waits for a token it never needs.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/srv/shop.git",
                "file:///srv/shop.git",
                "git@forge.example:you/shop.git",
                "ssh://git@forge.example/you/shop.git"
            })
    void anAddressThatTakesNoTokenAsksForNone(final String address) {
        assertThatCode(() -> needs().refuseOnline(address)).doesNotThrowAnyException();
    }

    // Harm: a review starts and cannot read its pull request, or a forge nobody knows is said to
    // lack a credential.
    @Test
    void aPullRequestNoCredentialReadsIsNamedAndAnUnknownForgeLeftToThePlacesCheck() {
        final StartNeeds.Missing missing =
                catchThrowableOfType(
                        StartNeeds.Missing.class,
                        () -> needs().refusePullRequest(PULL_REQUEST, null, Set.of()));
        assertThat(missing.need()).isEqualTo(StartNeeds.Need.REVIEW);
        assertThat(missing.address()).isEqualTo("https://forge.example/");
        assertThat(missing.command()).contains("sign-in", "forge-a@https://forge.example/");

        assertThatCode(
                        () ->
                                needs().refusePullRequest(
                                                URI.create("https://unknown.example/a/b/pull/1"),
                                                null,
                                                Set.of()))
                .doesNotThrowAnyException();

        reviewer("mine", null);
        assertThatCode(() -> needs().refusePullRequest(PULL_REQUEST, null, Set.of()))
                .as("a public repository needs none to fetch")
                .doesNotThrowAnyException();
    }

    private void reviewer(final String id, final Credential.@Nullable Scope scope) {
        final Credential token =
                TestCredentials.of(
                        id,
                        "token",
                        "https://forge.example/",
                        null,
                        "any",
                        Credential.Source.VAULT);
        records.add(
                new Credential(
                        token.id(),
                        Credential.Instance.at("forge-a", "https://forge.example/"),
                        scope,
                        token.holder(),
                        null,
                        token.kind(),
                        token.parameters(),
                        token.carried(),
                        token.source(),
                        null,
                        null,
                        false));
    }

    // Harm: a review runs for an hour, and the comments the person releases cannot be sent.
    @ParameterizedTest
    @CsvSource({"OPEN_THREADS, thread-open", "REPLY, comment", "RESOLVE_THREADS, thread-resolve"})
    void aTaskThatMayWriteThereNeedsARecordThatDoes(final Right right, final String function) {
        reviewer("reads", new Credential.Scope("review", List.of("read")));

        final StartNeeds.Missing missing =
                catchThrowableOfType(
                        StartNeeds.Missing.class,
                        () -> needs().refusePullRequest(PULL_REQUEST, null, Set.of(right)));
        assertThat(missing).as("a record that reads alone, for %s", right).isNotNull();
        assertThat(missing.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(missing.need()).isEqualTo(StartNeeds.Need.REVIEW);
        assertThat(missing.address()).isEqualTo("https://forge.example/");
        assertThat(missing.command()).contains("sign-in", "forge-a@https://forge.example/");
        assertThat(missing).hasMessageContaining(function);

        assertThatCode(
                        () ->
                                needs().refusePullRequest(
                                                PULL_REQUEST, null, Set.of(Right.PUSH, Right.DONE)))
                .as("a task that only reads there")
                .doesNotThrowAnyException();

        reviewer("writes", new Credential.Scope("review", List.of(function)));
        assertThatCode(() -> needs().refusePullRequest(PULL_REQUEST, null, Set.of(right)))
                .doesNotThrowAnyException();

        reviewer("writes-too", new Credential.Scope("review", List.of(function)));
        assertThatCode(() -> needs().refusePullRequest(PULL_REQUEST, null, Set.of(right)))
                .as("several that answer are no refusal here")
                .doesNotThrowAnyException();
    }

    // Harm: a task run again names no right, and its comments cannot be sent.
    @Test
    void aTaskRunAgainCountsWithTheRightsItRecorded() {
        final TaskBranch.Recorded there =
                new TaskBranch.Recorded(
                        "shop", null, TaskParts.anothersWork(Set.of(Right.OPEN_THREADS)));

        assertThat(StartNeeds.rights(null, there)).containsExactly(Right.OPEN_THREADS);
        assertThat(StartNeeds.rights(Set.of(Right.REPLY), there)).containsExactly(Right.REPLY);
        assertThat(StartNeeds.rights(null, null)).isEmpty();
    }
}
