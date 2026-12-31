package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A launch checks its credentials once: before it for the daemon, within it at the command line.
 * Each check opens the installed agents once, which is what is counted.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class CredentialsCheckedOnceTest {

    @TempDir Path dir;

    private final AtomicInteger opened = new AtomicInteger();

    private int machines;

    @Test
    void theAnswerBeforeTheLaunchIsTakenAndACommandLinesStartChecksItself() throws Exception {
        final TaskLaunch atTheCommandLine = launch();
        run(atTheCommandLine);
        final int once = opened.getAndSet(0);
        assertThat(once).isPositive();

        final TaskLaunch byTheDaemon = launch();
        assertThat(byTheDaemon.credentialsReady(notices())).isEmpty();
        assertThat(opened).as("the check before the launch ran").hasValue(1);
        run(byTheDaemon);

        assertThat(opened).as("one check in all").hasValue(once);
    }

    // Harm: a project file that changed after the check starts a task nobody checked it for.
    @Test
    void aProjectFileThatChangedSinceIsCheckedAgain() throws Exception {
        run(launch());
        final int once = opened.getAndSet(0);

        final TaskLaunch launch = launch();
        assertThat(launch.credentialsReady(notices())).isEmpty();
        projectFile("changed");
        run(launch);

        assertThat(opened).hasValue(once + 1);
    }

    private void run(final TaskLaunch launch) {
        launch.launch(notices(), running -> 0);
    }

    private static StartNotices notices() {
        return new PrintedNotices(
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()));
    }

    private Path projectFile(final String description) throws Exception {
        return Files.writeString(
                dir.resolve("project.yml"),
                """
                project: {name: p, description: '%s', security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """
                        .formatted(description));
    }

    private TaskLaunch launch() throws Exception {
        final Path machine = Files.createDirectory(dir.resolve("m" + ++machines));
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().version = "5.8.1";
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                machine.resolve("c"),
                                                machine.resolve("d"),
                                                machine.resolve("s"),
                                                SocketPaths.shortest(machine.resolve("r")),
                                                machine),
                                        machine.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(projectFile("first"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(TaskMode.SHELL)
                        .minutes(1)
                        .repository("p")
                        .build();
        return new TaskLaunch(
                context,
                request,
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null,
                OrganizationProjects.of(context),
                () -> {
                    opened.incrementAndGet();
                    return context.agents();
                },
                LaunchOptions.builder(request).build());
    }
}
