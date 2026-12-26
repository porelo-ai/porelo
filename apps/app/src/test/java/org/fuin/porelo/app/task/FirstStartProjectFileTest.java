package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
}
