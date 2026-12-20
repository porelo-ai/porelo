package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The installation feature a conversation needs, as its transport's {@code settings} answer names
 * it. Harm guarded: a task enrolled in a conversation whose homeserver is being taken out, or one
 * that is not installed, as if it could talk there; and a value the transport chose taken for a
 * feature's name.
 */
class TransportFeatureTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final Map<String, Object> SETTINGS = Map.of("homeserver", "own");

    @TempDir Path dir;

    private Path features;

    private String settingsAnswer = "{}";

    /** What a removal tried while the transport's setup ran, or nothing. */
    private final java.util.List<Object> duringSetup = new java.util.ArrayList<>();

    private boolean tryRemovalAtSetup;

    private final TransportTestRunner fake =
            new TransportTestRunner() {
                @Override
                public org.fuin.porelo.core.process.CommandResult run(
                        final org.fuin.porelo.core.process.Command command) {
                    if (String.join(" ", command.arguments()).contains(" settings")) {
                        answering(" settings", settingsAnswer);
                    }
                    if (tryRemovalAtSetup
                            && String.join(" ", command.arguments()).contains(" setup ")) {
                        final var tried = FeatureLocks.at(features).take("matrix");
                        duringSetup.add(tried);
                        if (tried instanceof FeatureLocks.Taken taken) {
                            try {
                                taken.lock().close();
                            } catch (Exception ex) {
                                throw new IllegalStateException(ex);
                            }
                        }
                    }
                    return super.run(command);
                }
            };

    private PoreloContext context;

    @BeforeEach
    void machine() throws IOException {
        features = Files.createDirectories(dir.resolve("features"));
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(
                                TransportTestRunner.processes(fake, dir.resolve("namespace-tools")),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE);
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter()))).isPresent();
        final Path adapters =
                Files.createDirectories(
                        TransportDirectory.of(context.paths().messaging()).locations().getFirst());
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "chat");
        Files.writeString(adapter, TransportFixture.standIn(adapter));
        adapter.toFile().setExecutable(true);
        fake.answering(
                " describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"secrets\":\"input\",\"conversations\":true,\"lifecycle\":"
                        + "[\"setup\",\"enroll\",\"retire\",\"part\",\"members\",\"settings\"]}");
        fake.answering(" setup ", "{\"conversation\":\"!room\",\"reaches\":[\"chat.example\"]}");
        fake.answering(" enroll ", "{}");
    }

    private TransportLifecycle lifecycle() {
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context)
                        .withFeatures(FeatureLocks.at(features)::forRequest),
                TransportDirectory.of(context.paths().messaging()));
    }

    private void installed(final String feature) throws IOException {
        Files.createFile(features.resolve(feature + ".lock"));
        Files.createDirectory(features.resolve(feature + ".d"));
    }

    private boolean enrollRan() {
        return fake.lines().stream().anyMatch(line -> line.contains(" enroll "));
    }

    @Test
    void theSettingsAnswerNamesTheFeatureItsConversationNeedsOrNone() throws Exception {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        assertThat(lifecycle().settings("chat", SETTINGS).feature()).isEqualTo("matrix");

        settingsAnswer = "{}";
        assertThat(lifecycle().settings("chat", SETTINGS).feature())
                .as("no key: the conversation needs no feature")
                .isNull();
    }

    @Test
    void aFeatureThatIsNoFeaturesNameIsRefusedByName() {
        settingsAnswer = "{\"feature\":\"Not A Name\"}";

        assertThatThrownBy(() -> lifecycle().settings("chat", SETTINGS))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("feature")
                .hasMessageNotContaining("Not A Name");
    }

    @Test
    void anEnrollWhileItsFeatureIsBeingTakenOutIsRefusedWith75() throws Exception {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        installed("matrix");
        final var removal = (FeatureLocks.Taken) FeatureLocks.at(features).take("matrix");
        try (AutoCloseable taken = removal.lock()) {
            assertThatThrownBy(
                            () ->
                                    lifecycle()
                                            .enroll(
                                                    "chat",
                                                    new Chat("p", "plan-1"),
                                                    "porelo-p-t",
                                                    SETTINGS))
                    .isInstanceOf(TransportLifecycle.Refused.class)
                    .hasMessageContaining("matrix is being taken out")
                    .extracting(ex -> ((TransportLifecycle.Refused) ex).code())
                    .isEqualTo(75);
        }
        assertThat(enrollRan()).as("the transport was not asked to enroll").isFalse();
    }

    @Test
    void anEnrollWhoseFeatureIsNotInstalledIsRefusedWith69() {
        settingsAnswer = "{\"feature\":\"matrix\"}";

        assertThatThrownBy(
                        () ->
                                lifecycle()
                                        .enroll(
                                                "chat",
                                                new Chat("p", "plan-1"),
                                                "porelo-p-t",
                                                SETTINGS))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("matrix is not installed")
                .extracting(ex -> ((TransportLifecycle.Refused) ex).code())
                .isEqualTo(69);
        assertThat(enrollRan()).isFalse();
    }

    @Test
    void anEnrollWhoseFeatureIsInstalledAndFreeGoesOnAndHoldsNothingAfter() throws Exception {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        installed("matrix");

        lifecycle().enroll("chat", new Chat("p", "plan-1"), "porelo-p-t", SETTINGS);

        assertThat(enrollRan()).isTrue();
        assertThat(features.resolve("matrix.d")).isEmptyDirectory();
        final var taken = FeatureLocks.at(features).take("matrix");
        assertThat(taken).isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) taken).lock().close();
    }

    @Test
    void anEnrollWhoseSettingsNameNoFeatureAsksNone() throws Exception {
        lifecycle().enroll("chat", new Chat("p", "plan-1"), "porelo-p-t", SETTINGS);

        assertThat(enrollRan()).isTrue();
    }

    private boolean setupRan() {
        return fake.lines().stream().anyMatch(line -> line.contains(" setup "));
    }

    private org.fuin.porelo.core.project.Project project() {
        return org.fuin.porelo.core.project.file.ProjectReader.read(
                new java.io.StringReader(
                        """
                        project:
                          name: "p"
                          security_class: "guarded"
                        image:
                          from: "ubuntu:24.04"
                        mail:
                          transports:
                            chat:
                              homeserver: "own"
                        """),
                "project.yml");
    }

    private TaskConversations conversations() {
        return new TaskConversations(context).featuresAt(FeatureLocks.at(features));
    }

    @Test
    void aStartWhoseConversationsFeatureIsBeingTakenOutRunsNeitherSetupNorEnroll()
            throws Exception {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        installed("matrix");
        final TaskConversations conversations = conversations();
        final var removal = (FeatureLocks.Taken) FeatureLocks.at(features).take("matrix");
        final String refused;
        try (AutoCloseable taken = removal.lock()) {
            refused =
                    conversations.enroll(
                            project(),
                            "porelo-p-t",
                            new Chat("p", "plan-1"),
                            null,
                            new org.fuin.porelo.app.model.StartSteps(step -> {}),
                            false);
        }

        assertThat(refused).contains("matrix is being taken out");
        assertThat(conversations.refusedWith()).isEqualTo(75);
        assertThat(setupRan()).as("setup waits for no removal either").isFalse();
        assertThat(enrollRan()).isFalse();
    }

    @Test
    void aStartWhoseConversationsFeatureIsNotInstalledRunsNeitherSetupNorEnroll() {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        final TaskConversations conversations = conversations();

        final String refused =
                conversations.enroll(
                        project(),
                        "porelo-p-t",
                        new Chat("p", "plan-1"),
                        null,
                        new org.fuin.porelo.app.model.StartSteps(step -> {}),
                        false);

        assertThat(refused).contains("matrix is not installed");
        assertThat(conversations.refusedWith()).isEqualTo(69);
        assertThat(setupRan()).isFalse();
        assertThat(enrollRan()).isFalse();
    }

    @Test
    void aStartHoldsItsConversationsFeatureFromSetupThroughEnroll() throws Exception {
        settingsAnswer = "{\"feature\":\"matrix\"}";
        installed("matrix");
        tryRemovalAtSetup = true;

        assertThat(
                        conversations()
                                .enroll(
                                        project(),
                                        "porelo-p-t",
                                        new Chat("p", "plan-1"),
                                        null,
                                        new org.fuin.porelo.app.model.StartSteps(step -> {}),
                                        false))
                .isNull();
        assertThat(duringSetup)
                .singleElement()
                .as("a removal during setup is refused: the feature is held")
                .isInstanceOf(FeatureLocks.HeldBy.class);
        assertThat(enrollRan()).isTrue();
    }
}
