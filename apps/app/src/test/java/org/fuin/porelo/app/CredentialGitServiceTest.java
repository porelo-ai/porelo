package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/**
 * A forge instance serves {@code git} whenever its adapter's describe names a git address, so a
 * record for it may be narrowed to git's functions without the adapter listing a service of that
 * name.
 */
class CredentialGitServiceTest {

    private static final AdapterDescription FORGE =
            AdapterDescription.of(
                    "forge",
                    List.of("https://forge.example/"),
                    new AdapterDescription.Service(
                            "review", "Review", 1, List.of("comments"), List.of("token")));

    private static Credential at(
            final String adapter, final Credential.Scope scope, final String kind) {
        return new Credential(
                "gh-push",
                Credential.Instance.at(adapter, "https://forge.example/"),
                scope,
                new Credential.Holder("PERSON", null),
                null,
                kind,
                "header".equals(kind) ? Map.of("header", "X-Key") : Map.of(),
                Map.of(),
                Credential.Source.ENVIRONMENT,
                "GH_TOKEN",
                null,
                false);
    }

    @Test
    void gitIsAServiceOfAForgeInstanceWhoseAdapterNamesAGitAddress() {
        assertThatCode(
                        () ->
                                CredentialAdapters.validate(
                                        FORGE,
                                        at(
                                                "forge",
                                                new Credential.Scope("git", List.of("push")),
                                                "token")))
                .as("git:push at forge@https://forge.example/ is no SERVICE_UNKNOWN")
                .doesNotThrowAnyException();
    }

    @Test
    void adminIsAGitFunctionOfAForgeInstance() {
        assertThatCode(
                        () ->
                                CredentialAdapters.validate(
                                        FORGE,
                                        at(
                                                "forge",
                                                new Credential.Scope("git", List.of("admin")),
                                                "token")))
                .as("git:admin at forge@https://forge.example/ is no FUNCTION_UNKNOWN")
                .doesNotThrowAnyException();
    }

    @Test
    void gitHasItsOwnFunctionsAndKindsWhereTheAdapterListsNoSuchService() {
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        FORGE,
                                        at(
                                                "forge",
                                                new Credential.Scope("git", List.of("merge")),
                                                "token")))
                .isInstanceOf(CredentialRefusal.class)
                .extracting(ex -> ((CredentialRefusal) ex).outcome())
                .isEqualTo("FUNCTION_UNKNOWN");
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        FORGE,
                                        at(
                                                "forge",
                                                new Credential.Scope("git", List.of()),
                                                "header")))
                .isInstanceOf(CredentialRefusal.class)
                .extracting(ex -> ((CredentialRefusal) ex).outcome())
                .isEqualTo("KIND_REFUSED");
    }

    @Test
    void anAdapterWithNoGitAddressHasNoGitService() {
        final AdapterDescription noGit =
                AdapterDescription.of(
                        "adapter-one",
                        List.of(),
                        new AdapterDescription.Service(
                                "review", "Review", 1, List.of("comments"), List.of("token")));
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        noGit,
                                        at(
                                                "adapter-one",
                                                new Credential.Scope("git", List.of()),
                                                "token")))
                .isInstanceOf(CredentialRefusal.class)
                .extracting(ex -> ((CredentialRefusal) ex).outcome())
                .isEqualTo("SERVICE_UNKNOWN");
        assertThat(noGit.gitAddresses()).isEmpty();
    }

    @Test
    void anAdapterThatNamesItsInstancesServesNoRecordAtAnotherAddress() {
        assertThatThrownBy(
                        () ->
                                CredentialAdapters.validate(
                                        FORGE,
                                        new Credential(
                                                "gh-other",
                                                Credential.Instance.at(
                                                        "forge", "https://evil.example/"),
                                                null,
                                                new Credential.Holder("PERSON", null),
                                                null,
                                                "token",
                                                Map.of(),
                                                Map.of(),
                                                Credential.Source.ENVIRONMENT,
                                                "GH_TOKEN",
                                                null,
                                                false)))
                .as("forge does not serve an instance it did not name")
                .isInstanceOf(CredentialRefusal.class)
                .extracting(refusal -> ((CredentialRefusal) refusal).outcome())
                .isEqualTo("INSTANCE_UNKNOWN");
        assertThatCode(() -> CredentialAdapters.validate(FORGE, at("forge", null, "token")))
                .as("its own address is served")
                .doesNotThrowAnyException();
    }
}
