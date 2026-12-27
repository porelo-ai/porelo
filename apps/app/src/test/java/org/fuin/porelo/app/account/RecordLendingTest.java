package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.app.SignedInForge;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Lends a person's sign-in by what a task needs. Harm: a task reads with a record nobody lent it,
 * or the token of one forge goes to another service.
 */
class RecordLendingTest {

    private static final String SIGN_IN =
            "porelo credentials sign-in --instance forge-a@https://forge.example/";

    @TempDir Path dir;

    private SignedInForge forge;

    @BeforeEach
    void open() {
        forge = new SignedInForge(dir);
    }

    private static void refused(final ThrowingCallable use, final String... said) {
        assertThatThrownBy(use)
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal ->
                                assertThat(refusal.getMessage())
                                        .contains(said)
                                        .doesNotContain(
                                                SignedInForge.TOKEN, SignedInForge.REFRESH));
    }

    private RecordLoan lent(final String id) throws Exception {
        forge.signedIn(SignedInForge.record(id, "https://forge.example/"));
        return forge.lending().find(SignedInForge.INSTANCE);
    }

    @Test
    void aSignInIsLentForReadingAtTheApiHostItsAdapterNames() throws Exception {
        final RecordLoan loan = lent("robin-forge");

        assertThat(loan)
                .isEqualTo(
                        new RecordLoan(
                                "robin-forge",
                                SignedInForge.record("robin-forge", "https://forge.example/")
                                        .checksum(),
                                "forge-a",
                                "https://forge.example/",
                                RecordLoan.SERVICE,
                                "read",
                                "https://api.forge.example"));
        assertThat(forge.lending().token(loan)).isEqualTo(SignedInForge.TOKEN);
        assertThat(RecordLoan.read(loan.written())).as("as a task keeps it").isEqualTo(loan);
        assertThat(loan.written()).doesNotContain(SignedInForge.TOKEN);
    }

    @Test
    void withoutARecordThatAnswersTheRefusalNamesTheSignIn() throws Exception {
        refused(() -> forge.lending().find(SignedInForge.INSTANCE), SIGN_IN);

        forge.signedIn(
                SignedInForge.record(
                        "for-git",
                        "https://forge.example/",
                        new Credential.Scope("git", List.of()),
                        "robin"));
        refused(() -> forge.lending().find(SignedInForge.INSTANCE), "no credential answers");
    }

    @Test
    void twoEquallyNarrowRecordsAreRefusedByNameAndANarrowerOneWins() throws Exception {
        forge.signedIn(SignedInForge.record("one", "https://forge.example/"));
        forge.signedIn(SignedInForge.record("two", "https://forge.example/", null, "alex"));
        assertThatThrownBy(() -> forge.lending().find(SignedInForge.INSTANCE))
                .isInstanceOf(CredentialsCollide.class)
                .hasMessageContainingAll("'one'", "'two'");

        forge.signedIn(
                SignedInForge.record(
                        "narrow",
                        "https://forge.example/",
                        new Credential.Scope(RecordLoan.SERVICE, List.of("read")),
                        "robin"));
        assertThat(forge.lending().find(SignedInForge.INSTANCE).id()).isEqualTo("narrow");
    }

    @Test
    void anInstanceItsAdapterDoesNotServeOrPairWithAnApiHostIsRefused() throws Exception {
        lent("robin-forge");

        refused(
                () ->
                        forge.lending(List.of(SignedInForge.adapter("forge-a", false, true)))
                                .find(SignedInForge.INSTANCE),
                "does not offer");
        refused(
                () ->
                        forge.lending(List.of(SignedInForge.adapter("forge-a", true, false)))
                                .find(SignedInForge.INSTANCE),
                "names no API address for https://forge.example/");
        refused(
                () -> forge.lending(List.of()).find(SignedInForge.INSTANCE),
                "no adapter forge-a is installed");
    }

    @ParameterizedTest
    @CsvSource({
        "forge-a@https://forge.example:8443/, names no API address",
        "forge-a@http://127.0.0.1/, names no API address",
        "forge-a@https://other.example/, names no API address",
        "forge-a@https://forge.example/team, has no path",
        "forge-a@nowhere, is named ADAPTER@ADDRESS"
    })
    void anotherPortHostSchemeOrAPathIsNoInstanceARecordIsLentFor(
            final String asked, final String why) throws Exception {
        lent("robin-forge");

        refused(() -> forge.lending().find(asked), why);
    }

    @Test
    void aRecordThatIsGoneIsNotReplacedByAnotherThatAnswers() throws Exception {
        final RecordLoan loan = lent("robin-forge");
        forge.forgetRecords();
        refused(() -> forge.lending().token(loan), "'robin-forge'", "is gone", SIGN_IN);

        forge.signedIn(SignedInForge.record("another", "https://forge.example/"));

        refused(() -> forge.lending().token(loan), "is gone");
    }

    @Test
    void aRecordThatNoLongerAnswersThereIsRefused() throws Exception {
        final RecordLoan loan = lent("robin-forge");

        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example:8443/"));
        refused(() -> forge.lending().token(loan), "no longer answers");

        forge.signedIn(
                SignedInForge.record(
                        "robin-forge",
                        "https://forge.example/",
                        new Credential.Scope("git", List.of()),
                        "robin"));
        refused(() -> forge.lending().token(loan), "no longer answers");
    }

    /** Harm: a record without a port stands for its host on any port, another service's too. */
    @Test
    void aLoanAtAnotherPortIsNotAnsweredByTheRecordOfTheHost() throws Exception {
        final RecordLoan loan = lent("robin-forge");
        final RecordLoan elsewhere =
                new RecordLoan(
                        "robin-forge",
                        loan.binding(),
                        "forge-a",
                        "https://forge.example:8443/",
                        RecordLoan.SERVICE,
                        "read",
                        "https://api.forge.example");

        refused(() -> forge.lending().token(elsewhere), "no longer answers");
    }

    /** Harm: a task reads on as a person who never lent it anything. */
    @Test
    void anotherAccountsSignInUnderTheSameIdIsNotLentToTheTask() throws Exception {
        final RecordLoan loan = lent("robin-forge");

        forge.signedInAsAnother("robin-forge");

        refused(() -> forge.lending().token(loan), "no longer the one", "start a new task");
        final RecordLoan anew = forge.lending().find(SignedInForge.INSTANCE);
        assertThat(forge.lending().token(anew))
                .as("a new task is lent it")
                .isEqualTo(SignedInForge.OTHER_TOKEN);

        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        assertThat(forge.lending().token(loan))
                .as("the same account signed in again is the record that was lent")
                .isEqualTo(SignedInForge.TOKEN);
    }

    @Test
    void aTokenThatEndedIsRenewedAndTheLoanGoesOn() throws Exception {
        final HttpServer renewals = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        renewals.createContext(
                "/token",
                exchange -> {
                    try (exchange) {
                        final byte[] body =
                                ("{\"access_token\":\"renewed-marker\",\"refresh_token\":\"next\","
                                                + "\"expires_in\":3600}")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                });
        renewals.start();
        try {
            final Credential record =
                    SignedInForge.renewedAt(
                            "robin-forge",
                            "http://127.0.0.1:" + renewals.getAddress().getPort() + "/token");
            forge.signedIn(record, SignedInForge.TOKEN, Instant.now().plusSeconds(3600));
            final RecordLoan loan = forge.lending().find(SignedInForge.INSTANCE);
            forge.signedIn(record, SignedInForge.TOKEN, Instant.now().minusSeconds(60));

            assertThat(forge.lending().token(loan)).isEqualTo("renewed-marker");
            assertThat(forge.lending().token(RecordLoan.read(loan.written())))
                    .as("the next use, as a resume reads the loan")
                    .isEqualTo("renewed-marker");
        } finally {
            renewals.stop(0);
        }
    }

    @Test
    void aSecretThatIsNotBoundToTheRecordAsItStandsIsNotLent() throws Exception {
        lent("robin-forge");
        forge.recorded(
                SignedInForge.record("robin-forge", "https://forge.example/", null, "another"));
        final RecordLoan loan = forge.lending().find(SignedInForge.INSTANCE);

        refused(() -> forge.lending().token(loan), "holds no secret as its record stands", SIGN_IN);
    }

    @Test
    void aRecordOutsideTheVaultOrExpiredIsNotLent() throws Exception {
        forge.recorded(
                new Credential(
                        "from-shell",
                        Credential.Instance.at("forge-a", "https://forge.example/"),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "FORGE_TOKEN",
                        null,
                        false));
        refused(() -> forge.lending().find(SignedInForge.INSTANCE), "not kept in the vault");

        forge.forgetRecords();
        forge.recorded(
                new Credential(
                        "old",
                        Credential.Instance.at("forge-a", "https://forge.example/"),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        "2020-01-01T00:00:00Z",
                        false));
        refused(() -> forge.lending().find(SignedInForge.INSTANCE), "expired at 2020", SIGN_IN);
    }

    @Test
    void aShutVaultIsSaidAsOne() throws Exception {
        final RecordLoan loan = lent("robin-forge");
        forge.context().vaultSession().forgetAll();

        assertThatThrownBy(() -> forge.lending().token(loan))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refusal ->
                                assertThat(refusal.outcome())
                                        .isEqualTo(RecordLending.VAULT_LOCKED));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "robin-forge",
                "robin-forge|forge-a|https://forge.example/|git|read|https://api.forge.example",
                "robin-forge||forge-a|https://forge.example/|git|read|https://api.forge.example",
                "robin-forge|SUM|forge-a|https://forge.example/|||https://api.forge.example",
                "robin-forge|SUM|forge-a|https://forge.example/|git|push|https://api.forge.example",
                "robin-forge|SUM|forge-a|https://forge.example/|git|read|https://api.forge.example/x",
                "robin-forge|SUM|forge-a|http://127.0.0.1/|git|read|http://127.0.0.1"
            })
    void aLoanThatIsNotRecordedWholeIsNoLoan(final String written) {
        refused(() -> RecordLoan.read(whole(written)), "not recorded whole");
    }

    @Test
    void theSameLoanRecordedWholeIsRead() {
        assertThat(
                        RecordLoan.read(
                                        whole(
                                                "robin-forge|SUM|forge-a|https://forge.example/"
                                                        + "|git|read|https://api.forge.example"))
                                .id())
                .isEqualTo("robin-forge");
    }

    private static String whole(final String written) {
        return written.replace("|git|", "|" + RecordLoan.SERVICE + "|")
                .replace("|SUM|", "|" + "0".repeat(64) + "|");
    }
}
