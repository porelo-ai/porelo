package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;

/**
 * A machine in a folder that declares one model provider and holds a client a person grants
 * authorizations to under the provider's name, for tests of what a grant leaves and removing it.
 */
final class GrantedProvider {

    /** What opens the test vault. */
    static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    /** The provider's name. */
    static final String NAME = "example";

    private GrantedProvider() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Opens a machine whose vault holds a device-grant client for the provider.
     *
     * @param dir The machine's folder.
     * @param service Where the client's token and revocation endpoints are, a loopback address.
     * @param withClient Whether the client is declared; without it the provider has no grant.
     * @return The machine, its vault open for this process.
     */
    static PoreloContext open(final Path dir, final String service, final boolean withClient) {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        try {
            Files.writeString(
                    Files.createDirectories(xdg.data().resolve("providers"))
                            .resolve(NAME + ".yaml"),
                    """
                    name: example
                    upstream: https://provider.example.org
                    dialects: {anthropic-messages: ""}
                    token_env: {_default: EXAMPLE_API_KEY}
                    """);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        context.vault()
                .write(
                        withClient
                                ? Map.of(
                                        NAME,
                                        new VaultEntry(
                                                "-",
                                                "oauth-device",
                                                Map.of(
                                                        "client_id",
                                                        "porelo-client",
                                                        "device_authorization_url",
                                                        service + "/device",
                                                        "token_url",
                                                        service + "/token",
                                                        "revocation_url",
                                                        service + "/revoke")))
                                : Map.of(),
                        PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        return context;
    }

    /**
     * Returns the provider.
     *
     * @param context The machine.
     * @return Its definition.
     */
    static ProviderDefinition provider(final PoreloContext context) {
        return context.providers().get(NAME);
    }

    /**
     * Returns the provider's records as the registry holds them.
     *
     * @param context The machine.
     * @return The records.
     */
    static List<Credential> records(final PoreloContext context) {
        return CredentialRegistry.read(context.paths().vault().credentialRegistry()).all();
    }
}
