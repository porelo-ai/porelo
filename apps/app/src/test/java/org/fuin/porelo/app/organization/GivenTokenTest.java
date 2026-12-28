package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.HostSystem;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * Harm: a script hands a token over where nobody typed it, a program somebody else put in the way
 * is given the master password of a person's database, or half a token is sent to a forge.
 */
class GivenTokenTest {

    private static final String TOKEN = "test-token";

    @TempDir Path dir;

    private RegistryCheckout registry;

    private Path database;

    private final List<ProcessBuilder> started = new ArrayList<>();

    private boolean there = true;

    private @Nullable String typed = TOKEN;

    private @Nullable String kept = TOKEN + "\n";

    private @Nullable String refused;

    @BeforeEach
    void checkout() throws Exception {
        registry = new RegistryCheckout(dir);
        database = Files.writeString(dir.resolve("team.kdbx"), "");
    }

    @AfterEach
    void tidyUp() throws Exception {
        registry.close();
    }

    private static final OrganizationForge ASKED =
            new OrganizationForge("https://forge.example.org/acme/organization.git", null);

    private String read(final String... arguments) throws IOException {
        return given(arguments).read(registry.context(), ASKED);
    }

    private GivenToken given(final String... arguments) {
        final GivenToken given = new GivenToken();
        given.at(
                new GivenToken.Terminal() {
                    @Override
                    public boolean there() {
                        return there;
                    }

                    @Override
                    public char @Nullable [] secret(final String prompt) {
                        return typed == null ? null : typed.toCharArray();
                    }

                    @Override
                    public KeePassXcPrograms programs() {
                        return new KeePassXcPrograms(
                                HostSystem.LINUX,
                                dir.resolve("keepassxc-cli"),
                                dir.resolve("keepassxc"),
                                each -> refused);
                    }

                    @Override
                    public byte @Nullable [] answer(final ProcessBuilder program) {
                        started.add(program);
                        return kept == null ? null : kept.getBytes(StandardCharsets.UTF_8);
                    }
                });
        new CommandLine(
                        CommandLine.Model.CommandSpec.create()
                                .addMixin(
                                        "given",
                                        CommandLine.Model.CommandSpec.forAnnotatedObject(given)))
                .parseArgs(arguments);
        given.check(true, "--refresh");
        return given;
    }

    private void refuses(final String reason, final String words, final String... arguments) {
        assertThatThrownBy(() -> read(arguments))
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> {
                            assertThat(ex.reason()).isEqualTo(reason);
                            assertThat(ex.getMessage()).contains(words).doesNotContain(TOKEN);
                        });
    }

    // Harm: the token of one organization's forge is sent to another's.
    @ParameterizedTest
    @CsvSource({
        "https://other.example.org/acme/organization.git,",
        "https://forge.example.org/other/organization.git,",
        "https://forge.example.org/acme/organization.git, another"
    })
    void aTokenIsForTheOneOrganizationItWasAskedFor(
            final String repository, final @Nullable String adapter) throws Exception {
        final GivenToken given = given("--ask-token");
        final OrganizationForge other = new OrganizationForge(repository, adapter);
        assertThat(given.taken(other)).as("nothing was asked for yet").isNull();
        given.read(registry.context(), ASKED);

        assertThat(given.taken(ASKED)).isEqualTo(TOKEN);
        for (final org.assertj.core.api.ThrowableAssert.ThrowingCallable use :
                List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                        () -> given.taken(other), () -> given.read(registry.context(), other))) {
            assertThatThrownBy(use)
                    .isInstanceOfSatisfying(
                            Refused.class,
                            ex -> assertThat(ex.reason()).isEqualTo(Refused.MOVED_ON));
        }
    }

    @Test
    void theTokenTypedIsTaken() throws Exception {
        assertThat(read("--ask-token")).isEqualTo(TOKEN);
    }

    @Test
    void withoutATerminalNoTokenIsTaken() {
        there = false;

        refuses(Refused.USAGE, "terminal", "--ask-token");
        refuses(Refused.USAGE, "terminal", "--token-from-keepassxc", database.toString());
        assertThat(started).isEmpty();
    }

    @Test
    void bothWaysAtOnceAreRefused() {
        refuses(
                Refused.USAGE,
                "exclude",
                "--ask-token",
                "--token-from-keepassxc",
                database.toString());
    }

    // Harm: an interface cannot tell an empty line from a wrong option, so it shows a command's
    // words.
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void anEmptyLineIsNoTokenByAReasonOfItsOwn(final @Nullable String given) {
        typed = given;

        refuses(Refused.NO_TOKEN, "no token was typed", "--ask-token");
    }

    @ParameterizedTest
    @ValueSource(strings = {"two words", "two\nlines", "uml\u00e4ut"})
    void whatIsNoTokenIsRefused(final String given) {
        typed = given;

        refuses(Refused.USAGE, "token", "--ask-token");
    }

    @Test
    void keePassXcAsksAtTheTerminalInItsEncodingAndGivesTheOneEntry() throws Exception {
        Files.writeString(dir.resolve("keepassxc-cli"), "");
        registry.variables.put("LC_ALL", "de_DE.UTF-8");

        assertThat(read("--token-from-keepassxc", database.toString())).isEqualTo(TOKEN);

        assertThat(started).hasSize(1);
        assertThat(started.getFirst().command())
                .containsExactly(
                        dir.resolve("keepassxc-cli").toString(),
                        "show",
                        "-s",
                        "-a",
                        "Password",
                        database.toString(),
                        "forge-central-token");
        assertThat(started.getFirst().environment())
                .containsAllEntriesOf(Map.of("LC_ALL", "de_DE.UTF-8"))
                .doesNotContainKey("ENCODING_OVERRIDE");
    }

    @Test
    void aProgramThatIsMissingOrAnothersIsNotStarted() throws Exception {
        refuses(Refused.CANNOT_SAY, "not installed", "--token-from-keepassxc", database.toString());

        Files.writeString(dir.resolve("keepassxc-cli"), "");
        refused = "another account may write it";
        refuses(Refused.CANNOT_SAY, refused, "--token-from-keepassxc", database.toString());

        refuses(
                Refused.USAGE,
                "names no file",
                "--token-from-keepassxc",
                dir.resolve("gone.kdbx").toString());
        assertThat(started).isEmpty();
    }

    @Test
    void aWrongPasswordOrAnEmptyEntryGivesNoToken() throws Exception {
        Files.writeString(dir.resolve("keepassxc-cli"), "");

        kept = null;
        refuses(
                Refused.CANNOT_SAY,
                "master password",
                "--token-from-keepassxc",
                database.toString());

        kept = "\n";
        refuses(Refused.NO_TOKEN, "no password", "--token-from-keepassxc", database.toString());
    }
}
