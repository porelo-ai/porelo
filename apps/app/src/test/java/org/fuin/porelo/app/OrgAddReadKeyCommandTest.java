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
import java.util.Map;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.organization.OrgReadKeySeams;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** What the command does with a forge adapter's answers; the token never leaves the lent call. */
class OrgAddReadKeyCommandTest {

    private static final String TOKEN = "invented-admin-token-3f9a";
    private static final String REVISION = "a".repeat(40);
    private static final String KEY = "ssh-ed25519 " + base64("ssh-ed25519");

    @TempDir private Path dir;
    private final FakeReadKeys keys = new FakeReadKeys();
    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    /** As {@code ssh-keygen -l} prints it, worked out here and not by the code it checks. */
    private static String fingerprint() {
        try {
            final byte[] blob = Base64.getDecoder().decode(base64("ssh-ed25519"));
            return "SHA256:"
                    + Base64.getEncoder()
                            .withoutPadding()
                            .encodeToString(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(blob));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String base64(final String type) {
        final byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        final byte[] bytes = new byte[4 + name.length + 8];
        bytes[3] = (byte) name.length;
        System.arraycopy(name, 0, bytes, 4, name.length);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private final java.util.List<OrganizationForge> asked = new java.util.ArrayList<>();

    @BeforeEach
    void forge() throws IOException {
        keys.revision = REVISION;
        Files.writeString(
                dir.resolve("settings.yml"),
                "adapter: git\nsettings:\n  repository: git@forge.example:acme/org.git\n");
        Files.writeString(dir.resolve("key.pub"), KEY + " root@machine\n");
    }

    private int run(final String input) {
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
                line.getSubcommands().get("org").getSubcommands().get("add-read-key");
        OrgReadKeySeams.answering(
                command.getCommand(),
                (machine, organization, token) -> {
                    asked.add(organization);
                    return keys.askedWith(token);
                });
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line.execute(
                "org",
                "add-read-key",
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
    void theKeyIsAddedWithoutItsCommentUnderATitleNamingItsFingerprint() {
        assertThat(run(TOKEN + "\n")).as("what it said: %s", err).isZero();

        assertThat(answer().get("added")).isEqualTo(true);
        assertThat(answer().get("revision")).isEqualTo(REVISION);
        assertThat(keys.added)
                .as("the machine's comment stays here")
                .containsExactly(KEY + "|porelo host read key " + fingerprint());
        assertThat(keys.tokens).containsOnly(TOKEN);
        assertThat(out + err.toString()).doesNotContain(TOKEN);
    }

    @Test
    void askedAgainItAnswersNotAdded() {
        keys.held.add(new String[] {KEY, "other"});

        assertThat(run(TOKEN)).isZero();

        assertThat(answer().get("added")).isEqualTo(false);
        assertThat(keys.added).isEmpty();
    }

    @Test
    void aRefusalIsAnsweredWithItsReasonAndItsExitCode() {
        keys.refuse =
                new Refused(
                        Refused.NOT_ALLOWED,
                        "the repository holds this key with write access",
                        null);

        assertThat(run(TOKEN)).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("not-allowed");
        assertThat(keys.added).isEmpty();
        assertThat(out + err.toString()).doesNotContain(TOKEN);
    }

    @Test
    void anAnswerTheAdapterCannotGiveIsCannotSay() {
        keys.refuse = new Refused(Refused.CANNOT_SAY, "the forge cannot be reached", null);

        assertThat(run(TOKEN)).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
    }

    @Test
    void anEmptyStandardInputIsUsageAndTheAdapterIsNotAsked() {
        assertThat(run(" \n")).isEqualTo(64);

        assertThat(keys.tokens).isEmpty();
    }

    @Test
    void aFileHoldingAnythingElseIsRefusedUnprintedAndUnsent() throws Exception {
        Files.writeString(
                dir.resolve("key.pub"),
                "-----BEGIN OPENSSH PRIVATE KEY-----\nprivate-bytes\n-----END-----\n");

        assertThat(run(TOKEN)).isEqualTo(64);

        assertThat(out + err.toString()).doesNotContain("private-bytes");
        assertThat(keys.tokens).as("nothing went to the adapter").isEmpty();
    }

    @Test
    void wordsShapedLikeAKeyAreNoKey() throws Exception {
        Files.writeString(dir.resolve("key.pub"), "ssh-ed25519 AAAAnotakey\n");

        assertThat(run(TOKEN)).isEqualTo(64);
    }

    // Harm: the forge's token goes to another adapter than the one the settings name.
    @Test
    void theAdapterTheSettingsNameIsAsked() throws IOException {
        Files.writeString(
                dir.resolve("settings.yml"),
                "adapter: git\nsettings:\n  repository: git@forge.example:acme/org.git\n"
                        + "  forge_adapter: forge-b\n");

        assertThat(run(TOKEN)).as("what it said: %s", err).isZero();

        assertThat(asked)
                .containsOnly(new OrganizationForge("git@forge.example:acme/org.git", "forge-b"));
    }
}
