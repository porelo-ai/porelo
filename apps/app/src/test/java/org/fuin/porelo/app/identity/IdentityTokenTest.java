package org.fuin.porelo.app.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.TokenForge;
import org.fuin.porelo.app.account.AccountConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** A person's card in a private organization, whose forge says who owns it only to a token. */
class IdentityTokenTest {

    @TempDir Path dir;
    private RegistryCheckout machine;
    private TestOrganization organization;
    private TokenForge forge;

    @BeforeEach
    void organization() throws Exception {
        machine = new RegistryCheckout(dir);
        organization = new TestOrganization(machine);
        organization.filed("michael");
        forge = new TokenForge(machine.forge);
        machine.agent("alice", "alice-new");
    }

    @AfterEach
    void close() {
        machine.close();
    }

    private int identity(final String... arguments) {
        machine.out.getBuffer().setLength(0);
        machine.err.getBuffer().setLength(0);
        final CommandLine line = PoreloCli.commandLine(machine.context());
        line.setOut(new PrintWriter(machine.out));
        line.setErr(new PrintWriter(machine.err));
        IdentityRun.wire(line, new ClosedOrganization(forge).opener(organization), null);
        final var verbs = line.getSubcommands().get("identity").getSubcommands();
        ((IdentityCreateCommand) verbs.get("create").getCommand()).given.at(forge);
        ((IdentityRenewCommand) verbs.get("renew").getCommand()).given.at(forge);
        ((IdentityRotateCommand) verbs.get("rotate").getCommand()).given.at(forge);
        final List<String> all = new ArrayList<>(List.of("identity"));
        all.addAll(List.of(arguments));
        return line.execute(all.toArray(String[]::new));
    }

    // Harm: nobody files, renews or changes their card on a computer without a vault.
    @Test
    void everyChangeOfACardSaysThatItTakesATokenAndTakesOneOnce() throws Exception {
        machine.forge.keys.put("alice", List.of(machine.key("alice"), machine.key("alice-new")));
        changes("create", "--login", "alice", "--name", "Alice", "--key", machine.pin("alice"));
        // Another term, or a renewal on the same day files the same card.
        machine.account(
                AccountConfig.read(
                        new java.io.StringReader("identity:\n  card_days: 90\n"), "test"));
        changes("renew");
        changes("rotate", "--key", machine.pin("alice-new"));
        assertThat(TokenForge.holdingTheToken(dir)).as("files with the token").isEmpty();
    }

    // Harm: a card is filed in one organization while this computer follows another by now.
    @Test
    void aTokenIsNotUsedOnceTheSettingsNameAnotherOrganization() {
        machine.forge.keys.put("alice", List.of(machine.key("alice")));
        final String before = organization.tip();
        forge.before = organization::nameTheOther;

        assertThat(
                        identity(
                                "create",
                                "--login",
                                "alice",
                                "--name",
                                "Alice",
                                "--key",
                                machine.pin("alice"),
                                "--ask-token",
                                "--json"))
                .as("what it said: %s", machine.err)
                .isEqualTo(65);

        assertThat(machine.answer().get("reason")).isEqualTo("moved-on");
        assertThat(organization.tip()).as("nothing was pushed").isEqualTo(before);
    }

    private void changes(final String... verb) {
        final String before = organization.tip();
        final String[] plain = java.util.Arrays.copyOf(verb, verb.length + 1);
        plain[verb.length] = "--json";

        assertThat(identity(plain)).as("%s: %s", verb[0], machine.err).isEqualTo(77);
        assertThat(machine.answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(organization.tip()).as("nothing was pushed").isEqualTo(before);

        final String[] given = java.util.Arrays.copyOf(plain, plain.length + 1);
        given[plain.length] = "--ask-token";
        forge.asked = 0;
        assertThat(identity(given)).as("%s: %s", verb[0], machine.err).isZero();
        assertThat(forge.asked).as("asked once").isEqualTo(1);
        assertThat(organization.tip()).isNotEqualTo(before);
        assertThat(machine.out.toString() + machine.err).doesNotContain(TokenForge.TYPED);
    }
}
