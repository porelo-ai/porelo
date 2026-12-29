package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.vault.oauth.OAuthHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Keeps every call to another host in the trace: it is sent through the {@code Http} of
 * porelo-forge-http, which tells the observer, and never by the JDK's client or a {@code URL}. Read
 * from the compiled calls, so no spelling of one passes.
 *
 * <p>Harm: a call sent past it works as every other does, and is missing from the trace just where
 * somebody looks for what went wrong.
 */
class OutgoingHttpScanTest {

    private static final String KNOWN = "org.fuin.porelo.acceptance.Artifactory";

    /**
     * The classes that send by themselves, a list that only shrinks: the acceptance kit's stand-in
     * for a package repository, which sets a test up and is part of no program.
     */
    private static final Set<String> SENDS_BY_ITSELF = Set.of(KNOWN);

    /**
     * The classes that name an authorization service in the trace. Each has a provider's or an
     * adapter's name; what has a vault entry's name asks EntryService.
     */
    private static final Set<String> NAMES_A_SERVICE =
            Set.of(
                    "org.fuin.porelo.app.account.CredentialRenewal",
                    "org.fuin.porelo.app.model.EntryService",
                    "org.fuin.porelo.app.vault.AgentLogin",
                    "org.fuin.porelo.app.vault.CredentialSignIn",
                    "org.fuin.porelo.app.vault.RecordRenewal");

    private static final Pattern ARTIFACT = Pattern.compile("<artifactId>([^<]+)</artifactId>");

    private static final Set<String> OPENS = Set.of("openStream", "openConnection", "getContent");

    @Test
    void everyCallIsSentThroughTheHttpBlock() {
        final Set<String> senders = senders(main());

        assertThat(senders).as("the scan finds the known one").contains(KNOWN);
        assertThat(
                        FrozenList.differences(
                                senders,
                                SENDS_BY_ITSELF,
                                "sends by itself: send through porelo-forge-http's Http, so the call"
                                        + " is in the trace",
                                "no longer sends by itself: take it off the list"))
                .as("classes that send past the HTTP block")
                .isEmpty();
    }

    @Test
    void aServiceIsNamedOnlyWhereItsProviderIsKnown() {
        assertThat(
                        FrozenList.differences(
                                callers(main(), OutgoingHttpScanTest::namesAService),
                                NAMES_A_SERVICE,
                                "names a service itself: a vault entry's name must not leave, so ask"
                                        + " EntryService",
                                "no longer names a service: take it off the list"))
                .as("classes that name an authorization service")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            classes = {
                Field.class,
                Local.class,
                Later.class,
                Referred.class,
                Typed.class,
                Returned.class,
                Streamed.class,
                Connected.class
            })
    void theScanFindsAPlantedCall(final Class<?> planted) {
        assertThat(senders(new ClassFileImporter().importClasses(planted)))
                .as("a call in %s", planted.getSimpleName())
                .containsExactly(OutgoingHttpScanTest.class.getName());
    }

    @Test
    void theScanTakesACallThroughTheBlock() {
        assertThat(senders(new ClassFileImporter().importClasses(ThroughTheBlock.class))).isEmpty();
    }

    /** This repository's own main classes; another's library, such as the block, is not among. */
    private static Collection<JavaClass> main() {
        final String root = RepositoryFiles.root().toUri().getPath();
        // A run of some modules alone takes the others from the local Maven repository.
        final Set<String> own = artifacts();
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(
                        location ->
                                location.contains(root)
                                        || own.stream()
                                                .anyMatch(
                                                        id ->
                                                                location.contains(
                                                                        "/org/fuin/porelo/"
                                                                                + id
                                                                                + "/")))
                .importPackages("org.fuin.porelo");
    }

    /** The artifacts this repository's own poms make. */
    private static Set<String> artifacts() {
        final Set<String> found = new TreeSet<>();
        try {
            for (final Path pom : RepositoryFiles.of(RepositoryFiles.root())) {
                if (pom.endsWith("pom.xml")) {
                    final Matcher id =
                            ARTIFACT.matcher(
                                    Files.readString(pom)
                                            .replaceFirst("(?s)<parent>.*?</parent>", ""));
                    assertThat(id.find()).as("an artifactId in %s", pom).isTrue();
                    found.add(id.group(1));
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        assertThat(found).contains("porelo-app", "porelo-acceptance-kit");
        return found;
    }

    private static Set<String> senders(final Collection<JavaClass> classes) {
        return callers(classes, OutgoingHttpScanTest::sends);
    }

    private static Set<String> callers(
            final Collection<JavaClass> classes,
            final java.util.function.Predicate<CodeUnitAccessTarget> asked) {
        final Set<String> found = new TreeSet<>();
        for (final JavaClass each : classes) {
            if (Stream.<JavaCodeUnitAccess<?>>concat(
                            each.getCodeUnitCallsFromSelf().stream(),
                            each.getCodeUnitReferencesFromSelf().stream())
                    .anyMatch(access -> asked.test(access.getTarget()))) {
                found.add(each.getName().replaceFirst("\\$.*", ""));
            }
        }
        return found;
    }

    private static boolean sends(final CodeUnitAccessTarget target) {
        return target.getOwner().isAssignableTo(HttpClient.class)
                        && target.getName().startsWith("send")
                || target.getOwner().isEquivalentTo(URL.class) && OPENS.contains(target.getName());
    }

    private static boolean namesAService(final CodeUnitAccessTarget target) {
        return target.getOwner().isEquivalentTo(OAuthHttp.class)
                && target.getName().equals("<init>");
    }

    /** What a method reference to a send needs. */
    @FunctionalInterface
    private interface Sending {
        Object send(HttpRequest request, java.net.http.HttpResponse.BodyHandler<String> body)
                throws IOException, InterruptedException;
    }

    private record Field(HttpClient http, HttpRequest request) {
        Object call() throws IOException, InterruptedException {
            return http.send(request, BodyHandlers.ofString());
        }
    }

    private record Local(HttpRequest request) {
        Object call() throws IOException, InterruptedException {
            final var client = HttpClient.newBuilder().build();
            return client.send(request, BodyHandlers.ofString());
        }
    }

    private record Later(HttpClient http, HttpRequest request) {
        Object call() {
            return http.sendAsync(request, BodyHandlers.ofString());
        }
    }

    private record Referred(HttpClient http) {
        Sending call() {
            return http::send;
        }
    }

    private record Typed(HttpClient http, HttpRequest request) {
        Object call() throws IOException, InterruptedException {
            return http.<String>send(request, BodyHandlers.ofString());
        }
    }

    private record Returned(HttpRequest request) {
        Object call() throws IOException, InterruptedException {
            return client("any").send(request, BodyHandlers.ofString());
        }

        private static HttpClient client(final String context) {
            return HttpClient.newHttpClient();
        }
    }

    private record Streamed(URL address) {
        Object call() throws IOException {
            return address.openStream();
        }
    }

    private record Connected(URL address) {
        Object call() throws IOException {
            return address.openConnection();
        }
    }

    private record ThroughTheBlock(Http http, Route route, HttpRequest.Builder request) {
        Object call() throws IOException, InterruptedException {
            return http.send(route, request, BodyHandlers.ofString());
        }
    }
}
