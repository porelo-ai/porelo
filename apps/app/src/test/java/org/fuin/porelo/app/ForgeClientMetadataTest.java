package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.forge.forgejo.model.CreateRepoOption;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.ReposCreateInOrgRequest;
import org.junit.jupiter.api.Test;

/**
 * The types the forge clients write and read reflectively, declared to the native image by the
 * clients' own jars, and by nobody else.
 */
class ForgeClientMetadataTest {

    private static final Path METADATA =
            Path.of(
                    "src/main/resources/META-INF/native-image",
                    "org.fuin.porelo/porelo-app/reachability-metadata.json");

    private static final String CLIENTS = "META-INF/native-image/org.fuin.porelo/";

    @Test
    void theBinaryDeclaresNoForgeTypeOfItsOwn() throws IOException {
        // The clients ship their types' metadata; a copy here would hide a gap in theirs.
        assertThat(Files.readString(METADATA, StandardCharsets.UTF_8))
                .as("%s names a forge client's type", METADATA)
                .doesNotContain("org.fuin.porelo.forge.");
    }

    @Test
    void everyTypeOfMakingARepositoryIsDeclaredToTheNativeImage() throws IOException {

        // Found by running the binary: every JVM test passed, while 'project create-repository' in
        // the native image could not write its request and said the forge had not answered: an
        // undeclared record has no properties for Jackson there.
        final String metadata = clients();
        final List<String> missing =
                reachable(
                                CreateRepoOption.class,
                                Repository.class,
                                ReposCreateInOrgRequest.class,
                                FullRepository.class)
                        .stream()
                        .filter(type -> !metadata.contains('"' + type + '"'))
                        .toList();
        assertThat(missing)
                .as(
                        "forge types absent from the clients' metadata, so 'project create-repository'"
                                + " cannot make a repository in the native image")
                .isEmpty();
    }

    @Test
    void everyTypeOfProposingACardIsDeclaredToTheNativeImage() throws IOException {
        final String metadata = clients();
        var missing =
                reachable(
                                org.fuin.porelo.forge.github.model.PullsCreateRequest.class,
                                org.fuin.porelo.forge.github.model.PullRequest.class,
                                org.fuin.porelo.forge.github.model.PullRequestSimple.class,
                                org.fuin.porelo.forge.forgejo.model.CreatePullRequestOption.class,
                                org.fuin.porelo.forge.forgejo.model.PullRequest.class)
                        .stream()
                        .filter(type -> !metadata.contains('"' + type + '"'))
                        .toList();
        assertThat(missing)
                .as("proposal forge types must be available to Jackson in the native image")
                .isEmpty();
    }

    /** Every forge client's metadata on the class path, as the clients' jars ship it. */
    private static String clients() throws IOException {
        final StringBuilder all = new StringBuilder();
        for (final String client :
                List.of("porelo-forge-client-github", "porelo-forge-client-forgejo")) {
            try (InputStream in =
                    ForgeClientMetadataTest.class
                            .getClassLoader()
                            .getResourceAsStream(
                                    CLIENTS + client + "/reachability-metadata.json")) {
                assertThat(in).as("%s ships its metadata", client).isNotNull();
                all.append(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return all.toString();
    }

    private static Set<String> reachable(final Class<?>... roots) {
        final Set<String> seen = new TreeSet<>();
        final Deque<Type> open = new ArrayDeque<>(List.of(roots));
        while (!open.isEmpty()) {
            final Type type = open.pop();
            if (type instanceof ParameterizedType parameterized) {
                open.addAll(List.of(parameterized.getActualTypeArguments()));
            } else if (type instanceof WildcardType wildcard) {
                open.addAll(List.of(wildcard.getUpperBounds()));
            } else if (type instanceof Class<?> named
                    && named.getName().startsWith("org.fuin.porelo.forge.")
                    && seen.add(named.getName())
                    && named.isRecord()) {
                for (final RecordComponent component : named.getRecordComponents()) {
                    open.add(component.getGenericType());
                }
            }
        }
        return seen;
    }
}
