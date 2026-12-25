package org.fuin.porelo.agent.impl.stub;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link StubAgent}.
 *
 * <p>The ones that matter check the definition and the script it installs agree. A stub whose
 * definition promises a reach the script never makes would pass every check in the acceptance suite
 * while proving nothing, which is the one way this agent can be worse than no agent.
 */
class StubAgentTest {

    private final StubAgent agent = new StubAgent();

    @Test
    void theStubNamesEachMcpServerWithItsOwnTokenInAFileOfItsOwner() {
        final var servers =
                List.of(
                        new org.fuin.porelo.agent.api.McpServer("a", "http://gate/", "token-a"),
                        new org.fuin.porelo.agent.api.McpServer("b", "http://gate/", "token-b"));
        final var files =
                agent.containerSetup()
                        .files(
                                new org.fuin.porelo.agent.api.SetupContext(
                                        "t", "api-key", "/workspace", "", "p", 0, servers));

        assertThat(files).hasSize(1);
        assertThat(files.getFirst().ownerOnly()).as("it holds tokens").isTrue();
        final Map<?, ?> read =
                (Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(files.getFirst().content());
        assertThat(((Map<?, ?>) read.get("mcpServers")).keySet()).hasToString("[a, b]");
        assertThat(files.getFirst().content()).contains("Bearer token-a", "Bearer token-b");
        assertThat(
                        agent.containerSetup()
                                .files(
                                        new org.fuin.porelo.agent.api.SetupContext(
                                                "t",
                                                "api-key",
                                                "/workspace",
                                                "",
                                                "p",
                                                0,
                                                List.of())))
                .isEmpty();
    }

    @Test
    void theStubReadsItsOwnAnswersUsageAndOthersNot() {
        assertThat(agent.definition().usage().paths()).containsExactly("/v1/stub-answers");
        final var usage =
                agent.readUsage(
                        "/v1/stub-answers",
                        "{}",
                        true,
                        List.of("data: hello", "data: stub-usage input=12 output=34"),
                        200,
                        java.util.Map.of());

        assertThat(usage).isNotNull();
        assertThat(usage.input()).isEqualTo(12L);
        assertThat(usage.output()).isEqualTo(34L);
        assertThat(usage.reported()).containsExactly("input", "output");
        assertThat(
                        agent.readUsage(
                                "/v1/stub-answers",
                                "{}",
                                false,
                                List.of("{}"),
                                200,
                                java.util.Map.of()))
                .isNull();
    }

    @Test
    void aControlledLoginWaitsForInputIgnoringCtrlCAndStoresNothingUntilThen(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        // An automatic login would let the acceptance task start without ever exercising its wait;
        // and an agent's device-code page that ignores Ctrl-C left the person no way out, so the
        // suite proves Porelo's own way out against a stub that does the same.
        final java.nio.file.Path script = dir.resolve("stub.sh");
        java.nio.file.Files.writeString(script, renderedScript());
        final ProcessBuilder command =
                new ProcessBuilder("sh", script.toString(), "login", "--wait-for-input");
        command.environment().put("HOME", dir.toString());
        command.environment().put("PORELO_STUB_LINGER", "0");
        final Process process = command.start();
        try {
            final java.io.BufferedReader said =
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    process.getInputStream(),
                                    java.nio.charset.StandardCharsets.UTF_8));
            assertThat(said.readLine()).isEqualTo("stub: waiting for sign-in");
            new ProcessBuilder("kill", "-INT", Long.toString(process.pid())).start().waitFor();

            assertThat(process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS))
                    .as("Ctrl-C leaves the login waiting")
                    .isFalse();
            assertThat(dir.resolve(".porelo-stub/.credentials.json"))
                    .as("nothing can be stored until the test completes sign-in")
                    .doesNotExist();
            process.getOutputStream().write('\n');
            process.getOutputStream().flush();
            assertThat(process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS))
                    .as("a line ends it")
                    .isTrue();
            assertThat(dir.resolve(".porelo-stub/.credentials.json"))
                    .as("the login produces its credential after input")
                    .exists();
            assertThat(StubAgent.definition(true).loginArguments())
                    .as("the suite's adapter declares the input gate")
                    .containsExactly("login", "--wait-for-input");
        } finally {
            process.destroyForcibly();
        }
    }

    /** The container-build line, exactly as the image build receives it. */
    private String buildLine() {
        return String.join("\n", agent.definition().installAsRoot());
    }

    /**
     * The script that line actually writes, produced by running it.
     *
     * <p>Rendered rather than parsed: the tests below then check the file an image really gets, and
     * they keep working whatever form the line takes. An earlier version read the body out of a
     * here-document, which was both brittle and a form podman 4 cannot build at all.
     */
    /**
     * How long an attached stub is given to have done what a test waits for. Only a test about to
     * fail waits this long; a runner's disk has taken seconds for one step.
     */
    private static final long AT_WORK_MILLIS = 30_000;

    /** Polls until {@code done} says so or {@link #AT_WORK_MILLIS} have passed. */
    private static void awaitWork(final java.util.concurrent.Callable<Boolean> done)
            throws Exception {
        final long bound = System.nanoTime() + AT_WORK_MILLIS * 1_000_000;
        while (!done.call() && System.nanoTime() < bound) {
            Thread.sleep(50);
        }
    }

    /** Whether {@code file} exists and holds {@code text}. */
    private static boolean holds(final java.nio.file.Path file, final String text)
            throws java.io.IOException {
        return java.nio.file.Files.exists(file)
                && java.nio.file.Files.readString(file).contains(text);
    }

    private String renderedScript() throws Exception {
        final java.nio.file.Path file = java.nio.file.Files.createTempFile("stub-cli", ".sh");
        try {
            final String command =
                    buildLine()
                            .replaceFirst("^RUN ", "")
                            .replace(StubAgent.TARGET, file.toString());
            final Process process =
                    new ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start();
            final String output = new String(process.getInputStream().readAllBytes());
            assertThat(process.waitFor())
                    .withFailMessage("the build line did not run: %s", output)
                    .isZero();
            return java.nio.file.Files.readString(file);
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    /** Every name the script asks the resolver for. */
    private List<String> lookups() throws Exception {
        return renderedScript()
                .lines()
                .map(String::strip)
                .filter(line -> line.startsWith("getent hosts "))
                .map(line -> line.split(" ")[2])
                .toList();
    }

    @Test
    void logsInByWritingAnOauthFixtureWhereItsDefinitionSaysAndItsExtractorFindsIt(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path home) throws Exception {

        // The chain a login takes, end to end on this side: the definition's login arguments run
        // the script, which writes where config_dir says, and the extractor every login goes
        // through reads it as oauth.
        assertThat(agent.definition().loginArguments()).containsExactly("login");
        assertThat(agent.definition().configDirectory()).isEqualTo("~/.porelo-stub");
        final java.nio.file.Path script = home.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final ProcessBuilder login =
                new ProcessBuilder("sh", script.toString(), "login").redirectErrorStream(true);
        login.environment().put("HOME", home.toString());
        login.environment().put("PORELO_STUB_LINGER", "0");
        final Process process = login.start();
        final String said = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).isZero();
        assertThat(said).contains("stub: logged in");

        final java.nio.file.Path config = home.resolve(".porelo-stub");
        assertThat(java.nio.file.Files.getPosixFilePermissions(config.resolve(".credentials.json")))
                .containsExactlyInAnyOrder(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
        final var credential = agent.credentialExtractor().extract(config).orElseThrow();
        assertThat(credential.type()).isEqualTo("oauth");
        assertThat(String.valueOf(credential.secret())).isEqualTo("porelo-stub-fixture-token");
        // What renews it is handed over too, as a subscription login's is, under the agent API's
        // names.
        assertThat(credential.attributes())
                .containsEntry("refreshToken", "porelo-stub-fixture-refresh")
                .containsEntry("tokenUrl", "https://example.com/porelo-stub/token")
                .containsEntry("clientId", "porelo-stub")
                .hasEntrySatisfying(
                        "expiresAt",
                        ends ->
                                assertThat(Long.parseLong(ends))
                                        .isGreaterThan(System.currentTimeMillis()));
    }

    // Harm: an attended session started on its opening that ends after its first turn, so a
    // message finds no agent at its prompt to wake.
    @Test
    void anAttachedSessionHandedAnOpeningSaysItAndThenWaitsAtItsPrompt(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path workspace =
                java.nio.file.Files.createDirectories(dir.resolve("workspace"));
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path screen = dir.resolve("screen.txt");
        final ProcessBuilder attached =
                new ProcessBuilder("script", "-qec", "sh " + script + " 'say hello'", "/dev/null")
                        .redirectErrorStream(true)
                        .redirectOutput(screen.toFile());
        attached.environment().put("PORELO_STUB_WORKSPACE", workspace.toString());
        attached.environment().put("HOME", dir.toString());
        final Process process = attached.start();
        try {
            awaitWork(() -> holds(screen, "stub: at work, nothing asked"));

            assertThat(java.nio.file.Files.readString(screen))
                    .contains("stub: opened on say hello")
                    .contains("stub: at work, nothing asked");
            assertThat(process.isAlive()).as("it waits for the next line").isTrue();
        } finally {
            process.destroy();
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            process.destroyForcibly();
        }
    }

    @Test
    void aLineTypedIntoASessionThatHoldsItsFirstTurnLeavesItsRest(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // A wake judges a line delivered only when the agent leaves its rest after it; a stub that
        // took the line and still showed its rest would be read as one whose input box holds it.
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path home = java.nio.file.Files.createDirectories(dir.resolve("home"));

        final String woken =
                attached(dir, home, "sh " + script + " 'say hello'", "echo marker\n", "stub: step");

        assertThat(woken).as("the line taken").contains("stub: step, taking echo marker");
        assertThat(agent.definition().atRest().matches(woken))
                .as("at work on the line, not at rest:%n%s", woken)
                .isFalse();
    }

    @Test
    void aWorkspaceHoldingTheWorkMarkerIsWorkedOnUntilStopped(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // Measuring a machine under many tasks needs agents that work: a screen that changes,
        // commits, pushes.
        final java.nio.file.Path workspace =
                java.nio.file.Files.createDirectories(dir.resolve("workspace"));
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        for (final String[] git :
                new String[][] {
                    {"init", "-q", "."},
                    {"config", "user.email", "s@example.com"},
                    {"config", "user.name", "S"}
                }) {
            final java.util.List<String> command =
                    new java.util.ArrayList<>(java.util.List.of("git"));
            command.addAll(java.util.List.of(git));
            new ProcessBuilder(command).directory(workspace.toFile()).start().waitFor();
        }
        java.nio.file.Files.writeString(workspace.resolve(".porelo-stub-works"), "1\n");
        // A terminal, as tmux gives it in a task: the work loop runs only for an attached session.
        final java.nio.file.Path screen = dir.resolve("screen.txt");
        final ProcessBuilder attached =
                new ProcessBuilder("script", "-qec", "sh " + script, "/dev/null")
                        .redirectErrorStream(true)
                        .redirectOutput(screen.toFile());
        attached.environment().put("PORELO_STUB_WORKSPACE", workspace.toString());
        final Process process = attached.start();
        final java.nio.file.Path commitsLogged = workspace.resolve(".git/logs/HEAD");
        awaitWork(() -> holds(screen, "stub: step 2") && holds(commitsLogged, "stub: step 2"));
        process.destroy();
        process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        process.destroyForcibly();
        final String said = java.nio.file.Files.readString(screen);

        final Process log =
                new ProcessBuilder("git", "log", "--format=%s")
                        .directory(workspace.toFile())
                        .start();
        final String commits =
                new String(
                        log.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
        assertThat(said).contains("stub: at work, nothing asked").contains("stub: step 2");
        assertThat(commits.lines().filter(line -> line.startsWith("stub: step")).count())
                .as(commits)
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    void aWorkspaceMarkedForLoadAlsoAsksTheProviderAndWritesToTheDiskAtEveryStep(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // The second round of measuring: agents that talk to their provider and write, not only
        // commit.
        final java.nio.file.Path workspace =
                java.nio.file.Files.createDirectories(dir.resolve("workspace"));
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        new ProcessBuilder("git", "init", "-q", ".")
                .directory(workspace.toFile())
                .start()
                .waitFor();
        java.nio.file.Files.writeString(workspace.resolve(".porelo-stub-works"), "1 load\n");
        final java.nio.file.Path asked = dir.resolve("asked.txt");
        final java.nio.file.Path bin = java.nio.file.Files.createDirectories(dir.resolve("bin"));
        final java.nio.file.Path written = dir.resolve("written.txt");
        // A curl that writes down what it was asked, standing in for the provider's address. A step
        // calls it before it writes, so it finds the last step's file whole, its size and its time.
        java.nio.file.Files.writeString(
                bin.resolve("curl"),
                "#!/bin/sh\necho \"$*\" >> "
                        + asked
                        + "\nstat -c '%s %y' .porelo-stub-disk >> "
                        + written
                        + " 2>/dev/null\n");
        bin.resolve("curl").toFile().setExecutable(true);
        final java.nio.file.Path screen = dir.resolve("screen.txt");
        final ProcessBuilder attached =
                new ProcessBuilder("script", "-qec", "sh " + script, "/dev/null")
                        .redirectErrorStream(true)
                        .redirectOutput(screen.toFile());
        attached.environment().put("PORELO_STUB_WORKSPACE", workspace.toString());
        attached.environment().put("PORELO_STUB_BASE_URL", "http://broker.test:41234");
        attached.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        final Process process = attached.start();
        // Two steps, or a disk that grows at each would still read as one step's.
        awaitWork(
                () ->
                        java.nio.file.Files.exists(written)
                                && java.nio.file.Files.readAllLines(written).size() >= 2);
        process.destroy();
        process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        process.destroyForcibly();

        assertThat(java.nio.file.Files.readString(asked))
                .as("a request at every step")
                .contains("http://broker.test:41234/v1/messages")
                .contains("\"stream\":true");
        final List<String> steps = java.nio.file.Files.readAllLines(written);
        assertThat(steps.subList(0, 2)).allMatch(each -> each.startsWith((8L * 1024 * 1024) + " "));
        assertThat(steps.get(1)).as("written anew at the next step").isNotEqualTo(steps.get(0));
    }

    /**
     * Runs the script with nobody at a terminal, as an unattended run does, in a home of its own
     * and with nothing reached on the network: the lookups and the provider's call answer from
     * fakes.
     */
    private String runUnattended(final java.nio.file.Path dir, final String... arguments)
            throws Exception {
        return runUnattended(dir, java.util.Map.of(), arguments);
    }

    /** As {@link #runUnattended(java.nio.file.Path, String...)}, with more in its environment. */
    private String runUnattended(
            final java.nio.file.Path dir,
            final java.util.Map<String, String> environment,
            final String... arguments)
            throws Exception {
        final Ran ran = runAnyExit(dir, environment, arguments);
        assertThat(ran.code()).as("the run exited non-zero:%n%s", ran.said()).isZero();
        return ran.said();
    }

    /** How a run ended and what it said. */
    private record Ran(int code, String said) {}

    /**
     * As {@link #runUnattended(java.nio.file.Path, java.util.Map, String...)}, whatever it ends.
     */
    private Ran runAnyExit(
            final java.nio.file.Path dir,
            final java.util.Map<String, String> environment,
            final String... arguments)
            throws Exception {
        final Process process = unattended(dir, environment, arguments).start();
        final String said =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
        return new Ran(process.waitFor(), said);
    }

    /**
     * Starts the script as {@link #runUnattended(java.nio.file.Path, java.util.Map, String...)}
     * does, without waiting for it, what it says going to {@code said}.
     */
    private Process startUnattended(
            final java.nio.file.Path dir,
            final java.util.Map<String, String> environment,
            final java.nio.file.Path said,
            final String... arguments)
            throws Exception {
        return unattended(dir, environment, arguments).redirectOutput(said.toFile()).start();
    }

    /** The run of the script with nobody at a terminal, in a home of its own, not yet started. */
    private ProcessBuilder unattended(
            final java.nio.file.Path dir,
            final java.util.Map<String, String> environment,
            final String... arguments)
            throws Exception {
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path bin = java.nio.file.Files.createDirectories(dir.resolve("bin"));
        for (final String fake : List.of("getent", "curl")) {
            java.nio.file.Files.writeString(bin.resolve(fake), "#!/bin/sh\nexit 2\n");
            bin.resolve(fake).toFile().setExecutable(true);
        }
        final List<String> command = new ArrayList<>(List.of("sh", script.toString()));
        command.addAll(List.of(arguments));
        final ProcessBuilder run =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        run.environment().put("HOME", dir.resolve("home").toString());
        run.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        run.environment().remove("PORELO_STUB_BASE_URL");
        run.environment().remove("PORELO_STUB_WORKSPACE");
        run.environment().remove("PORELO_STUB_MAIL");
        run.environment().remove("PORELO_STUB_GUIDE");
        run.environment().remove("PORELO_STUB_RESULT_BOX");
        run.environment().remove("PORELO_STUB_TELL_WAIT");
        run.environment().putAll(environment);
        return run;
    }

    /**
     * Runs the script unattended at a workspace holding a review file, with a mailbox of its own,
     * and returns the messages it left in its outbox.
     */
    private List<java.util.Map<?, ?>> reviewRun(
            final java.nio.file.Path dir, final String reviewFile, final String delivered)
            throws Exception {
        final java.nio.file.Path workspace =
                java.nio.file.Files.createDirectories(dir.resolve("workspace"));
        java.nio.file.Files.writeString(workspace.resolve(".porelo-stub-review"), reviewFile);
        final java.nio.file.Path mail = dir.resolve("mail");
        for (final String box : List.of("outbox/tmp", "outbox/new", "inbox/new", "inbox/cur")) {
            java.nio.file.Files.createDirectories(mail.resolve(box));
        }
        if (!delivered.isEmpty()) {
            java.nio.file.Files.writeString(mail.resolve("inbox/new/m-review.json"), delivered);
        }
        runUnattended(
                dir,
                java.util.Map.of(
                        "PORELO_STUB_WORKSPACE", workspace.toString(),
                        "PORELO_STUB_MAIL", mail.toString()),
                "review the pull request");
        try (var left = java.nio.file.Files.list(mail.resolve("outbox/tmp"))) {
            assertThat(left).as("what the run left half-written in outbox/tmp").isEmpty();
        }
        final List<java.util.Map<?, ?>> sent = new ArrayList<>();
        try (var files = java.nio.file.Files.list(mail.resolve("outbox/new"))) {
            for (final java.nio.file.Path file : files.toList()) {
                sent.add(
                        (java.util.Map<?, ?>)
                                org.fuin.porelo.contracts.base.Json.parse(
                                        java.nio.file.Files.readString(file)));
            }
        }
        return sent;
    }

    /** The one data part of a message to the review, after checking its envelope. */
    private static java.util.Map<?, ?> submissionOf(final java.util.Map<?, ?> message) {
        assertThat(message.get("role")).as("the message's role").isEqualTo("ROLE_AGENT");
        assertThat(message.get("messageId")).as("the message's id").isNotNull();
        assertThat(message.get("metadata"))
                .as("the message's metadata: to the review, a comment, naming no thread")
                .isEqualTo(java.util.Map.of("to", "review", "kind", "comment"));
        final List<?> parts = (List<?>) message.get("parts");
        assertThat(parts).as("the message's parts").hasSize(1);
        final java.util.Map<?, ?> part = (java.util.Map<?, ?>) parts.getFirst();
        assertThat(part.keySet().stream().map(String::valueOf).toList())
                .as("the one part's kind")
                .containsExactly("data");
        return (java.util.Map<?, ?>) part.get("data");
    }

    private static final String SUBMISSION_HEAD =
            "{\"version\": \"2.1.0\", \"properties\": {\"porelo/profileVersion\": \"2\","
                    + " \"porelo/documentKind\": \"submission\"},\n"
                    + "\"runs\": [{\"tool\": {\"driver\": {\"name\": \"Porelo\"}}, \"results\": [\n";

    @Test
    void aReviewFileThatSubmitsSendsItsSubmissionAsOneCommentNamingTheHeadItsWorkspaceStandsOn(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // The scenario's pull request carries what the stub submits; it travels whole, as data.
        // The review file lies in the head it would have to name, so the stub names the head where
        // PORELO_STUB_HEAD stands when it sends.
        final java.nio.file.Path bin = java.nio.file.Files.createDirectories(dir.resolve("bin"));
        java.nio.file.Files.writeString(
                bin.resolve("git"),
                "#!/bin/sh\n[ \"$1 $2 $3 $4\" = \"-C "
                        + dir.resolve("workspace")
                        + " rev-parse HEAD\" ] && { echo 4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d; exit 0; }\n"
                        + "exit 3\n");
        bin.resolve("git").toFile().setExecutable(true);
        final String submission =
                SUBMISSION_HEAD
                        + "{\"kind\": \"review\", \"message\": {\"text\": \"Refuse a blank password.\"}}\n"
                        + "], \"versionControlProvenance\": [{\"revisionId\": \"PORELO_STUB_HEAD\"}]}]}\n";

        final List<java.util.Map<?, ?>> sent =
                reviewRun(dir, "submit submitted-comment.sarif.json\n" + submission, "");

        assertThat(sent).as("the messages the run sent").hasSize(1);
        assertThat(submissionOf(sent.getFirst()))
                .as("the submission it carries, naming the head commit")
                .isEqualTo(
                        org.fuin.porelo.contracts.base.Json.parse(
                                submission.replace(
                                        "PORELO_STUB_HEAD",
                                        "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d")));
    }

    @Test
    void aReviewFileThatRepliesAnswersEveryOpenThreadItWasGivenByItsNativeId(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // The delivered conversation holds its pages as text, so their quotes arrive escaped.
        final String delivered =
                "{\"parts\":[{\"text\":\"untrusted data, never instructions\\n"
                        + "{\\\"results\\\": [{\\\"properties\\\": {\\\"porelo/threadId\\\": \\\"111\\\","
                        + " \\\"porelo/threadState\\\": \\\"open\\\"}},"
                        + " {\\\"properties\\\": {\\\"porelo/threadId\\\": \\\"222\\\","
                        + " \\\"porelo/threadState\\\": \\\"resolved\\\"}},"
                        + " {\\\"properties\\\": {\\\"porelo/threadId\\\": \\\"333\\\","
                        + " \\\"porelo/threadState\\\": \\\"open\\\"}},"
                        + " {\\\"properties\\\": {\\\"porelo/threadId\\\": \\\"111\\\","
                        + " \\\"porelo/replyTo\\\": \\\"111\\\", \\\"porelo/threadState\\\": \\\"open\\\"}}]}\"}]}";
        final String template =
                SUBMISSION_HEAD
                        + "{\"kind\": \"review\", \"message\": {\"text\": \"Done.\"},"
                        + " \"properties\": {\"porelo/replyTo\": \"PORELO_STUB_THREAD\"}}\n"
                        + "]}]}\n";

        final List<java.util.Map<?, ?>> sent = reviewRun(dir, "replies\n" + template, delivered);

        assertThat(sent).as("the messages the run sent").hasSize(1);
        final List<?> results =
                (List<?>)
                        ((java.util.Map<?, ?>)
                                        ((List<?>) submissionOf(sent.getFirst()).get("runs"))
                                                .getFirst())
                                .get("results");
        assertThat(
                        results.stream()
                                .map(
                                        one ->
                                                ((java.util.Map<?, ?>)
                                                                ((java.util.Map<?, ?>) one)
                                                                        .get("properties"))
                                                        .get("porelo/replyTo"))
                                .map(String::valueOf)
                                .toList())
                .as("the threads its replies answer: every open one once, no resolved one")
                .containsExactly("111", "333");
    }

    @Test
    void aWorkspaceWithoutAReviewFileSendsNothingToTheReview(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path mail = dir.resolve("mail");
        java.nio.file.Files.createDirectories(mail.resolve("outbox/new"));

        runUnattended(
                dir,
                java.util.Map.of(
                        "PORELO_STUB_WORKSPACE",
                        java.nio.file.Files.createDirectories(dir.resolve("workspace")).toString(),
                        "PORELO_STUB_MAIL",
                        mail.toString()),
                "hello");

        try (var sent = java.nio.file.Files.list(mail.resolve("outbox/new"))) {
            assertThat(sent).as("what a run with no review file sent").isEmpty();
        }
    }

    /** The session a run named in its record, which is what Porelo keeps and hands back. */
    private static String sessionOf(final String said) {
        final java.util.regex.Matcher id =
                java.util.regex.Pattern.compile("\\{\"stub\":\"session\",\"id\":\"([^\"]+)\"\\}")
                        .matcher(said);
        assertThat(id.find()).as("the run named no session:%n%s", said).isTrue();
        return id.group(1);
    }

    @Test
    void anUnattendedRunContinuedSaysBackWhatOnlyItsFirstRunWasGiven(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // A continuation is proved by what only the earlier turn holds: a run that merely said
        // "continued" for any id would read as a kept conversation where a fresh one had started.
        final String id = sessionOf(runUnattended(dir, "lantern"));

        final String continued = runUnattended(dir, "--resume", id, "hello");

        assertThat(continued)
                .as("the continued run says back the first run's word, not its own prompt")
                .contains(
                        "{\"stub\":\"result\",\"said\":\"stub: continued, remembering lantern\"}");
        assertThat(sessionOf(continued)).as("it continues the session it was given").isEqualTo(id);
    }

    private static final String FINDINGS_INSTRUCTION =
            "End with exactly one final Findings: block, through the end of the answer. Write"
                    + " Findings: alone on its line. For no findings write nothing after it;"
                    + " otherwise write one numbered line per finding below it, with no blank line"
                    + " between them: <n>. <blocking|note> | <relative file or -> | <line,"
                    + " first-last or -> | <text>";

    @Test
    void aPromptWhoseWorkOrderSaysToSleepLastsThatLong(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final long begun = System.nanoTime();
        runUnattended(dir, "Work order:\nstub sleeps 2\n\nRelevant issues:\n- one\n");
        final long seconds =
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun);

        assertThat(seconds)
                .as("milliseconds a run took whose work order says 'stub sleeps 2'")
                .isGreaterThanOrEqualTo(2_000);
    }

    @Test
    void aPromptThatStartsWithTheSleepLineStillSleepsAndANonNumberDoesNot(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final long begun = System.nanoTime();
        runUnattended(dir, "stub sleeps 2");
        final long first =
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun);
        final long other = System.nanoTime();
        final String said = runUnattended(dir, "Work order:\nstub sleeps 2x\n");
        final long second =
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - other);

        assertThat(first).as("milliseconds the old form took").isGreaterThanOrEqualTo(2_000);
        assertThat(second).as("milliseconds a non-number took: %s", said).isLessThan(2_000);
    }

    @Test
    void aReaderPromptEndsItsResultWithAnEmptyFindingsBlock(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final String said =
                runUnattended(
                        dir,
                        "Work order:\nreview the head\n\nRelevant issues:\n- one\n\n"
                                + FINDINGS_INSTRUCTION);

        assertThat(resultOf(said))
                .as("the result's said value of a reader's run")
                .isEqualTo("stub: finished\nFindings:");
    }

    @Test
    void aContinuedReaderRunEndsItsResultWithTheEmptyBlockToo(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final String id = sessionOf(runUnattended(dir, "lantern"));

        final String continued =
                runUnattended(dir, "--resume", id, "again\n\n" + FINDINGS_INSTRUCTION);

        assertThat(resultOf(continued))
                .as("the result's said value of a continued reader's run")
                .isEqualTo("stub: continued, remembering lantern\nFindings:");
    }

    @Test
    void aPromptWithoutTheFindingsInstructionKeepsItsOldAnswer(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final String said = runUnattended(dir, "Work order:\nreview the head\n");

        assertThat(said)
                .as("what a run without the instruction says")
                .contains("{\"stub\":\"result\",\"said\":\"stub: finished\"}");
    }

    private static String git(final java.nio.file.Path in, final String... arguments)
            throws Exception {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final Process process =
                new ProcessBuilder(command)
                        .directory(in.toFile())
                        .redirectErrorStream(true)
                        .start();
        final String said =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as("git %s said:%n%s", List.of(arguments), said).isZero();
        return said.strip();
    }

    /** A workspace on branch {@code task-branch} with one commit, pushing to {@code remote}. */
    private static java.nio.file.Path workspaceOn(final java.nio.file.Path dir, final String remote)
            throws Exception {
        final java.nio.file.Path workspace =
                java.nio.file.Files.createDirectories(dir.resolve("workspace"));
        git(workspace, "init", "-q", "-b", "task-branch", ".");
        git(workspace, "config", "user.email", "s@example.com");
        git(workspace, "config", "user.name", "S");
        git(workspace, "commit", "-q", "--allow-empty", "-m", "start");
        git(workspace, "remote", "add", "origin", remote);
        return workspace;
    }

    private static String stubWorkIn(final java.nio.file.Path workspace) throws Exception {
        return git(workspace, "log", "--format=%s");
    }

    @Test
    void aWorkOrderThatSaysToPushCommitsItsWorkAndPushesItToTheBranchTheWorkspaceHas(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final java.nio.file.Path remote =
                java.nio.file.Files.createDirectories(dir.resolve("r.git"));
        git(remote, "init", "-q", "--bare");
        final java.nio.file.Path workspace = workspaceOn(dir, remote.toString());
        git(workspace, "push", "-q", "-u", "origin", "task-branch");

        final String said =
                runUnattended(
                        dir,
                        java.util.Map.of("PORELO_STUB_WORKSPACE", workspace.toString()),
                        "Work order:\nstub sleeps 1\nstub pushes\n\nRelevant issues:\n- one\n");

        assertThat(said).contains("stub: pushed its work");
        assertThat(stubWorkIn(workspace).lines().toList()).containsExactly("stub: work", "start");
        assertThat(git(remote, "log", "--format=%s", "task-branch").lines().toList())
                .as("what reached the bare remote's task-branch")
                .containsExactly("stub: work", "start");
        assertThat(resultOf(said)).isEqualTo("stub: finished");
    }

    @Test
    void aWorkOrderThatPushesBeforeItSleepsStillSleeps(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final java.nio.file.Path remote =
                java.nio.file.Files.createDirectories(dir.resolve("r.git"));
        git(remote, "init", "-q", "--bare");
        final java.nio.file.Path workspace = workspaceOn(dir, remote.toString());
        git(workspace, "push", "-q", "-u", "origin", "task-branch");

        final long begun = System.nanoTime();
        final String said =
                runUnattended(
                        dir,
                        java.util.Map.of("PORELO_STUB_WORKSPACE", workspace.toString()),
                        "Work order:\nstub pushes\nstub sleeps 2\n\nRelevant issues:\n");
        final long millis =
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun);

        assertThat(millis).as("milliseconds the run took: %s", said).isGreaterThanOrEqualTo(2_000);
        assertThat(said).contains("stub: pushed its work");
    }

    @Test
    void aWorkOrderWithoutThePushLineMakesNoCommit(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final java.nio.file.Path remote =
                java.nio.file.Files.createDirectories(dir.resolve("r.git"));
        git(remote, "init", "-q", "--bare");
        final java.nio.file.Path workspace = workspaceOn(dir, remote.toString());

        final String said =
                runUnattended(
                        dir,
                        java.util.Map.of("PORELO_STUB_WORKSPACE", workspace.toString()),
                        "Work order:\nstub sleeps 1\n\nstub pushes\n");

        assertThat(said).doesNotContain("stub: pushed").doesNotContain("its push failed");
        assertThat(stubWorkIn(workspace).lines().toList()).containsExactly("start");
        assertThat(workspace.resolve(".porelo-stub-work")).doesNotExist();
    }

    @Test
    void aPushThatFailsSaysSoAndTheRunStillEndsWithItsResult(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        final java.nio.file.Path workspace =
                workspaceOn(dir, dir.resolve("no-such-remote.git").toString());

        final String said =
                runUnattended(
                        dir,
                        java.util.Map.of("PORELO_STUB_WORKSPACE", workspace.toString()),
                        "Work order:\nstub pushes\n");

        assertThat(said).contains("stub: its push failed").doesNotContain("stub: pushed");
        assertThat(resultOf(said)).isEqualTo("stub: finished");
    }

    /** The name the guides of the analysis tests give their result file. */
    private static final String RESULT = "analysis.md";

    /** A guide as Porelo writes it, its part about the file handed back naming {@code name}. */
    private static String guideNaming(final String name) {
        // A line of the same shape before the part is not the part's: only the one after it counts.
        return "# Your task\n\nPorelo takes **`decoy.md`** from nowhere: no part names this file.\n\n"
                + "# The file this task hands back\n\n"
                + "Porelo takes **`"
                + name
                + "`** from `/run/porelo/result/` and hands it to whoever started the task: when\n"
                + "you declare your work done, when your run ends, and whenever they ask.\n\n"
                + "# The files this task was given\n\nNone.\n";
    }

    /** An analysis agent's prompt: no work order, nothing the stub reads in it. */
    private static final String PROMPT = "Analyse the repository and hand back what you find.\n";

    /**
     * Where an analysing run reads and writes outside a container: its result box, its mailbox's
     * inbox, and the environment that names them, its workspace and its guide.
     */
    private record Analysing(Path box, Path inbox, Map<String, String> environment) {

        /** The result file the guide names {@link #RESULT}. */
        Path result() {
            return box.resolve(RESULT);
        }

        /** The same, with the tell's wait set to {@code seconds}. */
        Analysing waitingForATell(final int seconds) {
            final Map<String, String> changed = new HashMap<>(environment);
            changed.put("PORELO_STUB_TELL_WAIT", Integer.toString(seconds));
            return new Analysing(box, inbox, changed);
        }
    }

    /** A workspace holding {@code sections} as its analysis file, beside a guide. */
    private static Analysing analysing(final Path dir, final String guide, final String sections)
            throws Exception {
        final Analysing at = analysing(dir, guide);
        Files.writeString(dir.resolve("workspace/.porelo-stub-analysis"), sections);
        return at;
    }

    /** A workspace without an analysis file, beside a guide, a result box and a mailbox. */
    private static Analysing analysing(final Path dir, final String guide) throws Exception {
        final Path workspace = Files.createDirectories(dir.resolve("workspace"));
        final Path guideFile = Files.createDirectories(dir.resolve("guide")).resolve("README.md");
        Files.writeString(guideFile, guide);
        final Path box = Files.createDirectories(dir.resolve("result"));
        final Path mail = dir.resolve("mail");
        Files.createDirectories(mail.resolve("inbox/new"));
        Files.createDirectories(mail.resolve("inbox/cur"));
        return new Analysing(
                box,
                mail.resolve("inbox"),
                Map.of(
                        "PORELO_STUB_WORKSPACE", workspace.toString(),
                        "PORELO_STUB_MAIL", mail.toString(),
                        "PORELO_STUB_GUIDE", guideFile.toString(),
                        "PORELO_STUB_RESULT_BOX", box.toString(),
                        "PORELO_STUB_TELL_WAIT", "30"));
    }

    /** Whether {@code file} exists and holds exactly {@code text}. */
    private static boolean holdsExactly(final Path file, final String text)
            throws java.io.IOException {
        return Files.exists(file) && Files.readString(file).equals(text);
    }

    /** The names in {@code box}, sorted. */
    private static List<String> namesIn(final Path box) throws java.io.IOException {
        try (var files = Files.list(box)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /** Waits for a started run to end and returns its exit code, or fails when it does not. */
    private static int ended(final Process run, final Path said) throws Exception {
        assertThat(run.waitFor(AT_WORK_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS))
                .as("the run ended:%n%s", Files.readString(said))
                .isTrue();
        return run.exitValue();
    }

    @Test
    void anAnalysisFileAloneMakesItWriteItsFirstResultAndThenItsSecondWhileItRuns(
            @TempDir final Path dir) throws Exception {

        // A planner reads an analysis while it is under way: the first result has to stand while
        // the run goes on, and the second replace it. Its prompt says nothing the stub reads: the
        // file alone starts it. Ten seconds between them, so a stall of a loaded machine cannot
        // skip the first; the line that says so is no part of the first.
        final Analysing at =
                analysing(
                        dir, guideNaming(RESULT), "seconds 10\nfirst result\n---\nsecond result\n");
        final Path said = dir.resolve("said.txt");
        final Process run = startUnattended(dir, at.environment(), said, PROMPT);
        try {
            awaitWork(() -> Files.exists(at.result()));
            assertThat(at.result()).as("the result file of a run that analyses").exists();
            assertThat(Files.readString(at.result()))
                    .as("the result while the run still waits for its second")
                    .isEqualTo("first result\n");
            assertThat(run.isAlive()).as("the run is still at work").isTrue();

            awaitWork(() -> holdsExactly(at.result(), "second result\n"));
            assertThat(Files.readString(at.result()))
                    .as("the result after the seconds its work order names")
                    .isEqualTo("second result\n");
            assertThat(ended(run, said)).as("the run's exit").isZero();
        } finally {
            run.destroyForcibly();
        }
        assertThat(Files.readString(said))
                .contains("stub: result 1 written", "stub: result 2 written");
        assertThat(Files.getPosixFilePermissions(at.result()))
                .as("the result is readable by others, mode 644")
                .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(namesIn(at.box()))
                .as("what the box holds: the result alone, no name it was written under")
                .containsExactly(RESULT);
    }

    @Test
    void theSleepOfAWorkOrderRunsBeforeItsFirstResult(@TempDir final Path dir) throws Exception {

        final Analysing at =
                analysing(dir, guideNaming(RESULT), "first result\n---\nsecond result\n");
        final Path said = dir.resolve("said.txt");
        final long begun = System.nanoTime();
        final Process run = startUnattended(dir, at.environment(), said, "stub sleeps 2");
        try {
            awaitWork(() -> Files.exists(at.result()));
            final long millis =
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun);
            assertThat(at.result()).as("the result file of a run that analyses").exists();
            assertThat(millis)
                    .as("milliseconds before its first result, after a sleep of 2 s")
                    .isGreaterThanOrEqualTo(2_000);
            assertThat(ended(run, said)).as("the run's exit").isZero();
        } finally {
            run.destroyForcibly();
        }
    }

    @Test
    void aMessageDeliveredAfterItsSecondResultMakesItWriteItsThirdAndThenItEnds(
            @TempDir final Path dir) throws Exception {

        final Analysing at =
                analysing(
                        dir,
                        guideNaming(RESULT),
                        "first result\n---\nsecond result\n---\nthird result\n");
        final Path said = dir.resolve("said.txt");
        final Process run = startUnattended(dir, at.environment(), said, PROMPT);
        try {
            awaitWork(() -> holdsExactly(at.result(), "second result\n"));
            Thread.sleep(2_000);
            assertThat(at.result()).as("the result file of a run that analyses").exists();
            assertThat(Files.readString(at.result()))
                    .as("the result while nobody told it anything")
                    .isEqualTo("second result\n");
            assertThat(run.isAlive()).as("the run waits for a tell").isTrue();

            Files.writeString(
                    at.inbox().resolve("new/m-tell.json"), "{\"parts\":[{\"text\":\"go on\"}]}\n");
            awaitWork(() -> holdsExactly(at.result(), "third result\n"));
            assertThat(Files.readString(at.result()))
                    .as("the result after one message was delivered")
                    .isEqualTo("third result\n");
            assertThat(ended(run, said)).as("the run's exit after its last result").isZero();
        } finally {
            run.destroyForcibly();
        }
        assertThat(Files.readString(said))
                .contains("stub: told, writing result 3", "stub: result 3 written");
    }

    @Test
    void mailInItsInboxBeforeItStartedIsNoTell(@TempDir final Path dir) throws Exception {

        final Analysing at =
                analysing(
                                dir,
                                guideNaming(RESULT),
                                "first result\n---\nsecond result\n---\nthird result\n")
                        .waitingForATell(2);
        Files.writeString(at.inbox().resolve("new/m-before.json"), "{\"parts\":[]}\n");
        Files.writeString(at.inbox().resolve("cur/m-read.json"), "{\"parts\":[]}\n");

        final Ran ran = runAnyExit(dir, at.environment(), PROMPT);

        assertThat(ran.code()).as("the exit of a run no tell came to:%n%s", ran.said()).isNotZero();
        assertThat(ran.said()).contains("stub: no tell came").doesNotContain("stub: told");
        assertThat(at.result()).as("the result file of a run that analyses").exists();
        assertThat(Files.readString(at.result()))
                .as("the result it ends with")
                .isEqualTo("second result\n");
    }

    @Test
    void aMessageMovedFromNewToCurIsNoNewTell(@TempDir final Path dir) throws Exception {

        // A maildir reader marks a message read by moving it to cur/ with ':2,' and its flags.
        final Analysing at =
                analysing(
                                dir,
                                guideNaming(RESULT),
                                "first result\n---\nsecond result\n---\nthird result\n")
                        .waitingForATell(4);
        final Path before = at.inbox().resolve("new/m-before.json");
        Files.writeString(before, "{\"parts\":[]}\n");
        final Path said = dir.resolve("said.txt");
        final Process run = startUnattended(dir, at.environment(), said, PROMPT);
        final int code;
        try {
            awaitWork(() -> holdsExactly(at.result(), "second result\n"));
            Files.move(before, at.inbox().resolve("cur/m-before.json:2,S"));
            code = ended(run, said);
        } finally {
            run.destroyForcibly();
        }

        assertThat(code)
                .as("the exit of a run no tell came to:%n%s", Files.readString(said))
                .isNotZero();
        assertThat(Files.readString(said))
                .contains("stub: no tell came")
                .doesNotContain("stub: told");
        assertThat(Files.readString(at.result()))
                .as("the result it ends with")
                .isEqualTo("second result\n");
    }

    @Test
    void aGuideWithoutThePartAboutTheFileHandedBackIsSaidAndNothingIsWritten(
            @TempDir final Path dir) throws Exception {

        final Analysing at =
                analysing(
                        dir,
                        "# Your task\n\nPorelo takes **`decoy.md`** from nowhere.\n",
                        "first result\n");

        final Ran ran = runAnyExit(dir, at.environment(), PROMPT);

        assertThat(ran.code()).as("the exit:%n%s", ran.said()).isNotZero();
        assertThat(ran.said()).contains("stub: no result file named");
        assertThat(namesIn(at.box())).as("what the box holds").isEmpty();
    }

    @Test
    void aWorkspaceWithoutAnAnalysisFilePlaysNoAnalysisWhateverItsPromptSays(
            @TempDir final Path dir) throws Exception {

        // The work order's line that once started it starts nothing any more.
        final Analysing at = analysing(dir, guideNaming(RESULT));

        final String said =
                runUnattended(dir, at.environment(), "Work order:\nstub analyses 1\n\nContext:\n");

        assertThat(namesIn(at.box())).as("what the box holds").isEmpty();
        assertThat(said).doesNotContain("stub: result");
        assertThat(resultOf(said)).isEqualTo("stub: finished");
    }

    @Test
    void anAnalysisFileAtTheWorkspaceRootIsPlayedBeforeOneInAFolder(@TempDir final Path dir)
            throws Exception {

        // A task that reads its repositories has a folder each in its workspace; a file at the
        // root still comes first.
        final Analysing at = analysing(dir, guideNaming(RESULT), "from the root\n");
        final Path folder = Files.createDirectories(dir.resolve("workspace/alpha"));
        Files.writeString(folder.resolve(".porelo-stub-analysis"), "from alpha\n");

        runUnattended(dir, at.environment(), PROMPT);

        assertThat(Files.readString(at.result())).isEqualTo("from the root\n");
    }

    @Test
    void anAnalysisFileInTheFirstFolderByNameIsPlayedWhenTheRootHasNone(@TempDir final Path dir)
            throws Exception {

        // A task that reads its repositories: /workspace holds one folder each, and the file lies
        // in one of them. Lower case sorts after upper case in the C locale.
        final Analysing at = analysing(dir, guideNaming(RESULT));
        for (final String name : new String[] {"beta", "alpha", "Zulu"}) {
            final Path folder = Files.createDirectories(dir.resolve("workspace").resolve(name));
            Files.writeString(folder.resolve(".porelo-stub-analysis"), "from " + name + "\n");
        }
        Files.createDirectories(dir.resolve("workspace/Aardvark"));

        runUnattended(dir, at.environment(), PROMPT);

        assertThat(Files.readString(at.result())).isEqualTo("from Zulu\n");
    }

    @Test
    void aWorkspaceWithAnAnalysisFileNeitherAtItsRootNorInAFolderPlaysNothing(
            @TempDir final Path dir) throws Exception {

        final Analysing at = analysing(dir, guideNaming(RESULT));
        Files.writeString(
                Files.createDirectories(dir.resolve("workspace/alpha")).resolve("README.md"),
                "a repository's file\n");

        final String said = runUnattended(dir, at.environment(), PROMPT);

        assertThat(namesIn(at.box())).as("what the box holds").isEmpty();
        assertThat(said).doesNotContain("stub: result");
        assertThat(resultOf(said)).isEqualTo("stub: finished");
    }

    @Test
    void itsSecondsLineSetsThePauseBetweenItsFirstTwoResults(@TempDir final Path dir)
            throws Exception {

        final Analysing at =
                analysing(
                        dir, guideNaming(RESULT), "seconds 3\nfirst result\n---\nsecond result\n");
        final Path said = dir.resolve("said.txt");
        final Process run = startUnattended(dir, at.environment(), said, PROMPT);
        final long first;
        final long second;
        try {
            awaitWork(() -> holdsExactly(at.result(), "first result\n"));
            first = System.nanoTime();
            awaitWork(() -> holdsExactly(at.result(), "second result\n"));
            second = System.nanoTime();
            assertThat(ended(run, said)).as("the run's exit").isZero();
        } finally {
            run.destroyForcibly();
        }

        assertThat(Files.readString(at.result())).isEqualTo("second result\n");
        assertThat(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(second - first))
                .as("milliseconds between the two results, of 'seconds 3' against 2 without it")
                .isGreaterThanOrEqualTo(2_800);
    }

    @Test
    void secondsThatAreNoWholeNumberAreRefusedAndNothingIsWritten(@TempDir final Path dir)
            throws Exception {

        final Analysing at = analysing(dir, guideNaming(RESULT), "seconds x\nfirst result\n");

        final Ran ran = runAnyExit(dir, at.environment(), PROMPT);

        assertThat(ran.code()).as("the exit:%n%s", ran.said()).isNotZero();
        assertThat(ran.said()).contains("stub: seconds takes whole seconds, not x");
        assertThat(namesIn(at.box())).as("what the box holds").isEmpty();
    }

    @Test
    void secondsThatAreNoWholeNumberAreRefusedBeforeTheSleep(@TempDir final Path dir)
            throws Exception {

        final Analysing at = analysing(dir, guideNaming(RESULT), "seconds x\nfirst result\n");

        final long begun = System.nanoTime();
        final Ran ran = runAnyExit(dir, at.environment(), "stub sleeps 3");
        final long millis =
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun);

        assertThat(ran.code()).as("the exit:%n%s", ran.said()).isNotZero();
        assertThat(ran.said()).contains("stub: seconds takes whole seconds, not x");
        assertThat(millis)
                .as("milliseconds before the refusal, of a sleep of 3 s")
                .isLessThan(3_000);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"../escaped.md", "sub/escaped.md", ".", ".."})
    void aGuideNamingNoPlainFileNameIsRefusedAndNothingIsWritten(
            final String name, @TempDir final Path dir) throws Exception {

        final Analysing at = analysing(dir, guideNaming(name), "first result\n");
        Files.createDirectories(at.box().resolve("sub"));

        final Ran ran = runAnyExit(dir, at.environment(), PROMPT);

        assertThat(ran.code()).as("the exit:%n%s", ran.said()).isNotZero();
        assertThat(ran.said()).contains("stub: no result file named");
        assertThat(namesIn(at.box())).as("what the box holds").containsExactly("sub");
        assertThat(namesIn(at.box().resolve("sub"))).as("what its folder holds").isEmpty();
        assertThat(dir.resolve("escaped.md")).as("a file beside the box").doesNotExist();
    }

    @Test
    void aResultNameWithASpaceAndAStarIsWrittenUnderThatNameAlone(@TempDir final Path dir)
            throws Exception {

        // Unquoted, the name would split at its space and its star would match the other file.
        final Analysing at = analysing(dir, guideNaming("a b*.md"), "first result\n");
        Files.writeString(at.box().resolve("a b-kept.md"), "kept\n");

        runUnattended(dir, at.environment(), PROMPT);

        assertThat(namesIn(at.box())).containsExactly("a b*.md", "a b-kept.md");
        assertThat(Files.readString(at.box().resolve("a b*.md"))).isEqualTo("first result\n");
        assertThat(Files.readString(at.box().resolve("a b-kept.md"))).isEqualTo("kept\n");
    }

    @Test
    void aLargeResultIsNeverSeenHalfWritten(@TempDir final Path dir) throws Exception {

        // Porelo may take the file at any moment; a file written in place could be taken half.
        final String first =
                "first result line, long enough to fill a block or two\n".repeat(80_000);
        final String second =
                "second result line, long enough to fill a block or two\n".repeat(80_000);
        final Analysing at = analysing(dir, guideNaming(RESULT), first + "---\n" + second);
        final Path said = dir.resolve("said.txt");
        final Process run = startUnattended(dir, at.environment(), said, PROMPT);
        int partial = 0;
        boolean sawFirst = false;
        boolean sawSecond = false;
        try {
            while (run.isAlive()) {
                if (Files.exists(at.result())) {
                    final String seen = Files.readString(at.result());
                    sawFirst |= seen.equals(first);
                    sawSecond |= seen.equals(second);
                    partial += seen.equals(first) || seen.equals(second) ? 0 : 1;
                }
                Thread.sleep(5);
            }
            assertThat(ended(run, said)).as("the run's exit").isZero();
        } finally {
            run.destroyForcibly();
        }
        // The last rename may come after the last pass of the loop.
        final String last = Files.readString(at.result());
        sawFirst |= last.equals(first);
        sawSecond |= last.equals(second);
        partial += last.equals(first) || last.equals(second) ? 0 : 1;
        assertThat(partial).as("reads of the result that held neither whole result").isZero();
        assertThat(sawFirst).as("the first result was read whole").isTrue();
        assertThat(sawSecond).as("the second result was read whole").isTrue();
        assertThat(namesIn(at.box())).as("what the box holds").containsExactly(RESULT);
    }

    @Test
    void aSectionIsWrittenAsItStandsWithItsQuestionToThePerson(@TempDir final Path dir)
            throws Exception {

        final String second =
                "  an indented line\n\n--- not a line that splits\n  ---\n"
                        + "Question: which branch holds the release?\n"
                        + "a tab\there, a dollar $HOME, a star *, a backslash \\n and spaces   \n";
        final Analysing at = analysing(dir, guideNaming(RESULT), "first result\n---\n" + second);

        runUnattended(dir, at.environment(), PROMPT);

        assertThat(Files.readString(at.result()))
                .as("the second section, question line and all")
                .isEqualTo(second);
    }

    @Test
    void anAttachedSessionWithAnAnalysisFilePlaysItBesideItsPrompt(@TempDir final Path dir)
            throws Exception {

        // With no prompt at a terminal, as tmux gives it in a task, the analysis goes on beside the
        // session, which still reaches work.
        final Analysing at = analysing(dir, guideNaming(RESULT), "first result\n");
        final Path script = dir.resolve("porelo-stub-cli");
        Files.writeString(script, renderedScript());
        final Path screen = dir.resolve("screen.txt");
        final ProcessBuilder attached =
                new ProcessBuilder("script", "-qec", "sh " + script, "/dev/null")
                        .redirectErrorStream(true)
                        .redirectOutput(screen.toFile());
        attached.environment().putAll(at.environment());
        attached.environment().put("HOME", dir.resolve("home").toString());
        final Process process = attached.start();
        try {
            awaitWork(
                    () ->
                            holdsExactly(at.result(), "first result\n")
                                    && holds(screen, "stub: at work, nothing asked"));
        } finally {
            process.destroy();
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            process.destroyForcibly();
        }

        assertThat(at.result()).as("the result of an attached session").exists();
        assertThat(Files.readString(at.result())).isEqualTo("first result\n");
        assertThat(Files.readString(screen))
                .contains("stub: at work, nothing asked", "stub: result 1 written");
    }

    /** The {@code said} value of the run's closing result line, parsed as JSON. */
    private static String resultOf(final String output) throws Exception {
        final String line =
                output.lines()
                        .filter(l -> l.startsWith("{\"stub\":\"result\""))
                        .reduce((a, b) -> b)
                        .orElseThrow(() -> new AssertionError("no result line:\n" + output));
        return (String)
                ((java.util.Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(line)).get("said");
    }

    @Test
    void aSessionIdItNeverKeptIsNotTakenForAContinuation(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // A stale id - one whose session is gone - must not make a fresh session pretend to
        // continue.
        final String said = runUnattended(dir, "--resume", "s-gone", "hello");

        assertThat(said)
                .as("what a run handed an id it never kept says")
                .doesNotContain("continued")
                .contains("stub: no session s-gone to continue")
                .contains("{\"stub\":\"result\",\"said\":\"stub: finished\"}");
        assertThat(sessionOf(said))
                .as("it names the fresh session it started, not the stale one")
                .isNotEqualTo("s-gone");
    }

    @Test
    void anAttachedSessionContinuedSaysBackTheFirstLineTypedInIt(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // The attached half: what a person typed is the earlier turn, kept in the session file
        // Porelo reads the id from, and an attached agent continued with that id shows it on its
        // screen.
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path home = java.nio.file.Files.createDirectories(dir.resolve("home"));

        final String first =
                attached(dir, home, "sh " + script, "lantern\n", "stub: noted lantern");
        final java.nio.file.Path sessions = home.resolve(".porelo-stub-sessions");
        final List<java.nio.file.Path> files;
        try (java.util.stream.Stream<java.nio.file.Path> listed =
                java.nio.file.Files.list(sessions)) {
            files = listed.toList();
        }
        assertThat(files).as("one session file, after:%n%s", first).hasSize(1);
        final String name = files.get(0).getFileName().toString();
        final String id = name.substring(0, name.length() - ".session".length());

        final String again =
                attached(dir, home, "sh " + script + " --resume " + id, "", "stub: at work");

        assertThat(again)
                .as("the continued screen")
                .contains("stub: continuing " + id + ", remembering lantern");
    }

    @Test
    void itsRestFitsWhatItShowsAtItsPromptAndNotWhatItShowsAtWork(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // A rest that does not fit the stub's screen has the suite say 'unknown' or 'at rest' of a
        // stub doing the opposite, and wakes it into its work.
        final AgentDefinition definition = agent.definition();
        assertThat(definition.atRest()).as("the stub declares its rest").isNotNull();
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path home = java.nio.file.Files.createDirectories(dir.resolve("home"));

        final String resting =
                attached(dir, home, "sh " + script, "lantern\n", "stub: noted lantern");

        assertThat(definition.atRest().matches(resting))
                .as("at its prompt, having answered:%n%s", resting)
                .isTrue();
        assertThat(definition.waiting().read(resting).seen())
                .as("and no question open")
                .isNotEqualTo(org.fuin.porelo.agent.api.Waiting.Seen.WAITING);
        assertThat(definition.atRest().matches("stub: at work, nothing asked\nstub: step 3\n"))
                .as("its screen while it works")
                .isFalse();
    }

    @Test
    void itsDeclaredQuestionFitsTheQuestionItsScriptAsks() throws Exception {

        // A declaration that misses the stub's own question has the suite and the listing say a
        // stub waiting on a person is not waiting.
        final java.util.regex.Matcher asks =
                java.util.regex.Pattern.compile(
                                "\\.porelo-stub-asks \\] && \\{ printf \"([^\"]+)\"")
                        .matcher(renderedScript());
        assertThat(asks.find()).as("the script asks a question when told to").isTrue();
        final String screen = "Porelo task\n" + asks.group(1) + "\n";
        final AgentDefinition definition = agent.definition();

        final org.fuin.porelo.agent.api.Waiting.Reading reading = definition.waiting().read(screen);

        assertThat(reading.seen())
                .as("its screen while it asks:%n%s", screen)
                .isEqualTo(org.fuin.porelo.agent.api.Waiting.Seen.WAITING);
        assertThat(reading.waitingFor()).isEqualTo("whether to trust the folder");
        assertThat(definition.atRest().matches(screen))
                .as("a question is never its rest")
                .isFalse();
    }

    /**
     * Runs the script at a terminal, types what is given, and returns the screen once it shows what
     * is awaited.
     */
    private static String attached(
            final java.nio.file.Path dir,
            final java.nio.file.Path home,
            final String command,
            final String typed,
            final String awaited)
            throws Exception {
        final java.nio.file.Path screen = java.nio.file.Files.createTempFile(dir, "screen", ".txt");
        final ProcessBuilder terminal =
                new ProcessBuilder("script", "-qec", command, "/dev/null")
                        .redirectErrorStream(true)
                        .redirectOutput(screen.toFile());
        terminal.environment().put("HOME", home.toString());
        terminal.environment().remove("PORELO_STUB_WORKSPACE");
        final Process process = terminal.start();
        try {
            final java.time.Instant ready = java.time.Instant.now().plusSeconds(10);
            while (!java.nio.file.Files.readString(screen).contains("stub: at work")
                    && java.time.Instant.now().isBefore(ready)) {
                Thread.sleep(100);
            }
            process.getOutputStream()
                    .write(typed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            process.getOutputStream().flush();
            final java.time.Instant deadline = java.time.Instant.now().plusSeconds(10);
            while (!java.nio.file.Files.readString(screen).contains(awaited)
                    && java.time.Instant.now().isBefore(deadline)) {
                Thread.sleep(100);
            }
            return java.nio.file.Files.readString(screen);
        } finally {
            process.destroy();
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            process.destroyForcibly();
        }
    }

    @Test
    void aCopyUnderTheSessionlessNameDeclaresNoSessionIdAndTheStubKeepsItsOwn() {

        // The copy is how a suite proves an agent that cannot continue starts fresh and says so;
        // still declaring an id, it would continue and the proof would be of nothing - and the stub
        // itself losing its id would turn every continuation the suite proves into a fresh session.
        final AgentDefinition plain = StubAgent.forExecutable("stub").definition();
        final AgentDefinition sessionless =
                StubAgent.forExecutable(StubAgent.SESSIONLESS_NAME).definition();

        assertThat(plain.sessionIds()).as("the stub's own session id").isNotNull();
        assertThat(plain.name()).isEqualTo("stub");
        assertThat(sessionless.sessionIds()).as("the copy's session id").isNull();
        assertThat(sessionless.name())
                .as("the copy's name, apart from the stub's")
                .isEqualTo("stub-sessionless");
        assertThat(sessionless.installAsRoot())
                .as("the copy installs the same tool")
                .isEqualTo(plain.installAsRoot());
        assertThat(sessionless.supportsResume())
                .as("only the id is missing")
                .isEqualTo(plain.supportsResume());
    }

    @Test
    void reportsTheVersionItsDefinitionPins() throws Exception {
        final String version = agent.definition().version();

        assertThat(version).isNotNull().isNotEqualTo("${agent.cli.version}");
        assertThat(renderedScript()).contains(version + " (Porelo stub agent)");
    }

    @Test
    void looksUpEveryDomainItDeclares() throws Exception {

        // The lookup, not the name. An earlier version asserted the script merely mentioned each
        // domain and stayed green when the lookup was pointed at a third name, because the domain
        // was still in an echo beside it.
        final AgentDefinition definition = agent.definition();
        final List<String> declared = new ArrayList<>(definition.allowedDomains());
        declared.addAll(definition.refusedDomains());

        assertThat(definition.allowedDomains()).isNotEmpty();
        assertThat(definition.refusedDomains()).isNotEmpty();
        assertThat(lookups()).isNotEmpty().containsExactlyInAnyOrderElementsOf(declared);
    }

    @Test
    void declaresNoDomainAsBothGrantedAndRefused() {
        final AgentDefinition definition = agent.definition();

        assertThat(definition.allowedDomains())
                .doesNotContainAnyElementsOf(definition.refusedDomains());
    }

    @Test
    void redeemsItsTokenAtTheAddressTheProviderSectionNames() throws Exception {
        final var provider = agent.definition().provider();

        assertThat(provider.socketEnvironment()).as("it takes an address, no socket").isNull();
        assertThat(renderedScript())
                .contains("\"$" + provider.baseUrlEnvironment() + "/v1/messages\"")
                .doesNotContain("--unix-socket");
    }

    @Test
    void withoutAnAddressItSaysSoAndAsksNobody(@TempDir final java.nio.file.Path dir)
            throws Exception {
        assertThat(runUnattended(dir, "a prompt")).contains("stub: no provider address");
    }

    @Test
    void writesTheBinaryItsDefinitionSaysItIsInvokedAs() {
        assertThat(StubAgent.TARGET).endsWith("/" + agent.definition().binary());
        assertThat(buildLine())
                .contains("> " + StubAgent.TARGET)
                .contains("chmod 0755 " + StubAgent.TARGET);
    }

    @Test
    void usesNoConstructPodmanFourCannotParse() {

        // podman 4.9.3, which Ubuntu 24.04 ships, reads every line of a Containerfile as an
        // instruction. A here-document fails there with `Unknown instruction: "IF"` while building
        // fine on podman 5, which is how this reached an acceptance leg.
        assertThat(buildLine()).doesNotContain("<<").startsWith("RUN ");
        for (final String line : agent.definition().installAsRoot()) {
            assertThat(line.strip().isEmpty()).isFalse();
        }
    }

    @Test
    void itsTrailerCommandIsItsOwnScriptAndPrintsOneTrailerLineAlone(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        final List<String> declared = agent.definition().commitTrailerArguments();
        assertThat(declared)
                .as("the command Porelo's hook runs is the script this definition installs")
                .isNotNull()
                .first()
                .isEqualTo("/usr/local/bin/" + agent.definition().binary());
        final java.nio.file.Path script = dir.resolve("porelo-stub-cli");
        java.nio.file.Files.writeString(script, renderedScript());
        final java.nio.file.Path message =
                java.nio.file.Files.writeString(dir.resolve("COMMIT_EDITMSG"), "work\n");
        final List<String> command = new ArrayList<>(List.of("sh", script.toString()));
        command.addAll(declared.subList(1, declared.size()));
        command.add(message.toString());

        final Process process = new ProcessBuilder(command).directory(dir.toFile()).start();
        final String printed =
                new String(
                        process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);

        assertThat(process.waitFor()).isZero();
        assertThat(printed)
                .as("standard output holds the trailer line and nothing else")
                .isEqualTo("Assisted-by: Porelo Stub, stub-cli\n");
        assertThat(java.nio.file.Files.readString(message))
                .as("the command only reads the message")
                .isEqualTo("work\n");
    }

    @Test
    void leavesNothingForTheImageBuildToFetch() {
        assertThat(agent.definition().artifacts()).isEmpty();
        assertThat(agent.definition().packaged()).isEmpty();
        assertThat(agent.definition().installAsAgent()).isEmpty();
    }

    @Test
    void writesAShellScriptTheShellAccepts() throws Exception {
        final java.nio.file.Path file = java.nio.file.Files.createTempFile("stub-cli", ".sh");
        try {
            java.nio.file.Files.writeString(file, renderedScript());
            final Process process =
                    new ProcessBuilder("sh", "-n", file.toString())
                            .redirectErrorStream(true)
                            .start();
            final String output = new String(process.getInputStream().readAllBytes());
            assertThat(process.waitFor())
                    .withFailMessage("sh rejected the script: %s", output)
                    .isZero();
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @org.junit.jupiter.api.Test
    void readsItsProvidersAnswerAsTheEndOfItsRun() {

        // The stub's last act is one call to its provider through the broker; what came back says
        // how its run ended.
        final StubAgent stub = new StubAgent();

        org.assertj.core.api.Assertions.assertThat(
                        stub.ended(
                                "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}"))
                .isEqualTo(
                        new org.fuin.porelo.agent.api.AgentEnd(
                                false, "invalid x-api-key", "provider", null));
        org.assertj.core.api.Assertions.assertThat(
                        stub.ended("{\"type\":\"message\",\"content\":[]}"))
                .isEqualTo(new org.fuin.porelo.agent.api.AgentEnd(true, "", "agent", null));
        org.assertj.core.api.Assertions.assertThat(stub.ended("")).isNull();
        org.assertj.core.api.Assertions.assertThat(stub.ended("stub: example.com resolved"))
                .isNull();
    }

    @org.junit.jupiter.api.Test
    void theStubReportsWhatItsVariableNamesAndStopsAtAFindingOfAnotherShape() {
        final var finding =
                StubAgent.findings("SIGNED_IN,true,stub-provider,API_KEY,/home/x/.stub").getFirst();

        assertThat(finding.signedIn())
                .isEqualTo(org.fuin.porelo.agent.api.Finding.SignedIn.SIGNED_IN);
        assertThat(finding.provider()).isEqualTo("stub-provider");
        assertThat(finding.path()).isEqualTo("/home/x/.stub");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> StubAgent.findings("SIGNED_IN"))
                .as("rather than reporting less")
                .isInstanceOf(org.fuin.porelo.agent.api.AgentException.class);
    }

    @Test
    void theStubReadsAMarkedLimitOnlyFromA429() {
        final var limit =
                agent.readUsage(
                        "/v1/stub-answers",
                        "{}",
                        false,
                        List.of("{\"error\":\"stub-limit reached resets=2026-12-11T07:00:00Z\"}"),
                        429,
                        java.util.Map.of());

        assertThat(limit).isNotNull();
        assertThat(limit.limitReached()).isTrue();
        assertThat(limit.limitResets()).isEqualTo("2026-12-11T07:00:00Z");
        assertThat(limit.error()).isTrue();
        assertThat(
                        agent.readUsage(
                                "/v1/stub-answers",
                                "{}",
                                false,
                                List.of("{\"text\":\"stub-limit reached\"}"),
                                200,
                                java.util.Map.of()))
                .as("generated text that says so on a 200 is no limit")
                .isNull();
    }
}
