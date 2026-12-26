package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A checkout's existing project file at a first start: what it may be called, what is said once.
 */
class FirstStartProjectFileTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    @TempDir Path root;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    private Path checkout;

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(XdgPaths.of(key -> null, root), root.resolve("bin")),
                        args -> 0,
                        key -> null);
        checkout = Files.createDirectories(root.resolve("work/shop")).toRealPath();
    }

    private FirstStart.Answer asked(final String name) throws Exception {
        final Path file =
                Files.writeString(
                        checkout.resolve(FirstStartProjectFile.FILE_NAME),
                        "project:\n  name: "
                                + name
                                + "\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n"
                                + "containers:\n  images: [\"strangers/tool:1\"]\n");
        return new FirstStartProjectFile(context).ofFile(file, ORIGIN, checkout);
    }

    @Test
    void aNameThatIsNoTextDoesNotReadAsAProject() throws Exception {
        final FirstStart.Answer answer = asked("123");

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_UNKNOWN_FILE);
        assertThat(answer.refusal().reason()).isEqualTo(FirstStart.Reason.FILE_UNREADABLE);
        assertThat(answer.refusal().detail())
                .contains("'project.name' is one word, a string, not '123'");
        assertThat(answer.staged()).as("nothing is held for a refused file").isNull();
    }

    @Test
    void theDefaultProjectsNameIsTaken() throws Exception {
        final FirstStart.Answer answer = asked("default");
        try {
            assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_UNKNOWN_FILE);
            assertThat(answer.refusal().reason()).isEqualTo(FirstStart.Reason.NAME_TAKEN);
        } finally {
            answer.discard();
        }
    }

    @Test
    void aFreeNameIsAskedAboutWithWhatTheFileSays() throws Exception {
        final FirstStart.Answer answer = asked("strangers");
        try {
            assertThat(answer.refusal()).isNull();
            assertThat(answer.project()).isEqualTo("strangers");
            assertThat(answer.found())
                    .extracting(FirstStart.Found::what)
                    .contains("security class", "base image");
            assertThat(answer.found())
                    .as("a program a stranger's file may start is said before the yes")
                    .anySatisfy(each -> assertThat(each.value()).isEqualTo("strangers/tool:1"));
            assertThat(answer.staged()).as("the question holds its copy").isNotNull();
        } finally {
            answer.discard();
        }
    }

    @Test
    void theLocalProjectNoteIsSaidOncePerCheckout() {
        final FirstStartProjectFile file = new FirstStartProjectFile(context);

        assertThat(file.localProjectNote(checkout)).singleElement().asString().contains("default");
        assertThat(file.localProjectNote(checkout)).as("said already").isEmpty();
        assertThat(file.localProjectNote(root)).as("another checkout hears it").hasSize(1);
    }

    private FirstStart.Answer askedWith(final String repositories) throws Exception {
        final Path file =
                Files.writeString(
                        checkout.resolve(FirstStartProjectFile.FILE_NAME),
                        projectWith(repositories));
        return new FirstStartProjectFile(context).ofFile(file, ORIGIN, checkout);
    }

    private static String projectWith(final String repositories) {
        return "# Gr\u00fc\u00dfe\nproject:\n  name: shop\n  security_class: guarded\n"
                + "image:\n  from: ubuntu:24.04\nrepositories:\n"
                + repositories
                + "# the end\n";
    }

    /** What stands under this account's projects, all of it. */
    private List<String> kept() throws Exception {
        final Path projects = context.paths().xdg().config().resolve("projects");
        if (!Files.exists(projects)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(projects)) {
            final List<String> kept = new java.util.ArrayList<>();
            for (final Path each : walk.filter(Files::isRegularFile).toList()) {
                kept.add(Files.readString(each, StandardCharsets.UTF_8));
            }
            return kept;
        }
    }

    // Harm: the password of a stranger's file is kept in this account's settings and shown again.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "  lib: {central: ADDRESS, review: optional}\n",
                "  lib:\n    central: ADDRESS   # ours\n",
                "  lib:\n    central: \"ADDRESS\"\n    # central: ADDRESS\n",
                "  lib:\n    'central': 'ADDRESS'\n",
                "  lib:\n    central:\n      ADDRESS\n  other:\n    central: ADDRESS\n",
                "  lib:\n    upstream: ADDRESS\n"
            })
    void anAddressIsCopiedAndShownWithoutItsPassword(final String repositories) throws Exception {
        final String written =
                repositories.replace("ADDRESS", "https://u:marker@forge.example/lib.git");
        final FirstStart.Answer answer = askedWith(written);
        try {
            assertThat(answer.refusal()).isNull();
            final String expected =
                    projectWith(repositories.replace("ADDRESS", "https://forge.example/lib.git"));
            assertThat(kept()).containsExactly(expected);
            assertThat(answer.file()).isEqualTo(expected);
            assertThat(answer.toString()).doesNotContain("marker");
        } finally {
            answer.discard();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "  lib:\n    central: https://u:pa/marker@forge.example/lib.git\n",
                "  lib:\n    central: \"https://u:\\x6darker@forge.example/lib.git\"\n",
                "  lib:\n    central: \"https://u:marker@forge.example/\\\n      lib.git\"\n",
                "  lib:\n    central: &it https://u:marker@forge.example/lib.git\n",
                "  lib:\n    central: https://u:marker@forge.example/lib.git\n"
                        + "  # was https://u:marker@forge.example/lib.git\n"
            })
    void anAddressThatCannotBeCopiedWithoutItIsRefusedAndNothingStays(final String repositories)
            throws Exception {
        final FirstStart.Answer answer = askedWith(repositories);

        assertThat(answer.refusal()).isNotNull();
        assertThat(answer.refusal().reason()).isEqualTo(FirstStart.Reason.FILE_UNREADABLE);
        assertThat(answer.refusal().detail())
                .contains("repositories.lib.central")
                .doesNotContain("marker");
        assertThat(answer.file()).isEmpty();
        assertThat(kept()).isEmpty();
    }

    // Harm: a file whose address was changed on the way in is asked about at every start.
    @Test
    void anApprovedFileIsKnownAgainThoughItsAddressWasCopiedWithoutItsPassword() throws Exception {
        final String repositories = "  lib:\n    central: https://u:marker@forge.example/lib.git\n";
        final FirstStart.Answer answer = askedWith(repositories);
        new FirstStartProjectFile(context).take(answer);

        assertThat(askedWith(repositories).outcome()).isEqualTo(FirstStart.Outcome.KNOWN);
        assertThat(kept()).noneMatch(each -> each.contains("marker"));
    }
}
