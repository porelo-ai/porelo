package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.vault.CredentialCheckRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialDeclareRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a declaration and a check of a credential answer, without a socket. */
class CredentialDeclareMethodsTest {

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), args -> 0);
    }

    private static Map<String, Object> proposal() {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("id", "forge-token");
        parameters.put("instance", Map.of("adapter", "git", "address", "https://forge.example/"));
        parameters.put("holder", Map.of("kind", "PERSON"));
        parameters.put("kind", "token");
        return parameters;
    }

    private static Map<String, Object> declared(final Map<String, Object> parameters) {
        final CredentialRefusal refusal =
                catchThrowableOfType(
                        CredentialRefusal.class,
                        () ->
                                VaultAsks.credential(
                                        ContractCalls.read(
                                                CredentialDeclareRequest::read, parameters)));
        assertThat(refusal).as("the record cannot be built").isNotNull();
        return ContractCalls.document(
                VaultMethods.refusedDeclaration(
                        ContractCalls.read(CredentialDeclareRequest::read, parameters), refusal));
    }

    @Test
    void anIdTheRecordCannotHoldIsAnOutcomeNotAFailure() {
        final Map<String, Object> parameters = proposal();
        parameters.put("id", "Not An Id");

        assertThat(declared(parameters))
                .containsEntry("outcome", "ID_INVALID")
                .containsEntry("recorded", false)
                .containsEntry("storeStdin", "")
                .containsEntry("storeCommand", List.of())
                .containsKey("record");
    }

    @Test
    void aKindTheRecordCannotHoldIsAnOutcomeNotAFailure() {
        final Map<String, Object> parameters = proposal();
        parameters.put("kind", "Not A Kind");

        assertThat(declared(parameters))
                .containsEntry("outcome", "KIND_REFUSED")
                .containsEntry("recorded", false);
        assertThat(declared(parameters).get("record"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .as("the record echoes what was proposed")
                .containsEntry("id", "forge-token")
                .containsEntry("kind", "Not A Kind");
    }

    @Test
    void anEmptyPathOrIdentityIsEchoedAsLeftOut() {
        final Map<String, Object> parameters = proposal();
        parameters.put("id", "Not An Id");
        parameters.put(
                "instance",
                Map.of("adapter", "git", "address", "https://forge.example/", "path", ""));
        parameters.put("holder", Map.of("kind", "PERSON", "identity", ""));

        final Map<String, Object> plain = proposal();
        plain.put("id", "Not An Id");
        assertThat(declared(parameters)).isEqualTo(declared(plain));
    }

    @Test
    void aMissingServiceOrANullValueIsRefusedByNameNeverReadAsTheWordNull() {
        // A fault inside a nested field names its place there.
        final Map<String, Object> noService = proposal();
        noService.put("exception", Map.of("functions", List.of("push")));
        final ContractException missing =
                catchThrowableOfType(
                        ContractException.class,
                        () ->
                                VaultAsks.credential(
                                        ContractCalls.read(
                                                CredentialDeclareRequest::read, noService)));
        assertThat(missing.error()).isEqualTo("InvalidParameter");
        assertThat(missing.parameters()).containsEntry("parameter", "exception.service");

        final Map<String, Object> nullValue = proposal();
        final Map<String, Object> named = new LinkedHashMap<>();
        named.put("header", null);
        nullValue.put("parameters", named);
        final ContractException nulled =
                catchThrowableOfType(
                        ContractException.class,
                        () ->
                                VaultAsks.credential(
                                        ContractCalls.read(
                                                CredentialDeclareRequest::read, nullValue)));
        assertThat(nulled.error()).isEqualTo("InvalidParameter");
        assertThat(nulled.parameters()).containsEntry("parameter", "parameters");

        final Map<String, Object> noAdapter = proposal();
        noAdapter.put("instance", Map.of("address", "https://forge.example/"));
        assertThat(
                        catchThrowableOfType(
                                        ContractException.class,
                                        () ->
                                                VaultAsks.credential(
                                                        ContractCalls.read(
                                                                CredentialDeclareRequest::read,
                                                                noAdapter)))
                                .parameters())
                .containsEntry("parameter", "instance.adapter");
    }

    private static Map<String, Object> need(final String address) {
        final Map<String, Object> need = new LinkedHashMap<>();
        if (address == null) {
            need.put("instance", Map.of("adapter", "git", "address", "https://forge.example/"));
        } else {
            need.put("address", address);
        }
        need.put("service", "git");
        need.put("holder", Map.of("kind", "PERSON"));
        return Map.of("need", need);
    }

    private Map<String, Object> check(final PoreloContext context, final String address) {
        return ContractCalls.document(
                VaultMethods.checked(
                        context, ContractCalls.read(CredentialCheckRequest::read, need(address))));
    }

    private void declare(final PoreloContext context, final Credential record) throws IOException {
        final Path file = context.paths().vault().credentialRegistry();
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.write(Map.of("credentials", List.of(record.asMap()))));
    }

    private static Credential record(
            final Credential.Source source, final String location, final String expires) {
        return new Credential(
                "forge-token",
                Credential.Instance.at("git", "https://forge.example/"),
                null,
                new Credential.Holder("PERSON", null),
                null,
                "token",
                Map.of(),
                Map.of(),
                source,
                location,
                expires,
                false);
    }

    @Test
    void aCheckAnswersWhatTheNeedWouldFindWithoutAnyNetworkCall() throws IOException {
        final PoreloContext context = context();

        assertThat(check(context, "/srv/repository.git"))
                .as("a local path authenticates to nothing")
                .containsEntry("outcome", "NOT_NEEDED");
        assertThat(check(context, null))
                .as("nothing is declared for the instance")
                .containsEntry("outcome", "NO_CREDENTIAL");

        declare(context, record(Credential.Source.VAULT, null, null));
        final Map<String, Object> noVault = check(context, null);
        assertThat(noVault)
                .as("a record whose secret belongs in a vault that is not there")
                .containsEntry("outcome", "NO_VAULT")
                .containsEntry("storeCommand", List.of("porelo", "vault", "init"));
        assertThat(noVault.get("record"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("id", "forge-token")
                .containsEntry("present", false);

        declare(context, record(Credential.Source.FILE, dir.resolve("none").toString(), null));
        assertThat(check(context, null))
                .as("a file that is not there")
                .containsEntry("outcome", "MISSING_VALUE");

        final Path key = Files.writeString(dir.resolve("token"), "marker");
        declare(context, record(Credential.Source.FILE, key.toString(), null));
        assertThat(check(context, null)).as("a file that is").containsEntry("outcome", "READY");

        declare(context, record(Credential.Source.FILE, key.toString(), "2020-01-01T00:00:00Z"));
        assertThat(check(context, null))
                .as("a secret past its end")
                .containsEntry("outcome", "EXPIRED");
        assertThat(check(context, null).toString())
                .as("no secret is in any answer")
                .doesNotContain("marker");
    }
}
