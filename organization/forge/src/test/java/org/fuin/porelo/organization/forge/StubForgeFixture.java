package org.fuin.porelo.organization.forge;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The stub adapter, started as an executable from the test class path, with answers a test writes.
 */
final class StubForgeFixture {

    static final String TOKEN = "marker";

    static final URI FORGE = URI.create("https://forge.example");

    static final String REPOSITORY = "https://forge.example/acme/app";

    private static final String ANSWERS =
            """
            {"token": "marker",
             "directory": {
               "profiles": {"alice": {"login": "alice", "name": "Alice", "email": "alice@example.org"}},
               "keys": {"alice": {"authentication": ["ssh-ed25519 AAAAone"], "signing": ["ssh-ed25519 AAAAtwo"]},
                        "bob": {"authentication": ["ssh-ed25519 AAAAthree"]}},
               "roles": {"acme": {"alice": "owner", "bob": "member"}},
               "revisions": {"https://forge.example/acme/app": "%s"}},
             "accounts": {%s},
             "deployKeys": {"https://forge.example/acme/app": [
               {"id": "7", "title": "porelo host", "key": "ssh-ed25519 AAAAhost", "readOnly": true},
               {"id": "8", "title": "someone", "key": "ssh-ed25519 AAAAother", "readOnly": true},
               {"id": "9", "title": "porelo host", "key": "ssh-ed25519 AAAAwrite", "readOnly": false}]}
            %s}
            """;

    private final Path directory;

    StubForgeFixture(final Path directory) {
        this.directory = directory;
    }

    /** Writes the answers, with more members before the closing brace, and returns the adapter. */
    ForgeAdapter adapter(final String more) throws IOException {
        return adapter(
                more,
                "\""
                        + StubReader.tokenKey(TOKEN)
                        + "\": {\"porelo/forgeAccountId\": \"7\","
                        + " \"porelo/forgeAccountName\": \"alice\"}");
    }

    /** As {@link #adapter(String)}, with the members of the answers' {@code accounts} given. */
    ForgeAdapter adapter(final String more, final String accounts) throws IOException {
        final Path answers =
                Files.writeString(
                        directory.resolve("answers.json"),
                        ANSWERS.formatted("c".repeat(40), accounts, more),
                        StandardCharsets.UTF_8);
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        final Path sockets = Files.createDirectories(directory.resolve("sockets"));
        return new InstalledForgeAdapter(
                org.fuin.porelo.testing.Adapters.catalogOf(file, StubReader.FORGE),
                StubReader.FORGE,
                sockets,
                LimitFactors.DEFAULT,
                address -> () -> {});
    }

    /** The lines the stub recorded for writes to deploy keys. */
    java.util.List<String> writes() throws IOException {
        final Path file = directory.resolve("deploy-key-writes.jsonl");
        return Files.exists(file) ? Files.readAllLines(file) : java.util.List.of();
    }
}
