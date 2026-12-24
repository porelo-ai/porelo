package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.EntryService;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm guarded: a vault entry's name, which a person chose, stands in a trace; or every service is
 * told by the same word, though its provider is known.
 */
class EntryServiceTest {

    @Test
    void onlyADeclaredProvidersNameIsTold(@TempDir Path dir) throws Exception {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final Path providers = Files.createDirectories(xdg.data().resolve("providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        final Http http = new Http(HttpClient.newHttpClient(), HttpObserver.NONE);

        assertThat(EntryService.reached(context, "example", http).provider())
                .as("a provider's own name")
                .isEqualTo("example");
        assertThat(EntryService.reached(context, "planted-customer", http).provider())
                .as("a person's name for an entry")
                .isEqualTo("credential");
    }
}
