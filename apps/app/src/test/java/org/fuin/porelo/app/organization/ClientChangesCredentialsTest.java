package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.client.PoreloClient;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.KernelKeyring;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Scenarios sharing the same command fixture. */
@Tag("slow")
class ClientChangesCredentialsTest extends ClientChangesSupport {

    @Test
    void aProposalIsTheSameWithAVault() throws Exception {
        final Path vault = machine.paths.vault().vaultFile();
        Files.createDirectories(vault.getParent());
        Files.writeString(vault, "shut");
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls = calls("identity propose --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.getFirst()).as("%s", porelo).endsWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    @Test
    void anEmptyComputerIsSetUpTheSame() throws Exception {
        Files.delete(machine.paths.xdg().config().resolve("identity/card"));
        Files.delete(machine.paths.xdg().config().resolve("organization.yml"));
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls =
                calls(
                        "setup --organization "
                                + TestOrganization.ADDRESS
                                + " --forge-adapter stub-forge --json; identity keys --json;"
                                + " identity show --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        for (int i = 0; i < calls.size(); i++) {
            assertThat(porelo.get(3 * i))
                    .as("%s%s%s", porelo.get(3 * i + 1), porelo.get(3 * i + 2), adapterSaid())
                    .endsWith(" = 0");
        }
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    // Harm: the Build is red when midnight falls between the two programs' runs.
    @Test
    void theDayTheProgramsRanOnTellsThemNotApart() {
        final LocalDate day = LocalDate.of(2026, 12, 27);
        final BothPrograms.Answer before =
                BothPrograms.answer(0, "{\"created\":\"2026-12-27\"}", "", day, day);
        final LocalDate next = day.plusDays(1);

        for (final LocalDate began : List.of(day, next)) {
            assertThat(BothPrograms.answer(0, "{\"created\":\"2026-12-28\"}", "", began, next))
                    .isEqualTo(before);
        }
        assertThat(BothPrograms.answer(0, "{\"created\":\"2026-12-26\"}", "", day, next))
                .as("another day than the one it ran on")
                .isNotEqualTo(before);
        final String moment = "2026-12-27T23:59:59Z bk-2026-12-27-22b7eeb7";
        assertThat(BothPrograms.answer(0, moment, "", day, next).out())
                .as("a moment and an id")
                .isEqualTo(moment);
    }

    @Test
    void anIdentityIsMadeTheSame() throws Exception {
        Files.delete(machine.paths.xdg().config().resolve("identity/card"));
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls =
                calls(
                        "identity create --login bob --name Bob --key {dir}/bob.pub"
                                + " --json; identity show --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.getFirst()).as("%s", porelo).endsWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    @ParameterizedTest
    @ValueSource(classes = {PoreloCli.class, PoreloClient.class})
    void gitGetsTheTokenFromTheProgramThatLendsIt(final Class<?> program) throws Exception {
        final BothPrograms.Answer answer = programs.ask(program, "org", "--refresh", "--json");

        assertThat(answer.exit()).as("%s%s", answer.out(), answer.err()).isZero();
        assertThat(dir.resolve("lent")).as("git asked the program's own helper").exists();
        assertThat(answer.out() + answer.err() + read("helper.err")).doesNotContain(TOKEN);
    }

    @ParameterizedTest
    @ValueSource(classes = {PoreloCli.class, PoreloClient.class})
    void aTokenOfTheOpenVaultReachesGitThroughTheProgramsOwnHelper(final Class<?> program)
            throws Exception {
        assumeTrue(KernelKeyring.available(), KernelKeyring::unavailable);
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = machine.context();
        final Credential record =
                TestCredentials.of(
                        "vaulted",
                        "token",
                        "https://git.example.org/",
                        "michael",
                        "git",
                        Credential.Source.VAULT);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
        context.vault()
                .write(
                        Map.of(record.vaultName(), CredentialSecrets.bind(record, "vault-token")),
                        passphrase);
        // Where 'vault unlock' keeps it: a passphrase typed in one process lends git nothing.
        final KernelKeyring unlocked = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        unlocked.store(passphrase);
        final Path binary = programs.binary(program);
        final String before = System.setProperty("porelo.binary", binary.toString());
        try (FollowCredential lent =
                FollowCredential.open(
                        context,
                        "https://git.example.org/acme/a.git",
                        "test",
                        () -> new NeedCredentials(context))) {
            final List<String> command = new ArrayList<>(List.of("/usr/bin/git"));
            command.addAll(lent.arguments());
            command.addAll(List.of("credential", "fill"));
            assertThat(command)
                    .as("no token on git's command line")
                    .noneMatch(each -> each.contains("vault-token"));
            final ProcessBuilder start =
                    new ProcessBuilder(command)
                            .redirectOutput(dir.resolve("filled").toFile())
                            .redirectError(dir.resolve("helper.err").toFile());
            start.environment().putAll(lent.environment());
            start.environment().put("GIT_TERMINAL_PROMPT", "0");
            final Process git = start.start();
            try (OutputStream asked = git.getOutputStream()) {
                asked.write(
                        "protocol=https\nhost=git.example.org\n\n"
                                .getBytes(StandardCharsets.UTF_8));
            }

            assertThat(git.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(git.exitValue()).as(read("helper.err")).isZero();
        } finally {
            unlocked.forget();
            if (before == null) {
                System.clearProperty("porelo.binary");
            } else {
                System.setProperty("porelo.binary", before);
            }
        }

        assertThat(Files.readAllLines(dir.resolve("filled")))
                .contains("username=michael", "password=vault-token");
        assertThat(read("helper.err")).doesNotContain("vault-token");
    }
}
