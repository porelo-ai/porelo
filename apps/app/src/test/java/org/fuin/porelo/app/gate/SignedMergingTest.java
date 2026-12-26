package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.AgentPublicKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.task.CommitSignatureCheck;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.IncomingMerge;
import org.fuin.porelo.gate.MergeRefused;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/**
 * A person signs on their own computer what waits on another machine: with their own name and key,
 * once per preparation, and only in the repository their organization names.
 */
class SignedMergingTest {

    private static final String ADDRESS = "https://forge.example/shop/shop.git";

    private static final String SECRET = "s3cret-token";

    @RegisterExtension final TestSshAgent agents = new TestSshAgent();

    @TempDir Path directory;

    private final ProcessCommandRunner plain = new ProcessCommandRunner();

    private final List<String> lent = new ArrayList<>();

    private Path upstream;

    private Path work;

    private Path home;

    private @Nullable String socket;

    private @Nullable String expected = "git@forge.example:shop/shop";

    private SignedMerging.@Nullable Person card;

    private CredentialDeclarations.Outcome outcome = CredentialDeclarations.Outcome.READY;

    private Instant now = Instant.parse("2026-01-01T10:00:00Z");

    private String key = "";

    @BeforeEach
    void machine() throws IOException, InterruptedException {
        upstream = directory.resolve("upstream.git");
        work = directory.resolve("work");
        home = Files.createDirectory(directory.resolve("home"));
        git("init", "-q", "--bare", "-b", "main", upstream.toString());
        git("init", "-q", "-b", "main", work.toString());
        commit("project.yml", "name: shop\n");
        at("push", "-q", upstream.toString(), "main");
        at("checkout", "-q", "-b", "change");
        commit("project.yml", "name: shop\nclass: online\n");

        final Path file = directory.resolve("key");
        plain.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-t",
                        "ed25519",
                        "-N",
                        "",
                        "-C",
                        "work key",
                        "-f",
                        file.toString()));
        socket = directory.resolve("agent").toString();
        agents.start(Path.of(socket));
        plain.runOrFail(
                Command.of("ssh-add", "-q", file.toString())
                        .withEnvironment(Map.of("SSH_AUTH_SOCK", socket)));
        key = AgentPublicKeys.validated(Files.readString(Path.of(file + ".pub")).strip());
        Files.writeString(
                home.resolve(".gitconfig"),
                "[user]\n\tname = A Person\n\temail = person@example.org\n\tsigningkey = key::"
                        + key
                        + "\n[gpg]\n\tformat = ssh\n");
    }

    private CommandResult git(final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return plain.runOrFail(
                Command.of(all)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL", "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM", "1",
                                        "GIT_AUTHOR_NAME", "agent",
                                        "GIT_AUTHOR_EMAIL", "agent@example.org",
                                        "GIT_COMMITTER_NAME", "agent",
                                        "GIT_COMMITTER_EMAIL", "agent@example.org")));
    }

    private String at(final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("-C", work.toString()));
        all.addAll(List.of(arguments));
        return git(all.toArray(String[]::new)).trimmedOutput();
    }

    private void commit(final String file, final String text) throws IOException {
        Files.writeString(work.resolve(file), text);
        at("add", file);
        at("commit", "-q", "-m", file);
    }

    private String upstreamMain() {
        return git("--git-dir", upstream.toString(), "rev-parse", "main").trimmedOutput();
    }

    private byte[] bundle() throws IOException {
        final Path file = directory.resolve("change.bundle");
        at("bundle", "create", "-q", file.toString(), "change", "^main");
        return Files.readAllBytes(file);
    }

    /** The repository at its address is one on this disk: nothing here reaches a network. */
    private CommandResult here(final Command command) {
        final Map<String, String> environment = new LinkedHashMap<>(command.environment());
        if (command.arguments().contains("config")) {
            // The tests' own environment takes a person's configuration away from every git.
            environment.put("GIT_CONFIG_GLOBAL", home.resolve(".gitconfig").toString());
        }
        if (command.arguments().contains(ADDRESS)) {
            assertThat(environment).containsEntry("GIT_ALLOW_PROTOCOL", "https");
            environment.put("GIT_ALLOW_PROTOCOL", "file");
        }
        return plain.run(
                new Command(
                                command.arguments().stream()
                                        .map(each -> each.equals(ADDRESS) ? upstream + "" : each)
                                        .toList(),
                                command.workingDirectory(),
                                environment,
                                command.input(),
                                command.inheritsEnvironment())
                        .withTimeout(java.time.Duration.ofSeconds(60)));
    }

    private final GitCredentials lending =
            url -> {
                lent.add(url);
                return new GitCredentials.Lease() {
                    @Override
                    public Map<String, String> environment() {
                        return Map.of("LENT", SECRET);
                    }

                    @Override
                    public List<String> arguments() {
                        return List.of();
                    }

                    @Override
                    public void close() {
                        // Nothing was taken out.
                    }
                };
            };

    private static @Nullable String judged(final byte[] commit, final String line) {
        try {
            CommitSignatureCheck.check(commit, List.of("person " + line));
            return null;
        } catch (final CommitSignatureCheck.Refused ex) {
            return ex.reason().word();
        } catch (final TaskSignatureCheck.Impossible ex) {
            throw new AssertionError(ex);
        }
    }

    private PoreloContext context() {
        return new PoreloContext(
                this::here,
                new PoreloPaths(XdgPaths.of(name -> null, home), home.resolve("bin")),
                arguments -> 0,
                name -> name.equals("SSH_AUTH_SOCK") ? socket : null);
    }

    private SignedMerging merging() {
        return new SignedMerging(
                context(),
                new SignedMerging.Parts(
                        lending,
                        address ->
                                new CredentialDeclarations.Check(outcome, null, "", "declare one"),
                        project -> expected,
                        () -> card,
                        SignedMergingTest::judged,
                        new Clock() {
                            @Override
                            public ZoneId getZone() {
                                return ZoneOffset.UTC;
                            }

                            @Override
                            public Clock withZone(final ZoneId zone) {
                                return this;
                            }

                            @Override
                            public Instant instant() {
                                return now;
                            }
                        }));
    }

    private SignedMerging.Asked asked(final String address) throws IOException {
        return new SignedMerging.Asked(
                "shop", "task-1", at("rev-parse", "change"), bundle(), address, null);
    }

    private String made(final SignedMerging merging, final SignedMerging.Prepared prepared) {
        final IncomingMerge.Shown shown = prepared.shown();
        final SignedMerging.Made made =
                merging.make(
                        prepared.id(),
                        shown.commit(),
                        shown.branchCommit(),
                        prepared.keys().getFirst().fingerprint());
        assertThat(made.branch()).isEqualTo("main");
        return made.commit();
    }

    private List<Path> folders() throws IOException {
        final Path root = home.resolve(".local/state/porelo/signed-merges");
        if (!Files.exists(root)) {
            return List.of();
        }
        try (Stream<Path> all = Files.list(root)) {
            return all.toList();
        }
    }

    @Test
    void aPersonMergesWhatTheySawWithTheirOwnNameAndKey() throws IOException {
        final SignedMerging merging = merging();
        final SignedMerging.Prepared prepared = merging.prepare(asked(ADDRESS));
        assertThat(prepared.keys())
                .containsExactly(
                        new SignedMerging.Key(
                                key, AgentPublicKeys.fingerprint(key), "work key", true));
        assertThat(prepared.keys().getFirst().type()).isEqualTo("ssh-ed25519");
        assertThat(folders()).hasSize(1);

        final String merge = made(merging, prepared);

        assertThat(upstreamMain()).isEqualTo(merge);
        assertThat(
                        git(
                                        "--git-dir",
                                        upstream.toString(),
                                        "log",
                                        "-1",
                                        "--format=%P|%an <%ae>",
                                        merge)
                                .trimmedOutput())
                .isEqualTo(
                        prepared.shown().branchCommit()
                                + " "
                                + prepared.shown().commit()
                                + "|A Person <person@example.org>");
        assertThat(lent).as("fetched and pushed").containsOnly(ADDRESS).hasSizeGreaterThan(1);
        assertThat(folders()).as("nothing stays").isEmpty();
        assertThatThrownBy(() -> made(merging, prepared))
                .as("one use")
                .isInstanceOf(MergeRefused.Gone.class);
    }

    @Test
    void aRepositoryTheOrganizationDoesNotNameIsRefusedBeforeACredentialIsLent()
            throws IOException {
        expected = "https://forge.example/shop/other";
        final SignedMerging.Asked asked = asked(ADDRESS);
        assertThatThrownBy(() -> merging().prepare(asked))
                .isInstanceOfSatisfying(
                        MergeRefused.NotTheProjects.class,
                        ex -> assertThat(ex.expected()).isEqualTo(expected));
        assertThat(lent).isEmpty();
        assertThat(folders()).isEmpty();
    }

    @Test
    void anAddressThatIsNotPlainHttpsIsRefusedWithoutItsTextBeforeAnythingIsAsked()
            throws IOException {
        for (final String each :
                List.of(
                        "http://forge.example/shop",
                        "ssh://git@forge.example/shop",
                        "https://" + SECRET + "@forge.example/shop",
                        "https://forge.example/shop?token=" + SECRET,
                        "https://forge.example/shop#" + SECRET,
                        "https://forge.example/a b " + SECRET,
                        "/srv/shop")) {
            final SignedMerging.Asked asked = asked(each);
            assertThatThrownBy(() -> merging().prepare(asked))
                    .as(each)
                    .isInstanceOfSatisfying(
                            MergeRefused.NotTaken.class,
                            ex -> {
                                assertThat(ex.parameter()).isEqualTo("address");
                                final java.io.StringWriter all = new java.io.StringWriter();
                                ex.printStackTrace(new java.io.PrintWriter(all));
                                assertThat(all.toString()).doesNotContain(SECRET);
                            });
        }
        assertThat(lent).isEmpty();
    }

    @Test
    void aWrongValueLeavesThePreparationStanding() throws IOException {
        final SignedMerging merging = merging();
        final SignedMerging.Prepared prepared = merging.prepare(asked(ADDRESS));
        final IncomingMerge.Shown shown = prepared.shown();
        final String print = prepared.keys().getFirst().fingerprint();
        final String other = "0".repeat(40);
        final Map<String, Runnable> wrong =
                Map.of(
                        "commit",
                                () ->
                                        merging.make(
                                                prepared.id(), other, shown.branchCommit(), print),
                        "branchCommit",
                                () -> merging.make(prepared.id(), shown.commit(), other, print),
                        "fingerprint",
                                () ->
                                        merging.make(
                                                prepared.id(),
                                                shown.commit(),
                                                shown.branchCommit(),
                                                "SHA256:none"));
        wrong.forEach(
                (parameter, call) ->
                        assertThatThrownBy(call::run)
                                .isInstanceOfSatisfying(
                                        MergeRefused.NotTaken.class,
                                        ex -> assertThat(ex.parameter()).isEqualTo(parameter)));
        assertThat(made(merging, prepared)).isEqualTo(upstreamMain());
    }

    @Test
    void aPreparationEndsWithItsTimeAndARefusedOneLeavesNothing() throws IOException {
        final SignedMerging merging = merging();
        final SignedMerging.Prepared prepared = merging.prepare(asked(ADDRESS));
        final String before = upstreamMain();
        now = now.plus(SignedMerging.KEPT);

        assertThatThrownBy(() -> made(merging, prepared)).isInstanceOf(MergeRefused.Gone.class);
        assertThat(folders()).isEmpty();
        assertThat(upstreamMain()).isEqualTo(before);

        final SignedMerging.Asked moved =
                new SignedMerging.Asked("shop", "task-1", before, bundle(), ADDRESS, null);
        assertThatThrownBy(() -> merging.prepare(moved)).isInstanceOf(MergeRefused.Moved.class);
        assertThat(folders()).isEmpty();

        final SignedMerging.Prepared unshown = merging.prepare(asked(ADDRESS));
        merging.discard(unshown.id());
        assertThat(folders()).as("one that was not shown").isEmpty();
        assertThatThrownBy(() -> made(merging, unshown)).isInstanceOf(MergeRefused.Gone.class);

        merging.prepare(asked(ADDRESS));
        assertThat(folders()).hasSize(1);
        SignedMerging.clear(context());
        assertThat(folders()).as("what an earlier daemon left").isEmpty();
    }

    @Test
    void withoutAnAgentOrAKeyOrAnAuthorOrACredentialNothingIsFetched() throws IOException {
        final SignedMerging.Asked asked = asked(ADDRESS);
        outcome = CredentialDeclarations.Outcome.VAULT_LOCKED;
        assertThatThrownBy(() -> merging().prepare(asked))
                .isInstanceOfSatisfying(
                        MergeRefused.NoCredential.class,
                        ex -> assertThat(ex.outcome()).isEqualTo("VAULT_LOCKED"));

        final String served = socket;
        plain.runOrFail(
                Command.of("ssh-add", "-q", "-D").withEnvironment(Map.of("SSH_AUTH_SOCK", served)));
        assertThatThrownBy(() -> merging().prepare(asked))
                .isInstanceOf(MergeRefused.NoKey.class)
                .hasMessageContaining("passphrase");
        socket = directory.resolve("nobody").toString();
        assertThatThrownBy(() -> merging().prepare(asked))
                .isInstanceOf(MergeRefused.NoKey.class)
                .hasMessageContaining("SSH_AUTH_SOCK");

        Files.delete(home.resolve(".gitconfig"));
        assertThatThrownBy(() -> merging().prepare(asked))
                .isInstanceOf(MergeRefused.NoAuthor.class);
        assertThat(lent).isEmpty();
    }

    @Test
    void thePersonsCardNamesThemWhereGitDoesNot() throws IOException {
        Files.delete(home.resolve(".gitconfig"));
        card = new SignedMerging.Person("Card Holder", "card@example.org");
        final SignedMerging merging = merging();
        final SignedMerging.Prepared prepared = merging.prepare(asked(ADDRESS));
        assertThat(prepared.keys()).noneMatch(SignedMerging.Key::configured);

        assertThat(
                        git(
                                        "--git-dir",
                                        upstream.toString(),
                                        "log",
                                        "-1",
                                        "--format=%an <%ae>",
                                        made(merging, prepared))
                                .trimmedOutput())
                .isEqualTo("Card Holder <card@example.org>");
    }
}
