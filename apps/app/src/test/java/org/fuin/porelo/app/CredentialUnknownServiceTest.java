package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** A record for a service no porelo contract knows is held to what the adapter's describe says. */
class CredentialUnknownServiceTest {

    private static final AdapterDescription ADAPTER =
            AdapterDescription.of(
                    "adapter-one",
                    List.of(),
                    new AdapterDescription.Service(
                            "ledger", "Ledger", 7, List.of("tally"), List.of("token")));

    private static Credential record(final Credential.Scope scope, final String kind) {
        return new Credential(
                "ledger-key",
                Credential.Instance.at("adapter-one", "https://ledger.example/"),
                scope,
                new Credential.Holder("PERSON", null),
                null,
                kind,
                Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                "LEDGER_TOKEN",
                null,
                false);
    }

    // Harm: an adapter serving a service porelo does not know cannot be given a credential, so
    // every new kind of service needs a porelo release.
    @Test
    void aRecordForAServiceOnlyTheDescribeNamesIsAccepted() {
        assertThatCode(
                        () ->
                                CredentialAdapters.validate(
                                        ADAPTER,
                                        record(
                                                new Credential.Scope("ledger", List.of("tally")),
                                                "token")))
                .doesNotThrowAnyException();
    }

    // Harm: leniency about the service's name becomes leniency about what it may do.
    @Test
    void aFunctionOrKindTheDescribeDoesNotNameIsStillRefused() {
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        ADAPTER,
                                        record(
                                                new Credential.Scope("ledger", List.of("void")),
                                                "token")))
                .isInstanceOf(CredentialRefusal.class);
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        ADAPTER,
                                        record(
                                                new Credential.Scope("ledger", List.of("tally")),
                                                "header")))
                .isInstanceOf(CredentialRefusal.class);
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        ADAPTER,
                                        record(new Credential.Scope("other", List.of()), "token")))
                .isInstanceOf(CredentialRefusal.class);
    }
}
