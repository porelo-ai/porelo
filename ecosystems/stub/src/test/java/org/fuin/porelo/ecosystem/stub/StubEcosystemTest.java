package org.fuin.porelo.ecosystem.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.EcosystemRefused;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystem;
import org.fuin.porelo.ecosystem.api.NotOffered;
import org.fuin.porelo.ecosystem.api.Offer;
import org.fuin.porelo.ecosystem.api.OfferGone;
import org.fuin.porelo.ecosystem.api.Offers;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Repository;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.ToolAsk;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StubEcosystemTest {

    private static final String ANSWERS =
            """
            {"detect": {
               "kind": {"key": "java", "name": "Java"},
               "findings": [{"part": "TOOLS", "key": "java.version", "value": "25", "file": "pom.xml", "line": 14,
                             "origin": "CHECKOUT", "unknown": false, "note": "from the stub"}],
               "tools": [{"key": "java", "name": "Java", "version": "25", "failure": "",
                          "asks": [{"value": "25", "file": "pom.xml", "line": 14, "origin": "CHECKOUT"}],
                          "findings": ["java.version"]}],
               "unplaced": [{"file": "pom.xml", "line": 40, "note": "a profile", "failure": true}]},
             "configure": {
               "files": [{"path": ".stub/settings", "content": "http://127.0.0.1:1/corp/", "ownerOnly": true}]}}
            """;

    private static final Finding FINDING =
            new Finding(
                    Finding.Part.TOOLS,
                    "java.version",
                    "25",
                    "pom.xml",
                    14,
                    Finding.Origin.CHECKOUT,
                    false,
                    "from the stub");

    private static final Tool JAVA =
            new Tool(
                    "java",
                    "Java",
                    "25",
                    "",
                    List.of(new ToolAsk("25", "pom.xml", 14, Finding.Origin.CHECKOUT)),
                    List.of("java.version"));

    private static final File FILE = new File(".stub/settings", "http://127.0.0.1:1/corp/", true);

    private static final List<Repository> REPOSITORIES =
            List.of(new Repository("corp", "http://127.0.0.1:1/corp/"));

    @TempDir Path directory;

    @Test
    void answersFromItsFileReadAgainOnEveryCall() throws IOException {
        final StubEcosystem stub = new StubEcosystem(answers(ANSWERS));

        assertThat(stub.detect(directory, directory))
                .isEqualTo(
                        new Detection(
                                new ProjectKind("java", "Java"),
                                List.of(FINDING),
                                List.of(JAVA),
                                List.of(new Unplaced("pom.xml", 40, "a profile", true))));
        assertThat(stub.configure(REPOSITORIES)).containsExactly(FILE);

        answers("{\"detect\": {\"findings\": [], \"unplaced\": []}}");
        assertThat(stub.detect(directory, directory))
                .as("what the test wrote since: recognized, with nothing to say")
                .isEqualTo(
                        new Detection(
                                new ProjectKind("stub-ecosystem", "Stub ecosystem"),
                                List.of(),
                                List.of(),
                                List.of()));
        assertThat(stub.configure(REPOSITORIES)).as("no files were written for it").isEmpty();
    }

    @Test
    void resolvesAsItsFileSaysAndWithoutAResolveCannotSay() throws IOException {
        final StubEcosystem stub = new StubEcosystem(answers(ANSWERS));
        assertThatThrownBy(() -> stub.resolve(directory, directory, List.of(FINDING), List.of()))
                .as("unsupported resolution must not look like zero findings")
                .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                .hasMessageContaining("resolve");

        answers(
                """
                {"resolve": {"findings": [{"part": "TOOLS", "key": "run.java", "value": "RUN true",
                  "file": "pom.xml", "line": 14, "origin": "CHECKOUT", "unknown": false, "note": ""}]}}
                """);
        assertThat(stub.resolve(directory, directory, List.of(FINDING), List.of()).findings())
                .as("the answer as the file holds it")
                .containsExactly(
                        new Finding(
                                Finding.Part.TOOLS,
                                "run.java",
                                "RUN true",
                                "pom.xml",
                                14,
                                Finding.Origin.CHECKOUT,
                                false,
                                ""));
    }

    @Test
    void aFileWithoutADetectIsADirectoryItDoesNotRecognize() throws IOException {
        final StubEcosystem stub = new StubEcosystem(answers("{}"));

        assertRefused(stub, EcosystemRefused.Reason.NOT_RECOGNIZED);
    }

    @Test
    void refusesEveryCallAsItsFileSays() throws IOException {
        final StubEcosystem stub =
                new StubEcosystem(
                        answers(
                                "{\"refuse\": {\"reason\": \"UNREADABLE\", \"detail\": \"pom.xml: no\"}}"));

        assertRefused(stub, EcosystemRefused.Reason.UNREADABLE);
        assertThatThrownBy(() -> stub.configure(REPOSITORIES))
                .isInstanceOfSatisfying(
                        EcosystemRefused.class,
                        refused -> assertThat(refused.detail()).isEqualTo("pom.xml: no"));
    }

    @Test
    void findsItsAnswersBesideItselfUnlessTheEnvironmentNamesThem() {
        assertThat(StubEcosystem.answers(null, "/data/porelo/ecosystems/" + StubEcosystem.NAME))
                .isEqualTo(Path.of("/data/porelo/ecosystems/answers.json"));
        assertThat(StubEcosystem.answers("/elsewhere/a.json", "/anywhere/" + StubEcosystem.NAME))
                .isEqualTo(Path.of("/elsewhere/a.json"));
    }

    @Test
    void aMissingOrBrokenFileIsUnreadable() throws IOException {
        assertRefused(
                new StubEcosystem(directory.resolve("missing.json")),
                EcosystemRefused.Reason.UNREADABLE);
        assertRefused(new StubEcosystem(answers("[]")), EcosystemRefused.Reason.UNREADABLE);
        assertRefused(
                new StubEcosystem(answers("{\"detect\": {\"findings\": 1}}")),
                EcosystemRefused.Reason.UNREADABLE);
    }

    private static final String OFFERED =
            """
            {"offered": {"offers": [
               {"id": "corp", "address": "https://127.0.0.1:8443/maven/", "kind": "basic", "login": "builder",
                "header": "", "file": ".m2/settings.xml", "line": 7, "origin": "YOURS", "typed": false},
               {"id": "corp", "address": "https://127.0.0.1:8443/gradle/", "kind": "basic", "login": "builder",
                "header": "", "file": ".m2/settings.xml", "line": 7, "origin": "YOURS", "typed": false},
               {"id": "locked", "address": "https://127.0.0.1:8443/", "kind": "header", "login": "",
                "header": "X-Api-Key", "file": "", "line": 0, "origin": "MACHINE", "typed": true}],
             "notOffered": [{"id": "old", "reason": "it names no login", "file": ".m2/settings.xml",
                             "line": 12, "origin": "YOURS"}],
             "secrets": {"corp": "a plain secret", "locked": "never given"}}}
            """;

    @Test
    void offersAndAnswersTheSecretOfAnOfferAsItsFileSays() throws IOException {
        final StubEcosystem stub = new StubEcosystem(answers(ANSWERS));
        assertThat(stub.offeredCredentials(directory, directory))
                .as("without an offered section it offers none and leaves none out")
                .isEqualTo(Offers.none());
        assertThatThrownBy(() -> stub.offeredSecret(directory, directory, "corp"))
                .isInstanceOf(OfferGone.class);

        answers(OFFERED);
        final Offers offers = stub.offeredCredentials(directory, directory);
        assertThat(offers.offers())
                .extracting(Offer::id, Offer::kind, Offer::address, Offer::origin, Offer::typed)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "corp",
                                Offer.Kind.BASIC,
                                "https://127.0.0.1:8443/maven/",
                                Offer.Origin.YOURS,
                                false),
                        org.assertj.core.groups.Tuple.tuple(
                                "corp",
                                Offer.Kind.BASIC,
                                "https://127.0.0.1:8443/gradle/",
                                Offer.Origin.YOURS,
                                false),
                        org.assertj.core.groups.Tuple.tuple(
                                "locked",
                                Offer.Kind.HEADER,
                                "https://127.0.0.1:8443/",
                                Offer.Origin.MACHINE,
                                true));
        assertThat(offers.notOffered())
                .containsExactly(
                        new NotOffered(
                                "old",
                                "it names no login",
                                ".m2/settings.xml",
                                12,
                                Offer.Origin.YOURS));
        assertThat(stub.offeredSecret(directory, directory, "corp"))
                .as("one id, however many offers share it")
                .isEqualTo("a plain secret");
        assertThatThrownBy(() -> stub.offeredSecret(directory, directory, "locked"))
                .as("a typed id is gone for a plain secret even where the file holds one")
                .isInstanceOfSatisfying(
                        OfferGone.class, gone -> assertThat(gone.id()).isEqualTo("locked"));
        assertThatThrownBy(() -> stub.offeredSecret(directory, directory, "removed"))
                .as("an id the settings no longer hold")
                .isInstanceOf(OfferGone.class);
    }

    @Test
    void servesItsAnswersOffersAndTheirGoneOverTheSocketToTheClientPoreloUses() throws IOException {
        answers(ANSWERS);
        final Path executable = executable();

        try (InstalledEcosystem plugin = new InstalledEcosystem(executable, directory)) {

            assertThat(plugin.ecosystem()).isEqualTo(StubEcosystem.NAME);
            assertThat(plugin.detect(directory, directory).findings()).containsExactly(FINDING);
            assertThat(plugin.configure(REPOSITORIES)).containsExactly(FILE);

            answers(OFFERED);
            assertThat(plugin.description().serves("build-tool", "offered-credentials")).isTrue();
            final Offers offers = plugin.offeredCredentials(directory, directory);
            assertThat(offers.offers())
                    .extracting(Offer::id, Offer::address, Offer::line, Offer::file)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(
                                    "corp", "https://127.0.0.1:8443/maven/", 7, ".m2/settings.xml"),
                            org.assertj.core.groups.Tuple.tuple(
                                    "corp",
                                    "https://127.0.0.1:8443/gradle/",
                                    7,
                                    ".m2/settings.xml"),
                            org.assertj.core.groups.Tuple.tuple(
                                    "locked", "https://127.0.0.1:8443/", 0, ""));
            assertThat(offers.notOffered())
                    .as("what was left out crosses the socket with its reason and place")
                    .singleElement()
                    .satisfies(
                            left -> {
                                assertThat(left.id()).isEqualTo("old");
                                assertThat(left.reason()).isEqualTo("it names no login");
                                assertThat(left.line()).isEqualTo(12);
                            });
            assertThat(plugin.offeredSecret(directory, directory, "corp"))
                    .isEqualTo("a plain secret");
            assertThatThrownBy(() -> plugin.offeredSecret(directory, directory, "locked"))
                    .as("the contract's own error, never a failure of the adapter")
                    .isInstanceOfSatisfying(
                            OfferGone.class, gone -> assertThat(gone.id()).isEqualTo("locked"));
        }
    }

    @Test
    void aCrashWhileAskedIsNamedWithItsExitCodeAndErrorAndNothingElseItPrinted()
            throws IOException {
        // Harm: a person looks for the fault in their project, or reads a password in the answer.
        answers(
                """
                {"end": {"code": 3, "says":
                  "java.lang.IllegalStateException: <password>not-a-real-one</password>"}}
                """);

        try (InstalledEcosystem plugin = new InstalledEcosystem(executable(), directory)) {
            assertThatThrownBy(() -> plugin.detect(directory, directory))
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining(
                            "it ended with exit code 3 (java.lang.IllegalStateException)")
                    .hasMessageNotContaining("not-a-real-one");
        }
    }

    /** The stub as an executable that answers from {@code stub.json}. */
    private Path executable() throws IOException {
        final Path executable =
                Files.createDirectories(directory.resolve(StubEcosystem.NAME))
                        .resolve(StubEcosystem.NAME);
        Files.writeString(
                executable,
                "#!/bin/sh\nexport "
                        + StubEcosystem.ANSWERS
                        + "='"
                        + directory.resolve("stub.json")
                        + "'\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' "
                        + StubEcosystem.class.getName()
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return executable;
    }

    private void assertRefused(final StubEcosystem stub, final EcosystemRefused.Reason reason) {
        assertThatThrownBy(() -> stub.detect(directory, directory))
                .isInstanceOfSatisfying(
                        EcosystemRefused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    private Path answers(final String json) throws IOException {
        return Files.writeString(directory.resolve("stub.json"), json, StandardCharsets.UTF_8);
    }
}
