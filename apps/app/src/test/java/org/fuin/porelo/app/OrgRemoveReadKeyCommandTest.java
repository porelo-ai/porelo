package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.organization.OrgReadKeySeams;
import org.fuin.porelo.build.api.AdminProtocol;
import org.fuin.porelo.build.api.RawForgeAdapter;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.forge.AdapterForgeReadKeys;
import org.fuin.porelo.organization.forge.InstalledForgeAdapter;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** What the command does with a forge adapter's answers; the token never leaves the lent call. */
class OrgRemoveReadKeyCommandTest {

    private static final String TOKEN = "invented-admin-token-3f9a";
    private static final String REVISION = "b".repeat(40);
    private static final String KEY = "ssh-ed25519 " + base64();

    @TempDir private Path dir;
    private final FakeReadKeys keys = new FakeReadKeys();
    private @org.jspecify.annotations.Nullable Map<String, List<Object>> raw;
    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private static String base64() {
        final byte[] name = "ssh-ed25519".getBytes(StandardCharsets.US_ASCII);
        final byte[] bytes = new byte[4 + name.length + 8];
        bytes[3] = (byte) name.length;
        System.arraycopy(name, 0, bytes, 4, name.length);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @BeforeEach
    void forge() throws IOException {
        keys.revision = REVISION;
        Files.writeString(
                dir.resolve("settings.yml"),
                "adapter: git\nsettings:\n  repository: git@forge.example.org:example-team/organization.git\n");
        Files.writeString(dir.resolve("key.pub"), KEY + " root@example-host\n");
    }

    private int run(final String input) throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .reading(
                                new StandardInput(
                                        new ByteArrayInputStream(
                                                input.getBytes(StandardCharsets.UTF_8)),
                                        false));
        final CommandLine line = PoreloCli.commandLine(context);
        final CommandLine command =
                line.getSubcommands().get("org").getSubcommands().get("remove-read-key");
        assertThat(command).as("org registers remove-read-key").isNotNull();
        OrgReadKeySeams.answering(
                command.getCommand(),
                (machine, organization, token) -> {
                    if (raw == null) {
                        return keys.askedWith(token);
                    }
                    try {
                        return AdapterForgeReadKeys.ofAddress(
                                new InstalledForgeAdapter(
                                        org.fuin.porelo.testing.Adapters.catalogOf(
                                                RawForgeAdapter.install(dir, raw),
                                                RawForgeAdapter.NAME),
                                        RawForgeAdapter.NAME,
                                        Files.createDirectories(dir.resolve("sockets")),
                                        LimitFactors.DEFAULT,
                                        held -> () -> {}),
                                organization.repository(),
                                token);
                    } catch (IOException ex) {
                        throw new AssertionError(ex);
                    }
                });
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line.execute(
                "org",
                "remove-read-key",
                "--json",
                "--settings",
                dir.resolve("settings.yml").toString(),
                "--key",
                dir.resolve("key.pub").toString());
    }

    private Map<?, ?> answer() {
        return (Map<?, ?>) Json.parse(out.toString().strip());
    }

    @Test
    void removesTheKeyTheKeyFileNamesAndAnswersTheRevision() throws Exception {
        keys.held.add(new String[] {"ssh-ed25519 AAAAother", "t"});
        keys.held.add(new String[] {KEY, "t"});

        assertThat(run(TOKEN + "\n")).as("what it said: %s", err).isZero();

        assertThat(answer()).isEqualTo(Map.of("revision", REVISION, "removed", true));
        assertThat(keys.removed).containsExactly(KEY);
        assertThat(keys.tokens).isNotEmpty().allMatch(TOKEN::equals);
        assertThat(out + err.toString()).doesNotContain(TOKEN);
    }

    @Test
    void aKeyNotThereAnswersFalse() throws Exception {
        assertThat(run(TOKEN)).as("what it said: %s", err).isZero();

        assertThat(answer().get("removed")).isEqualTo(false);
        assertThat(keys.removed).isEmpty();
    }

    @Test
    void aRefusalIsAnsweredWithItsReasonAndItsExitCode() throws Exception {
        keys.refuse = new Refused(Refused.NOT_ALLOWED, "the forge refuses this token", null);

        assertThat(run(TOKEN)).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("not-allowed");
        assertThat(err.toString()).contains("the forge refuses this token");
        assertThat(out + err.toString()).doesNotContain(TOKEN);
    }

    @Test
    void anAnswerTheAdapterCannotGiveIsCannotSay() throws Exception {
        keys.refuse = new Refused(Refused.CANNOT_SAY, "the forge cannot be reached", null);

        assertThat(run(TOKEN)).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
    }

    @Test
    void anEmptyTokenIsRefusedBeforeAnyCall() throws Exception {
        assertThat(run(" \n")).isEqualTo(64);
        assertThat(keys.tokens).isEmpty();
    }

    @Test
    void anOversizedTokenIsRefusedBeforeAnyCall() throws Exception {
        assertThat(run("x".repeat(8 * 1024 + 1))).isEqualTo(64);
        assertThat(keys.tokens).isEmpty();
    }

    @Test
    void aPrivateKeyFileIsRefusedUnprintedAndUnsent() throws Exception {
        Files.writeString(
                dir.resolve("key.pub"),
                "-----BEGIN OPENSSH PRIVATE KEY-----\nprivate-bytes\n-----END-----\n");

        assertThat(run(TOKEN)).isEqualTo(64);

        assertThat(out + err.toString()).doesNotContain("private-bytes");
        assertThat(keys.tokens).isEmpty();
    }

    private void listedAs(final Map<String, Object> row) {
        raw =
                Map.of(
                        AdminProtocol.DEPLOY_KEYS,
                        List.of(Map.of("parameters", Map.of("keys", List.of(row)))),
                        AdminProtocol.REMOVE_DEPLOY_KEY,
                        List.of(Map.of("parameters", Map.of())));
    }

    @Test
    void aMatchingKeyWithoutAnIdIsAMalformedListAndDeletesNothing() throws Exception {
        listedAs(Map.of("title", "t", "key", KEY + " c", "readOnly", true));

        assertThat(run(TOKEN)).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
    }

    @Test
    void aMatchingKeyWithAFractionalIdDeletesNothing() throws Exception {
        listedAs(Map.of("id", 7.5, "title", "t", "key", KEY + " c", "readOnly", true));

        assertThat(run(TOKEN)).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
    }
}
