package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start whose stock holds no certified key is told so first: neither its project is taken nor a
 * credential checked, both of which would refuse the starts here in words of their own.
 */
@ExtendWith(WatcherStandIn.class)
class StartWithoutACertifiedKeyTest {

    private static final String PURPOSE = "nightly";

    /** A project no organization names: taking it is what refuses it. */
    private static final String ELSEWHERE = "elsewhere";

    /** A project here whose credential goes where nobody declared. */
    private static final String HERE = "here";

    @TempDir Path dir;

    private PoreloContext context;

    @BeforeEach
    void aMachineWithAnOpenVault() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir.resolve("home"));
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().version = "5.8.1";
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                        project: {name: here, security_class: guarded}
                        image: {from: 'ubuntu:24.04'}
                        credentials: {forge: nowhere}
                        """);
        final Path registry = context.paths().projects().projectRegistry();
        Files.createDirectories(registry);
        Files.writeString(registry.resolve(HERE), file + "\n");
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        context.requireOpener(() -> Optional.of("test passphrase".toCharArray()));
    }

    // Harm: the person waits for a whole project to be fetched to learn that a key is missing.
    @Test
    void neitherTheProjectNorACredentialIsAskedFor() throws Exception {
        assertThat(refusal(ELSEWHERE)).isEqualTo("NoCertifiedKey");
        assertThat(refusal(HERE)).isEqualTo("NoCertifiedKey");
    }

    @Test
    void withAKeyBothAre() throws Exception {
        certify(ELSEWHERE);
        certify(HERE);

        assertThat(refusal(ELSEWHERE)).as("taking the project").isNotEqualTo("NoCertifiedKey");
        assertThat(refusal(HERE)).as("its credential").isEqualTo("NoSuchDestination");
    }

    /** The named error or the reason a start that draws its key ends with. */
    private String refusal(final String project) throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                final Map<String, Object> asked =
                        Map.of(
                                "project",
                                project,
                                "repository",
                                project,
                                "noAgent",
                                true,
                                "callerKey",
                                "offer 1",
                                "certifiedAhead",
                                PURPOSE);
                final Object[] answered = new Object[1];
                final ContractException refused =
                        catchThrowableOfType(
                                ContractException.class,
                                () -> answered[0] = client.call("Start", asked).get("reason"));
                return refused != null ? refused.error() : String.valueOf(answered[0]);
            } finally {
                server.close();
                thread.join(Duration.ofSeconds(5));
            }
        }
    }

    private void certify(final String project) throws Exception {
        final Path certifier = dir.resolve("certifier-" + project);
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", certifier.toString());
        final String[] fields = Files.readString(Path.of(certifier + ".pub")).strip().split(" ");
        final KeyStock stock =
                new KeyStock(
                        context, Clock.systemUTC(), asked -> List.of(fields[0] + " " + fields[1]));
        final Instant until = Instant.now().plus(Duration.ofDays(1));
        final KeyRelease release = new KeyRelease(PURPOSE, "", List.of(project), false);
        final KeyStock.Wanted wanted =
                stock.keyStock(project, PURPOSE, release, 1, until).wanted().getFirst();
        final Path key = dir.resolve("key-" + project + ".pub");
        Files.writeString(key, wanted.key() + " stock\n");
        run(
                "ssh-keygen",
                "-q",
                "-s",
                certifier.toString(),
                "-I",
                wanted.keyId(),
                "-n",
                wanted.principal(),
                "-V",
                "-1m:"
                        + DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
                                .withZone(ZoneOffset.UTC)
                                .format(until)
                        + "Z",
                "-O",
                "extension:" + KeyRelease.EXTENSION + "=" + release.value(),
                key.toString());
        final String certificate =
                Files.readString(dir.resolve("key-" + project + "-cert.pub")).strip();
        assertThat(stock.certify(project, PURPOSE, List.of(certificate))).isEqualTo(1);
    }

    private static void run(final String... command) throws Exception {
        final Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }
}
