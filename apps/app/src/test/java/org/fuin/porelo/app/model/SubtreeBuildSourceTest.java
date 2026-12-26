package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.SubtreeSources.SubtreeRow;
import org.fuin.porelo.app.project.SubtreePlace;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A subtree's build source names a credential and never holds its value, and the credential must be
 * the instance's own.
 */
class SubtreeBuildSourceTest {

    private static final String ADDRESS = "https://ci.example/";

    private static final String SECRET = "stub-secret-value";

    private static final Map<String, String> ALONE =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    @TempDir Path dir;

    private PoreloContext context;

    private Path source;

    private Path checkout;

    @BeforeEach
    void aCheckoutAnAdapterAndACredential() throws Exception {
        final CommandRunner runner =
                command -> new ProcessCommandRunner().run(command.withEnvironment(ALONE));
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0,
                        name -> "CI_TOKEN".equals(name) ? SECRET : null);
        final Path adapter =
                Files.createDirectories(
                        context.paths().adapterRoots().getFirst().resolve("stub-ci"));
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwxr-xr-x"));
        Files.writeString(adapter.resolve("adapter"), "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(
                adapter.resolve("adapter"), PosixFilePermissions.fromString("rwxr-xr-x"));
        new CredentialDeclarations(context)
                .recordOnly(
                        new Credential(
                                "ci-entry",
                                new Credential.Instance("stub-ci", ADDRESS, null),
                                null,
                                NeedCredentials.PERSON,
                                null,
                                "token",
                                Map.of(),
                                Map.of(),
                                Credential.Source.ENVIRONMENT,
                                "CI_TOKEN",
                                null,
                                false));
        source = repository("source");
        checkout = repository("app").toRealPath();
        git(
                checkout,
                "subtree",
                "add",
                "-q",
                "--squash",
                "--prefix=lib",
                source.toString(),
                "main");
    }

    @Test
    void theEntrysNameIsKeptAndItsValueIsNowhere() throws Exception {
        final SubtreeSources.Build build = build("stub-ci", ADDRESS, "ci-entry", "all");

        final SubtreeRow kept = keep(build);

        assertThat(kept.build()).isEqualTo(build);
        assertThat(new SubtreeSources(context).kept(checkout, "lib"))
                .isNotNull()
                .extracting(SubtreeSources.Kept::build)
                .isEqualTo(build);
        assertThat(
                        BuildsNeed.token(
                                new NeedCredentials(context),
                                new NeedCredentials(context)
                                        .named(
                                                "ci-entry",
                                                BuildsNeed.of(
                                                        new org.fuin.porelo.core.project.Builds(
                                                                "stub-ci",
                                                                ADDRESS,
                                                                "",
                                                                "all",
                                                                "ci-entry"),
                                                        null,
                                                        BuildsNeed.READ_STATUS),
                                                BuildsNeed.KINDS)))
                .as("the value is there to be read, so it would be found if it were written")
                .isEqualTo(SECRET);
        assertThat(kept.asMap().toString()).contains("ci-entry").doesNotContain(SECRET);
        assertThat(Files.readString(context.paths().projects().subtreeSources()))
                .contains("ci-entry")
                .doesNotContain(SECRET);
    }

    @Test
    void anotherHostAnUnknownEntryAnUnknownAdapterAndAnUnknownLogSettingAreRefused() {
        for (final SubtreeSources.Build refused :
                List.of(
                        build("stub-ci", "https://elsewhere.example/", "ci-entry", null),
                        build("stub-ci", ADDRESS, "no-entry", null),
                        build("other-ci", ADDRESS, "ci-entry", null),
                        build("stub-ci", ADDRESS, "ci-entry", "some"),
                        new SubtreeSources.Build(
                                "stub-ci",
                                ADDRESS,
                                "https://elsewhere.example/api",
                                "ci-entry",
                                null))) {
            assertThatThrownBy(() -> keep(refused)).isInstanceOf(Subtrees.Refused.class);
        }
        assertThat(new SubtreeSources(context).all(checkout)).isEmpty();
    }

    @Test
    void aCredentialForAPartIsTakenForASourceInItAndForNoOther() throws Exception {
        new CredentialDeclarations(context)
                .recordOnly(
                        new Credential(
                                "team-entry",
                                new Credential.Instance("stub-ci", ADDRESS, "team"),
                                null,
                                NeedCredentials.PERSON,
                                null,
                                "token",
                                Map.of(),
                                Map.of(),
                                Credential.Source.ENVIRONMENT,
                                "CI_TOKEN",
                                null,
                                false));
        final var asked = Subtrees.Parts.of(context).build();
        final SubtreeSources.Build named = build("stub-ci", ADDRESS, "team-entry", null);

        assertThat(asked.apply(ADDRESS + "team/lib.git", named)).isNull();
        assertThat(asked.apply(ADDRESS + "other/lib.git", named)).contains("does not fit");
    }

    private SubtreeRow keep(final SubtreeSources.Build build) throws Subtrees.Refused {
        return new Subtrees(context)
                .keep(SubtreePlace.checkout(checkout), "lib", source.toString(), "main", build);
    }

    private static SubtreeSources.Build build(
            final String adapter,
            final String address,
            final String credential,
            final @org.jspecify.annotations.Nullable String logs) {
        return new SubtreeSources.Build(adapter, address, null, credential, logs);
    }

    private Path repository(final String name) throws IOException {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "config", "user.name", name);
        git(made, "config", "user.email", name + "@example.org");
        Files.writeString(made.resolve("FILE"), name + "\n");
        git(made, "add", "FILE");
        git(made, "commit", "-q", "-m", "first");
        return made;
    }

    private static void git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(all).withEnvironment(ALONE));
    }
}
