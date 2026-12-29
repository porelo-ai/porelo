package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProjectApprovals;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A new repository's draft at a first start: the hash a yes names, and a yes that came late. */
class FirstStartDraftTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    private static final String TEXT = "image:\n  from: ubuntu:24.04\n";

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
        runner.answering("--show-toplevel", checkout.toString());
        runner.answering("get-url origin", ORIGIN);
    }

    private FirstStart.Answer question(final String hash) {
        return new FirstStart.Answer(
                FirstStart.Outcome.ASK_NEW,
                List.of(),
                List.of(),
                List.of(),
                TEXT,
                hash,
                "shop",
                checkout.resolve(FirstStartDraft.REPOSITORY_FILE),
                List.of(),
                ORIGIN);
    }

    @Test
    void aYesNamesTheFileAndThePersonsOwnFileBesideIt() throws Exception {
        final String alone = FirstStartDraft.repositoryHash(TEXT, null);
        assertThat(alone).isEqualTo(FirstStart.hash(FirstStartDraft.REPOSITORY_FILE, TEXT));

        Files.writeString(
                checkout.resolve(FirstStartDraft.OVERRIDE_FILE),
                "image:\n  env:\n    OWN: \"marker\"\n");
        final FirstStartDraft.OwnFile own = FirstStartDraft.override(checkout);

        assertThat(own).isNotNull();
        assertThat(FirstStartDraft.repositoryHash(TEXT, own))
                .as("the same yes allows the person's own file, so it names it")
                .isNotEqualTo(alone);
        assertThat(FirstStartDraft.override(root)).as("no own file").isNull();
    }

    @Test
    void theRepositorysFileKeepsTheContainerImagesFound() {
        assertThat(
                        FirstStartDraft.repositoryDraft(
                                "project:\n  name: shop-project\n  security_class: guarded\n"
                                        + "image:\n  from: ubuntu:24.04\n"
                                        + "containers:\n  images: [\"postgres:16\"]\n"))
                .contains("containers:\n  images:\n")
                .contains("postgres:16");
    }

    @Test
    void theRepositorysFileKeepsTheView() {
        final String project =
                "project:\n  name: shop-project\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n";

        assertThat(FirstStartDraft.repositoryDraft(project + "view:\n  browser: true\n"))
                .contains("view:\n  browser: true\n");
        assertThat(FirstStartDraft.repositoryDraft(project + "view:\n  browser: false\n"))
                .contains("view:\n  browser: false\n");
        assertThat(FirstStartDraft.repositoryDraft(project)).doesNotContain("view");
    }

    @Test
    void aTextChangedSinceTheQuestionWritesNothing() {
        assertThatThrownBy(
                        () ->
                                new FirstStartDraft(context)
                                        .takeRepository(
                                                question("not-what-was-read"),
                                                checkout.resolve(FirstStartDraft.REPOSITORY_FILE)))
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(FirstStart.Reason.MOVED_ON));

        assertThat(checkout.resolve(FirstStartDraft.REPOSITORY_FILE)).doesNotExist();
    }

    @Test
    void aFileThatAppearedMeanwhileIsNeverWrittenOver() throws Exception {
        final Path file =
                Files.writeString(checkout.resolve(FirstStartDraft.REPOSITORY_FILE), "marker\n");

        assertThatThrownBy(
                        () ->
                                new FirstStartDraft(context)
                                        .takeRepository(
                                                question(
                                                        FirstStartDraft.repositoryHash(TEXT, null)),
                                                file))
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(FirstStart.Reason.MOVED_ON);
                            assertThat(refused.detail()).contains("appeared since it was read");
                        });

        assertThat(file).hasContent("marker\n");
    }

    @Test
    void anExistingRepositoryFileIsKnownByItsHash() throws Exception {
        final Path file =
                Files.writeString(checkout.resolve(FirstStartDraft.REPOSITORY_FILE), TEXT);

        final FirstStart.Answer answer =
                new FirstStartDraft(context).knownRepository(file, checkout, ORIGIN);

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.KNOWN);
        assertThat(answer.hash())
                .isEqualTo(
                        ProjectApprovals.hash(checkout, List.of(FirstStartDraft.REPOSITORY_FILE)));
        assertThat(answer.target()).isEqualTo(file);
    }
}
