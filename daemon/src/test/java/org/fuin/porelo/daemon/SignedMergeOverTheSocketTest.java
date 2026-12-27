package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.AgentPublicKeys;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergeMakeRequest;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareAnswer;
import org.fuin.porelo.contracts.daemon.gate.SignedMergePrepareRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.testing.DaemonClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm: the window shows a merge and the person signs it, and the daemon it talks to answers
 * otherwise than the contract says, or the merge is not on the branch.
 */
class SignedMergeOverTheSocketTest {

    private static final String ADDRESS = "https://forge.example/shop/shop";

    private static final Duration LONG = Duration.ofMinutes(1);

    @RegisterExtension final TestSshAgent agents = new TestSshAgent();

    @TempDir Path dir;

    private final ProcessCommandRunner plain = new ProcessCommandRunner();

    private Path upstream;

    private Path work;

    private Path home;

    private Path agent;

    @BeforeEach
    void aWaitingChangeAndAPersonWithAKey() throws IOException, InterruptedException {
        upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        home = Files.createDirectory(dir.resolve("home"));
        agent = dir.resolve("agent");
        git("init", "-q", "--bare", "-b", "main", upstream.toString());
        git("init", "-q", "-b", "main", work.toString());
        commit("name: shop\n");
        at("push", "-q", upstream.toString(), "main");
        at("checkout", "-q", "-b", "change");
        commit("name: shop\nclass: online\n");

        final Path key = dir.resolve("key");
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
                        key.toString()));
        agents.start(agent);
        plain.runOrFail(
                Command.of("ssh-add", "-q", key.toString())
                        .withEnvironment(Map.of("SSH_AUTH_SOCK", agent.toString())));
        Files.writeString(
                home.resolve(".gitconfig"),
                "[user]\n\tname = A Person\n\temail = person@example.org\n\tsigningkey = key::"
                        + AgentPublicKeys.validated(
                                Files.readString(dir.resolve("key.pub")).strip())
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

    private void commit(final String text) throws IOException {
        Files.writeString(work.resolve("project.yml"), text);
        at("add", "project.yml");
        at("commit", "-q", "-m", "project.yml");
    }

    private String main() {
        return git("--git-dir", upstream.toString(), "rev-parse", "main").trimmedOutput();
    }

    /** The repository at its address is one on this disk: nothing here reaches a network. */
    private CommandResult here(final Command command) {
        if (!List.of("git", "/usr/bin/prlimit", "ssh-add", "ssh-keygen")
                .contains(command.program())) {
            return plain.run(Command.of("false"));
        }
        final Map<String, String> environment = new LinkedHashMap<>(command.environment());
        if (command.arguments().contains("config")) {
            // The tests' own environment takes a person's configuration away from every git.
            environment.put("GIT_CONFIG_GLOBAL", home.resolve(".gitconfig").toString());
        }
        if (command.arguments().contains(ADDRESS)) {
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
                        .withTimeout(LONG));
    }

    private PoreloContext person() throws IOException {
        final PoreloContext context =
                new PoreloContext(
                        this::here,
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                "XDG_RUNTIME_DIR".equals(name)
                                                        ? dir.resolve("run").toString()
                                                        : null,
                                        home),
                                home.resolve("bin")),
                        arguments -> 0,
                        name -> "SSH_AUTH_SOCK".equals(name) ? agent.toString() : null);
        final Credential forge =
                new Credential(
                        "forge",
                        Credential.Instance.at("git", "https://forge.example"),
                        new Credential.Scope("git", List.of()),
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "person"),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        Files.writeString(dir.resolve("token"), "marker").toString(),
                        null,
                        false);
        final Path registry = context.paths().vault().credentialRegistry();
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, Json.write(Map.of("credentials", List.of(forge.asMap()))));
        return context;
    }

    @Test
    void aWaitingChangeIsShownSignedAndPushedAndABranchThatMovedIsNamed() throws Exception {
        final Path file = dir.resolve("change.bundle");
        at("bundle", "create", "-q", file.toString(), "change", "^main");
        final Map<String, Object> change =
                SignedMergePrepareRequest.builder()
                        .project("shop")
                        .name("task-1")
                        .commit(at("rev-parse", "change"))
                        .bundle(Base64.getEncoder().encodeToString(Files.readAllBytes(file)))
                        .address(ADDRESS)
                        .build()
                        .toDocument();
        try (DaemonSocket server = PoreloDaemon.serving(person(), dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(dir.resolve("porelod.sock"))) {
                final SignedMergePrepareAnswer overtaken = shown(client, change);
                assertThat(overtaken.branchCommit()).isEqualTo(main());
                at("checkout", "-q", "main");
                at("commit", "-q", "--allow-empty", "-m", "somebody else's");
                at("push", "-q", upstream.toString(), "main");
                final String now = main();

                final ContractException moved =
                        catchThrowableOfType(
                                ContractException.class,
                                () -> client.call("SignedMergeMake", make(overtaken), LONG));

                assertThat(moved.error()).isEqualTo("BranchMoved");
                assertThat(moved.parameters()).isEqualTo(Map.of("branch", "main", "now", now));
                assertThat(main()).isEqualTo(now);

                final SignedMergePrepareAnswer shown = shown(client, change);
                assertThat(shown.diff()).contains("+class: online");
                assertThat(shown.keys())
                        .singleElement()
                        .satisfies(
                                key -> {
                                    assertThat(key.comment()).isEqualTo("work key");
                                    assertThat(key.configured()).isTrue();
                                });

                final SignedMergeMakeAnswer made =
                        SignedMergeMakeAnswer.read(
                                        client.call("SignedMergeMake", make(shown), LONG))
                                .orThrow();

                assertThat(made.branch()).isEqualTo("main");
                assertThat(main()).isEqualTo(made.merge());
                assertThat(at("fetch", "-q", upstream.toString(), "main")).isEmpty();
                assertThat(at("log", "-1", "--format=%P|%an", "FETCH_HEAD"))
                        .isEqualTo(now + " " + shown.commit() + "|A Person");
                assertThat(at("cat-file", "commit", "FETCH_HEAD"))
                        .contains("-----BEGIN SSH SIGNATURE-----");
            }
        }
    }

    // Harm: a merge another key signed, or none, reaches the branch as the person's own.
    @Test
    void onlyTheChosenKeysSignatureIsTaken() throws Exception {
        final Path other = dir.resolve("other");
        plain.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", other.toString()));
        final String chosen =
                AgentPublicKeys.validated(Files.readString(dir.resolve("key.pub")).strip());

        assertThat(SignedMergeMethods.judged(signedWith(dir.resolve("key")), chosen)).isNull();
        assertThat(SignedMergeMethods.judged(signedWith(other), chosen)).isNotNull();
        at("commit", "-q", "--allow-empty", "-m", "unsigned");
        assertThat(SignedMergeMethods.judged(newest(), chosen)).isNotNull();
    }

    private byte[] signedWith(final Path key) {
        at(
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "--allow-empty",
                "-m",
                "signed");
        return newest();
    }

    private byte[] newest() {
        return git("-C", work.toString(), "cat-file", "commit", "HEAD")
                .standardOutput()
                .getBytes(StandardCharsets.UTF_8);
    }

    private static SignedMergePrepareAnswer shown(
            final DaemonClient client, final Map<String, Object> change) throws Exception {
        return SignedMergePrepareAnswer.read(client.call("SignedMergePrepare", change, LONG))
                .orThrow();
    }

    private static Map<String, Object> make(final SignedMergePrepareAnswer shown) {
        return SignedMergeMakeRequest.builder()
                .preparation(shown.preparation())
                .commit(shown.commit())
                .branchCommit(shown.branchCommit())
                .fingerprint(shown.keys().getFirst().fingerprint())
                .build()
                .toDocument();
    }
}
