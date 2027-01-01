package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Signs in over a login container whose files podman copies from outside, and over one whose files
 * are read inside it by its own {@code tar}. The container is a folder of the test's, which both
 * ways really read.
 */
@Isolated("names a program in podman's place for the whole process")
class LoginCopyWaysTest {

    private static final char[] PASSPHRASE = "fake-passphrase".toCharArray();

    private static final String GVISOR = "/usr/lib/porelo-gvisor/current/runsc";

    private static final String TOKEN = "fake-token";

    @TempDir Path dir;

    /** What the container's files are in. */
    private Path box;

    /** Where a container that podman no longer runs is marked. */
    private Path gone;

    private final CountDownLatch stopped = new CountDownLatch(1);

    /** Each folder the agent's extractor was given. */
    private final List<Path> read = new CopyOnWriteArrayList<>();

    private @org.jspecify.annotations.Nullable String before;

    @BeforeEach
    void aLoginThatHasWrittenItsCredential() throws IOException {
        box = Files.createDirectory(dir.resolve("box"));
        gone = dir.resolve("gone");
        Files.createDirectories(box.resolve("tmp"));
        Files.writeString(
                Files.createDirectories(box.resolve("home/agent/.example/keys")).resolve("token"),
                TOKEN);
        before = System.getProperty(Podman.NAMED);
        inside("");
    }

    @AfterEach
    void nameTheProgramOfBefore() {
        if (before == null) {
            System.clearProperty(Podman.NAMED);
        } else {
            System.setProperty(Podman.NAMED, before);
        }
    }

    /** Names podman's stand-in, whose exec runs the copy's script over the folder. */
    private void inside(final String first) throws IOException {
        final Path program = dir.resolve("podman");
        Files.writeString(
                program,
                """
                #!/bin/sh
                [ "$1" = exec ] || exit 125
                echo asked >> '%s'
                [ ! -e '%s' ] || exit 125
                %s
                while [ "$1" != -c ]; do shift; done
                exec /bin/sh -c "$2" sh '%s'"$4" '%s'"$5" "$6"
                """
                        .formatted(dir.resolve("asked"), gone, first, box, box));
        assertThat(program.toFile().setExecutable(true)).isTrue();
        System.setProperty(Podman.NAMED, program.toString());
    }

    /** Podman's answers about a container of this runtime, its copy from outside among them. */
    private CommandResult answer(
            final FakeCommandRunner rest, final String runtime, final Command command) {
        final List<String> arguments = command.arguments();
        if (arguments.contains("{{.OCIRuntime}}")) {
            return new CommandResult(command, 0, runtime + "\n", "");
        }
        if (arguments.contains("{{.State.Pid}} {{.ID}}")) {
            return new CommandResult(
                    command, 0, (stopped.getCount() == 0 ? "0" : "4242") + " a1b2c3d4e5f6\n", "");
        }
        if (arguments.contains("stop")) {
            try {
                Files.writeString(gone, "");
            } catch (final IOException ex) {
                throw new UncheckedIOException(ex);
            }
            stopped.countDown();
        }
        if (arguments.contains("cp")) {
            final String from = arguments.get(arguments.size() - 2);
            final int exit;
            try {
                exit =
                        runtime.equals(GVISOR) || Files.exists(gone)
                                ? 125
                                : new ProcessBuilder(
                                                "cp",
                                                "-R",
                                                box + from.substring(from.indexOf(':') + 1),
                                                arguments.getLast())
                                        .redirectErrorStream(true)
                                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                        .start()
                                        .waitFor();
            } catch (final IOException ex) {
                throw new UncheckedIOException(ex);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
            return new CommandResult(command, exit, "", exit == 0 ? "" : "no such file");
        }
        return rest.run(command);
    }

    private PoreloContext context(final String runtime) {
        final FakeCommandRunner rest = new FakeCommandRunner();
        final PoreloContext context =
                new PoreloContext(
                                command -> answer(rest, runtime, command),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                this::onTheTerminal)
                        .withRuntimes(TestRuntimes.PODMAN)
                        .withLimits(LimitFactors.parse("polling=0.1"));
        context.vault().write(new LinkedHashMap<>(), PASSPHRASE.clone());
        return context;
    }

    /** The login holds its terminal until its container is stopped. */
    private int onTheTerminal(final List<String> command) {
        if (!command.contains("run")) {
            return 0;
        }
        try {
            return stopped.await(20, TimeUnit.SECONDS) ? 143 : -1;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private AgentLogin.Signing signing() {
        return signing(
                folder -> {
                    read.add(folder);
                    return token(folder);
                });
    }

    private static Optional<Credential> token(final Path folder) {
        final Path token = folder.resolve("keys/token");
        try {
            return Files.exists(token)
                    ? Optional.of(Credential.of("oauth", Files.readString(token)))
                    : Optional.empty();
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static AgentLogin.Signing signing(
            final Function<Path, Optional<Credential>> extractor) {
        return new AgentLogin.Signing(
                "example",
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                                name: example
                                binary: echo
                                git_identity:
                                  name: Example
                                  email: noreply@example.com
                                headless:
                                  prompt_flag: '-p'
                                config_dir: ~/.example
                                login:
                                  arguments: [marker]
                                """),
                        "test.yaml"),
                extractor);
    }

    private AgentLogin.Result signIn(final PoreloContext context) {
        return new LoginRun(context, AgentLogin.Parts.of(context))
                .run(
                        signing(),
                        List.of("echo", "marker"),
                        "~/.example",
                        VaultFile.Opener.passphrase(PASSPHRASE.clone()),
                        null,
                        null,
                        new PrintWriter(new StringWriter()));
    }

    // Harm: a sign-in is lost where podman does not reach the container's files, or its plaintext
    // lies outside the memory it is meant to pass through.
    @ParameterizedTest
    @ValueSource(strings = {"crun", GVISOR})
    void aSignInIsCollectedByBothWaysThroughTheRuntimeFolderAlone(final String runtime)
            throws IOException {
        final PoreloContext context = context(runtime);

        final AgentLogin.Result result = signIn(context);

        assertThat(result.outcome()).as(result.detail()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(context.vault().read(PASSPHRASE.clone()).get("example").value())
                .isEqualTo(TOKEN);
        assertThat(Files.exists(dir.resolve("asked")))
                .as("read inside the container, and only where podman does not reach it")
                .isEqualTo(runtime.equals(GVISOR));
        assertThat(read)
                .isNotEmpty()
                .allMatch(folder -> folder.startsWith(LoginSweeps.copiesBase(context)));
        assertThat(LoginSweeps.copiesBase(context)).isEmptyDirectory();
    }

    // Harm: a sign-in whose container is not up yet, or has written nothing yet, is given up.
    @Test
    void whatIsNotThereYetIsLookedAtAgain() throws IOException {
        final Path asked = dir.resolve("asked");
        inside("[ \"$(grep -c . '" + asked + "')\" -gt 3 ] || exit 125");

        final AgentLogin.Result result = signIn(context(GVISOR));

        assertThat(result.outcome()).as(result.detail()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(Files.readAllLines(asked)).hasSizeGreaterThan(3);
    }

    // Harm: the person signs in, waits, and is told that the login left nothing, never why.
    @Test
    void anImageWithoutTarEndsTheSignInAndSaysSo() throws IOException {
        inside("exit 3");
        final PoreloContext context = context(GVISOR);

        final AgentLogin.Result result = signIn(context);

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("holds no tar").contains("nothing was stored");
        assertThat(stopped.getCount()).as("the login was ended, not waited for").isZero();
        assertThat(Files.readAllLines(dir.resolve("asked")))
                .as("the watch asked once; the run asks for the exit once more at most")
                .hasSizeLessThanOrEqualTo(2);
        assertThat(context.vault().read(PASSPHRASE.clone())).isEmpty();
        assertThat(LoginSweeps.copiesBase(context)).isEmptyDirectory();
    }

    @Test
    void anArchiveThatIsNotTakenEndsTheSignInAndSaysSo() throws IOException {
        Files.createSymbolicLink(box.resolve("home/agent/.example/marker"), Path.of("/etc"));
        final PoreloContext context = context(GVISOR);

        final AgentLogin.Result result = signIn(context);

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("a link").doesNotContain("marker");
        assertThat(context.vault().read(PASSPHRASE.clone())).isEmpty();
    }

    // Harm: the last look, where the watch had none, says "no credential" for a refusal.
    @Test
    void theLastLookSaysARefusalToo() throws IOException {
        inside("exit 3");
        final PoreloContext context = context(GVISOR);

        final AgentLogin.Result result =
                new LoginStore(context, AgentLogin.Parts.of(context))
                        .collected(
                                context.runtime(),
                                signing(),
                                "porelo-login-1000000000001",
                                "~/.example",
                                VaultFile.Opener.passphrase(PASSPHRASE.clone()),
                                null,
                                new PrintWriter(new StringWriter()),
                                Files.createDirectory(dir.resolve("collected")),
                                new AtomicReference<>(),
                                new AtomicReference<>(),
                                0,
                                LoginSweeps.Waited.ENDED);

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("holds no tar");
    }

    /** Lets the watch alone look until it ends, as a whole sign-in removes all at its end. */
    private AgentLogin.@org.jspecify.annotations.Nullable Result watched(
            final String runtime, final Path into, final AgentLogin.Signing agent)
            throws InterruptedException {
        final PoreloContext context = context(runtime);
        final AtomicReference<AgentLogin.Result> stored = new AtomicReference<>();
        final AtomicBoolean ended = new AtomicBoolean();
        final Thread watch =
                Thread.ofVirtual()
                        .start(
                                () ->
                                        new LoginStore(context, AgentLogin.Parts.of(context))
                                                .watchFor(
                                                        context.runtime(),
                                                        agent,
                                                        "porelo-login-1000000000001",
                                                        "~/.example",
                                                        into,
                                                        new AtomicReference<>(),
                                                        stored,
                                                        ended,
                                                        new LoginStore.Ending(),
                                                        VaultFile.Opener.passphrase(
                                                                PASSPHRASE.clone()),
                                                        dir.resolve("exit"),
                                                        new AtomicReference<>()));
        watch.join(java.time.Duration.ofSeconds(15));
        ended.set(true);
        assertThat(watch.join(java.time.Duration.ofSeconds(15))).isTrue();
        return stored.get();
    }

    private static List<String> names(final Path folder) {
        try (Stream<Path> all = Files.list(folder)) {
            return all.map(each -> each.getFileName().toString()).sorted().toList();
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void change(final Change change) {
        try {
            change.run();
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** What the agent does in its container between two looks. */
    private interface Change {
        void run() throws IOException;
    }

    // Harm: an agent that shows another file at each look fills this machine's memory.
    @ParameterizedTest
    @ValueSource(strings = {"crun", GVISOR})
    void eachLookHoldsItsOwnFilesAloneAndNothingIsLeftOfIt(final String runtime) throws Exception {
        final Path into = Files.createDirectory(dir.resolve("watch"));
        final Path inside = box.resolve("home/agent/.example");
        final List<List<String>> seen = new CopyOnWriteArrayList<>();
        Files.writeString(inside.resolve("marker-0"), "x");

        final AgentLogin.Result result =
                watched(
                        runtime,
                        into,
                        signing(
                                folder -> {
                                    seen.add(names(folder));
                                    final int look = seen.size();
                                    change(
                                            () ->
                                                    Files.move(
                                                            inside.resolve("marker-" + (look - 1)),
                                                            inside.resolve("marker-" + look)));
                                    return look < 3 ? Optional.empty() : token(folder);
                                }));

        assertThat(result).isNotNull();
        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(seen)
                .containsExactly(
                        List.of("keys", "marker-0"),
                        List.of("keys", "marker-1"),
                        List.of("keys", "marker-2"));
        assertThat(into).isEmptyDirectory();
    }

    // Harm: the person signs in, and the credential is never found, as an earlier look is in its
    // way.
    @ParameterizedTest
    @ValueSource(strings = {"crun", GVISOR})
    void aNameThatTurnsFromFileToFolderStopsNoLaterLook(final String runtime) throws Exception {
        final Path into = Files.createDirectory(dir.resolve("watch"));
        final Path inside = box.resolve("home/agent/.example");
        Files.move(inside.resolve("keys"), dir.resolve("keys-later"));
        Files.writeString(inside.resolve("keys"), "a file first");

        final AgentLogin.Result result =
                watched(
                        runtime,
                        into,
                        signing(
                                folder -> {
                                    if (Files.isRegularFile(folder.resolve("keys"))) {
                                        change(
                                                () -> {
                                                    Files.delete(inside.resolve("keys"));
                                                    Files.move(
                                                            dir.resolve("keys-later"),
                                                            inside.resolve("keys"));
                                                });
                                    }
                                    return token(folder);
                                }));

        assertThat(result).isNotNull();
        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(into).isEmptyDirectory();
    }

    // Harm: a look that failed leaves the agent's files, a credential among them, and the next
    // adds to them.
    @ParameterizedTest
    @ValueSource(strings = {"crun", GVISOR})
    void aLookThatFailsIsRemovedTooAndLookedAtAgain(final String runtime) throws Exception {
        final Path into = Files.createDirectory(dir.resolve("watch"));
        final List<Integer> beside = new CopyOnWriteArrayList<>();

        final AgentLogin.Result result =
                watched(
                        runtime,
                        into,
                        signing(
                                folder -> {
                                    beside.add(names(into).size());
                                    if (beside.size() < 3) {
                                        throw new IllegalStateException("cannot be read yet");
                                    }
                                    return token(folder);
                                }));

        assertThat(result).isNotNull();
        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(beside).as("one look's folder at a time").containsExactly(1, 1, 1);
        assertThat(into).isEmptyDirectory();
    }

    // Harm: clearing up after a look removes or opens a folder of the person's a link names, or
    // leaves what the agent made read-only. Podman alone: the other way takes no link.
    @Test
    void aLookIsRemovedWithoutFollowingALinkAndThoughAFolderIsReadOnly() throws Exception {
        final Path into = Files.createDirectory(dir.resolve("watch"));
        final Path outside = Files.createDirectory(dir.resolve("outside"));
        Files.writeString(outside.resolve("kept"), "the person's");
        Files.setPosixFilePermissions(outside, PosixFilePermissions.fromString("r-xr-x---"));
        final Path inside = box.resolve("home/agent/.example");
        Files.createSymbolicLink(inside.resolve("marker"), outside);
        Files.setPosixFilePermissions(
                inside.resolve("keys"), PosixFilePermissions.fromString("r-x------"));

        final AgentLogin.Result result = watched("crun", into, signing());

        assertThat(result).isNotNull();
        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(into).isEmptyDirectory();
        assertThat(outside.resolve("kept")).hasContent("the person's");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(outside)))
                .isEqualTo("r-xr-x---");
    }
}
