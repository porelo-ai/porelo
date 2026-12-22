package org.fuin.porelo.organization.forge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.AdminProtocol;
import org.fuin.porelo.build.api.RawForgeAdapter;
import org.fuin.porelo.organization.ForgeReadKeys;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A host's read key over the stub adapter: the guards it keeps and the texts it shows. */
class AdapterForgeReadKeysTest {

    private static final String HOST = "ssh-ed25519 AAAAhost";

    private static final String NEW = "ssh-ed25519 AAAAnew";

    @TempDir Path directory;

    private final StubForgeFixture fixture() {
        return new StubForgeFixture(directory);
    }

    private ForgeReadKeys keys(final String more) throws IOException {
        return AdapterForgeReadKeys.of(
                fixture().adapter(more),
                StubForgeFixture.FORGE,
                "acme",
                "app",
                StubForgeFixture.TOKEN);
    }

    @Test
    void aKeyIsAddedOnlyReadOnlyAndSentOnce() throws IOException {
        assertThat(keys("").add(NEW, "porelo host")).isTrue();
        assertThat(fixture().writes())
                .hasSize(1)
                .allSatisfy(
                        line -> {
                            assertThat(line)
                                    .contains("\"readOnly\":true")
                                    .contains("\"op\":\"add\"");
                            assertThat(line).doesNotContain("marker");
                        });
    }

    @Test
    void aKeyThereReadOnlyIsNotAddedAgainAndOneWithWriteAccessIsRefused() throws IOException {
        assertThat(keys("").add(HOST, "porelo host")).isFalse();
        assertThat(fixture().writes()).isEmpty();
        assertThatThrownBy(() -> keys("").add("ssh-ed25519 AAAAwrite", "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.NOT_ALLOWED);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "the repository holds this key with write access;"
                                                    + " remove it there");
                        });
        assertThat(fixture().writes()).isEmpty();
    }

    @Test
    void onlyAKeyListedReadOnlyUnderTheHostsTitleIsRemovedAsTheHosts() throws IOException {
        assertThat(keys("").removeHosts(HOST, "porelo host")).isTrue();
        assertThat(fixture().writes()).hasSize(1).allMatch(line -> line.contains("\"id\":\"7\""));
    }

    @Test
    void aKeyUnderAnotherTitleOrWithWriteAccessIsLeftAsItIs() throws IOException {
        for (final String other : new String[] {"ssh-ed25519 AAAAother", "ssh-ed25519 AAAAwrite"}) {
            assertThatThrownBy(() -> keys("").removeHosts(other, "porelo host"))
                    .isInstanceOfSatisfying(
                            Refused.class,
                            refused -> {
                                assertThat(refused.reason()).isEqualTo(Refused.NOT_ALLOWED);
                                assertThat(refused.getMessage())
                                        .isEqualTo(
                                                "the repository holds this key under another"
                                                        + " title or with write access; it is left"
                                                        + " as it is");
                            });
        }
        assertThat(fixture().writes()).isEmpty();
    }

    @Test
    void aKeyThatIsNotThereIsNotRemoved() throws IOException {
        assertThat(keys("").remove(NEW)).isFalse();
        assertThat(keys("").removeHosts(NEW, "porelo host")).isFalse();
        assertThat(fixture().writes()).isEmpty();
    }

    @Test
    void aWriteWhoseOutcomeIsUnknownIsSentOnceAndTheKeysAreReadOnceNotWrittenAgain()
            throws IOException {
        // The write is made: the one re-read finds the key, so it is done and nothing is resent.
        assertThat(keys(", \"writeOutcomeUnknown\": \"applied\"").add(NEW, "porelo host")).isTrue();
        assertThat(fixture().writes()).hasSize(1);
    }

    @Test
    void aWriteTheForgeLostIsReportedAsUnknownAndNeverSentAgain() throws IOException {
        assertThatThrownBy(
                        () -> keys(", \"writeOutcomeUnknown\": \"lost\"").add(NEW, "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .isEqualTo(
                                            "the forge did not say whether the change was made;"
                                                    + " read the keys again before retrying");
                        });
        assertThat(fixture().writes()).as("one write, none resent").hasSize(1);
    }

    @Test
    void aRemovalWhoseOutcomeIsUnknownIsDoneWhenTheKeyIsGoneAndOtherwiseUnsaid()
            throws IOException {
        assertThat(keys(", \"writeOutcomeUnknown\": \"applied\"").removeHosts(HOST, "porelo host"))
                .isTrue();
        assertThat(fixture().writes()).hasSize(1);
    }

    @Test
    void aRemovalTheForgeLostIsUnsaidAndNotSentAgain() throws IOException {
        assertThatThrownBy(
                        () ->
                                keys(", \"writeOutcomeUnknown\": \"lost\"")
                                        .removeHosts(HOST, "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY));
        assertThat(fixture().writes()).hasSize(1);
    }

    @Test
    void theAdaptersRefusalsAreTheOrganizationsOwn() throws IOException {
        assertThatThrownBy(
                        () ->
                                keys(", \"adminRefuse\": {\"reason\": \"CREDENTIAL_REFUSED\"}")
                                        .add(NEW, "t"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.NOT_ALLOWED);
                            assertThat(refused.getMessage())
                                    .isEqualTo("the forge refuses this token for the repository");
                        });
        assertThatThrownBy(
                        () ->
                                keys(", \"adminRefuse\": {\"reason\": \"RATE_LIMITED\","
                                                + " \"retryAfter\": 30}")
                                        .add(NEW, "t"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .isEqualTo("the forge asks to wait; try again later");
                        });
        assertThatThrownBy(
                        () -> keys(", \"adminRefuse\": {\"reason\": \"UNREACHABLE\"}").remove(HOST))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused ->
                                assertThat(refused.getMessage())
                                        .isEqualTo("the forge cannot be reached"));
    }

    @Test
    void theRevisionIsTheForgesAndNullWhenItCannotBeRead() throws IOException {
        assertThat(keys("").revision()).isEqualTo("c".repeat(40));
        assertThat(keys(", \"directoryRefuse\": {\"reason\": \"UNREACHABLE\"}").revision())
                .isNull();
    }

    @Test
    void anAddressThatIsNoRepositoryIsRefusedWithoutTheToken() throws IOException {
        assertThatThrownBy(
                        () ->
                                AdapterForgeReadKeys.ofAddress(
                                        fixture().adapter(""), "git@forge:no", "marker"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no repository's ssh address");
        assertThatThrownBy(
                        () ->
                                AdapterForgeReadKeys.of(
                                        fixture().adapter(""),
                                        StubForgeFixture.FORGE,
                                        "acme",
                                        "app.git",
                                        "marker"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no repository's owner and name");
    }

    /** The keys of acme/app asked of an adapter that writes its answers by hand. */
    private ForgeReadKeys raw(final Map<String, List<Object>> answers) throws IOException {
        return AdapterForgeReadKeys.of(
                new InstalledForgeAdapter(
                        org.fuin.porelo.testing.Adapters.catalogOf(
                                RawForgeAdapter.install(directory, answers), RawForgeAdapter.NAME),
                        RawForgeAdapter.NAME,
                        Files.createDirectories(directory.resolve("sockets")),
                        LimitFactors.DEFAULT,
                        address -> () -> {}),
                StubForgeFixture.FORGE,
                "acme",
                "app",
                StubForgeFixture.TOKEN);
    }

    private static Map<String, Object> listed(final Object... rows) {
        return Map.of("parameters", Map.of("keys", List.of(rows)));
    }

    private static Map<String, Object> keyRow(final String key, final boolean readOnly) {
        return Map.of("id", "9", "title", "porelo host", "key", key, "readOnly", readOnly);
    }

    private ForgeReadKeys at(final String forge, final org.fuin.porelo.build.api.Lending lending)
            throws IOException {
        fixture().adapter("");
        return AdapterForgeReadKeys.of(
                new InstalledForgeAdapter(
                        org.fuin.porelo.testing.Adapters.catalogOf(
                                directory.resolve(org.fuin.porelo.build.stub.StubReader.FORGE),
                                org.fuin.porelo.build.stub.StubReader.FORGE),
                        org.fuin.porelo.build.stub.StubReader.FORGE,
                        directory.resolve("sockets"),
                        LimitFactors.DEFAULT,
                        lending),
                java.net.URI.create(forge),
                "acme",
                "app",
                StubForgeFixture.TOKEN);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanRefusesTheChangeInItsOwnWordsAndCarriesItsCode(final int code)
            throws IOException {
        final var withheld =
                new org.fuin.porelo.build.api.LendingRefused("the forge loan is withheld", code);
        final ForgeReadKeys keys =
                at(
                        "http://127.0.0.1:32123",
                        address -> {
                            throw withheld;
                        });

        assertThatThrownBy(() -> keys.add(NEW, "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getCause())
                                    .as("the exit code is read from it")
                                    .isSameAs(withheld);
                        })
                .hasMessage("the forge loan is withheld");
        assertThat(fixture().writes()).isEmpty();
    }

    @Test
    void anAddressNoTokenIsLentToRefusesTheChange() throws IOException {
        final ForgeReadKeys keys = at("http://localhost:3000", address -> () -> {});

        assertThatThrownBy(() -> keys.add(NEW, "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY))
                .hasMessageContaining("no token is lent");
        assertThat(fixture().writes()).isEmpty();
    }

    @Test
    void aKeyTheAdapterSaysWasThereAlreadyIsRefusedWhenItTurnsOutToWrite() throws IOException {
        final ForgeReadKeys keys =
                raw(
                        Map.of(
                                AdminProtocol.DEPLOY_KEYS,
                                List.of(listed(), listed(keyRow(NEW, false))),
                                AdminProtocol.ADD_DEPLOY_KEY,
                                List.of(Map.of("parameters", Map.of("id", "9", "added", false)))));

        assertThatThrownBy(() -> keys.add(NEW, "porelo host"))
                .as("a write copy that appeared between the list and the add is no success")
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.NOT_ALLOWED);
                            assertThat(refused.getMessage()).contains("write access");
                        });
    }

    @Test
    void aKeyTheAdapterSaysWasThereAlreadyIsAnAnswerOfNoChangeWhenItOnlyReads() throws IOException {
        assertThat(
                        raw(Map.of(
                                        AdminProtocol.DEPLOY_KEYS,
                                        List.of(listed(), listed(keyRow(NEW, true))),
                                        AdminProtocol.ADD_DEPLOY_KEY,
                                        List.of(
                                                Map.of(
                                                        "parameters",
                                                        Map.of("id", "9", "added", false)))))
                                .add(NEW, "porelo host"))
                .isFalse();
    }

    @Test
    void aKeyTheAdapterSaysWasThereAlreadyButDoesNotListCannotBeSaid() throws IOException {
        final ForgeReadKeys keys =
                raw(
                        Map.of(
                                AdminProtocol.DEPLOY_KEYS,
                                List.of(listed()),
                                AdminProtocol.ADD_DEPLOY_KEY,
                                List.of(Map.of("parameters", Map.of("id", "9", "added", false)))));

        assertThatThrownBy(() -> keys.add(NEW, "porelo host"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY));
    }

    @Test
    void aDeployKeyRowWithoutItsKeyCannotBeSaidAndNothingIsRemoved() throws IOException {
        final ForgeReadKeys keys =
                raw(
                        Map.of(
                                AdminProtocol.DEPLOY_KEYS,
                                List.of(listed(Map.of("id", "7", "title", "porelo host")))));

        assertThatThrownBy(() -> keys.removeHosts(HOST, "porelo host"))
                .as("a list that does not read is no proof that the key is gone")
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY));
    }
}
