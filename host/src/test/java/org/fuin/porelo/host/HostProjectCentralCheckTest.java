package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.ProjectFixture.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HostProjectCentralCheckTest {
    @TempDir Path root;
    ProjectFixture host;
    Path localPath;
    Path centralPath;
    String address = ADDRESS;
    long keyId = 1;
    String token = ADMIN_TOKEN;
    int tokenStatus;
    Path adminFile;
    InputStream centralInput =
            new ByteArrayInputStream((CENTRAL_TOKEN + "\n").getBytes(StandardCharsets.UTF_8));
    String ownUser = "own-user";
    String centralUser = "central-user";
    boolean unendingPages;
    boolean invalidPage;
    int apiCalls;
    final List<List<String>> commands = new ArrayList<>();
    final List<Map<String, String>> environments = new ArrayList<>();
    final List<byte[]> inputs = new ArrayList<>();
    String first;
    FeatureLocks features;
    List<String> repositories = List.of("code");
    Consumer<List<String>> onCommand = argv -> {};
    final List<Duration> timeouts = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        host = new ProjectFixture(root);
        host.write(
                "/etc/porelo-host/forge.conf", "account=forge\nadapter=forge-a\ngit_port=3012\n");
        host.directories("/etc/ssl/certs", "/run/porelo-features");
        host.write("/run/porelo-features/forge.lock", "");
        features = FeatureLocks.at(host.files.at("/run/porelo-features"));
        host.write("/etc/ssl/certs/ca-certificates.crt", "fixture-ca");
        centralPath = root.resolve("central.git");
        localPath = root.resolve("local.git");
        Files.createDirectory(centralPath);
        ProjectTestGit.git(centralPath, "init", "--bare", "-q", "-b", "main");
        first = commit(centralPath, "refs/heads/main", null);
        ProjectTestGit.git(
                root, "clone", "-q", "--bare", centralPath.toString(), localPath.toString());
    }

    static String commit(Path path, String ref, String parent) throws Exception {
        // The empty tree is the same in every fixture repository.
        ProjectTestGit.git(path, "read-tree", "--empty");
        final String tree = ProjectTestGit.git(path, "write-tree");
        final List<String> args = new ArrayList<>(List.of("commit-tree", tree, "-m", ref));
        if (parent != null) {
            args.addAll(List.of("-p", parent));
        }
        final String made = ProjectTestGit.git(path, args.toArray(String[]::new));
        ProjectTestGit.git(path, "update-ref", ref, made);
        return made;
    }

    HostPrograms.Result run(
            List<String> argv, byte[] input, Map<String, String> environment, Duration timeout)
            throws IOException {
        onCommand.accept(argv);
        commands.add(List.copyOf(argv));
        environments.add(Map.copyOf(environment));
        inputs.add(input.clone());
        timeouts.add(timeout);
        assertThat(timeout.toSeconds()).isLessThanOrEqualTo(120);
        if (argv.getFirst().equals("/usr/bin/getent")) {
            return new HostPrograms.Result(0, "forge:x:1234:1234::/home/forge:/bin/false\n");
        }
        if (argv.contains("/usr/bin/cat")) {
            assertThat(argv)
                    .containsSubsequence(
                            "/usr/sbin/runuser",
                            "-u",
                            "forge",
                            "--",
                            "/usr/bin/env",
                            "-C",
                            "/",
                            "HOME=/home/forge",
                            "/usr/bin/cat",
                            "--");
            if (adminFile != null) {
                return new HostPrograms(timeout, 1024 * 1024, Path::of)
                        .run(
                                List.of("/usr/bin/cat", "--", adminFile.toString()),
                                input,
                                environment);
            }
            return new HostPrograms.Result(tokenStatus, token);
        }
        final var mapped = new ArrayList<String>();
        for (String arg : argv) {
            mapped.add(
                    arg.matches("https://forge\\.example\\.org/acme/(code|docs)\\.git")
                            ? "file://" + centralPath
                            : arg.matches("http://127\\.0\\.0\\.1:3012/alpha/(code|docs)\\.git")
                                    ? localPath.toString()
                                    : arg);
        }
        return new HostPrograms(timeout, 1024 * 1024, Path::of).run(mapped, input, environment);
    }

    String listed() {
        return repositories.stream()
                .map(name -> "{\"name\":\"" + name + "\",\"original_url\":\"\"}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    }

    /** The project's read-key entries, one for each of {@link #repositories}. */
    private void entries() {
        try {
            host.directories("/etc/porelo-host/organization/read/projects/alpha");
            host.write(
                    "/etc/porelo-host/organization/read/projects/alpha/repositories.json",
                    HostJson.write(
                            repositories.stream()
                                    .map(
                                            name ->
                                                    HostJson.fields(
                                                            "name",
                                                            name,
                                                            "address",
                                                            address.replace(
                                                                    "/code.git",
                                                                    "/" + name + ".git"),
                                                            "key_id",
                                                            keyId))
                                    .toList()));
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    /** The clone of central's repository, which looks for what is known in the host's own copy. */
    private static boolean fromCentral(List<String> argv) {
        return argv.contains("clone") && argv.contains("--reference");
    }

    private static boolean fromHost(List<String> argv) {
        return argv.contains("clone") && !argv.contains("--reference");
    }

    void noClone() {
        assertThat(commands)
                .as("no git clone was started, so the forge's token went nowhere")
                .noneMatch(argv -> argv.contains("clone"));
    }

    void forgeIsFree(String when) {
        final var outcome = features.take("forge");
        assertThat(outcome).as(when).isInstanceOf(FeatureLocks.Taken.class);
        try {
            ((FeatureLocks.Taken) outcome).lock().close();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    Answer check(Map<String, String> environment, String... arguments) {
        entries();
        if (centralInput instanceof ByteArrayInputStream) {
            try {
                centralInput.reset();
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }
        final var out = new StringWriter();
        final var err = new StringWriter();
        final var unbound =
                new ProjectRuntime(
                        host.files,
                        this::run,
                        Path::of,
                        path -> true,
                        (socket, credential) -> {
                            assertThat(socket)
                                    .isEqualTo(host.files.at("/run/porelo-forge/git.sock"));
                            assertThat(new String(credential)).isEqualTo(ADMIN_TOKEN);
                            return TestForgeAdmin.create(
                                    credential,
                                    (method, path, auth, body) -> {
                                        apiCalls++;
                                        assertThat(method).isEqualTo("GET");
                                        assertThat(path)
                                                .startsWith("/orgs/alpha/repos?limit=50&page=");
                                        assertThat(auth)
                                                .isEqualTo(
                                                        ("token " + ADMIN_TOKEN)
                                                                .getBytes(
                                                                        StandardCharsets.US_ASCII));
                                        return new TestForgeAdmin.Response(
                                                200,
                                                (invalidPage
                                                                ? "{}"
                                                                : path.endsWith("page=1")
                                                                                || unendingPages
                                                                        ? listed()
                                                                        : "[]")
                                                        .getBytes(StandardCharsets.UTF_8));
                                    });
                        });
        final var runtime = unbound.limited(host.runtime.host());
        int code = 0;
        try {
            new ProjectCentralCheck(
                            host.files,
                            runtime,
                            features,
                            adapter -> {
                                assertThat(adapter).isEqualTo("forge-a");
                                if (ownUser == null)
                                    throw new HostRefusal(69, "porelo-adapter-forge-a is missing");
                                return ownUser;
                            },
                            origin -> {
                                assertThat(ADDRESS).startsWith(origin + "/");
                                if (centralUser == null)
                                    throw new HostRefusal(69, "porelo-adapter-forge-b is missing");
                                return centralUser;
                            })
                    .check(List.of(arguments), environment, centralInput, new PrintWriter(err));
        } catch (HostRefusal ex) {
            code = ex.exitCode();
            err.write(ex.getMessage());
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        for (String secret :
                List.of(
                        ADMIN_TOKEN,
                        CENTRAL_TOKEN,
                        Base64.getEncoder()
                                .encodeToString(
                                        ("own-user:" + ADMIN_TOKEN)
                                                .getBytes(StandardCharsets.UTF_8)),
                        Base64.getEncoder()
                                .encodeToString(
                                        ("central-user:" + CENTRAL_TOKEN)
                                                .getBytes(StandardCharsets.UTF_8)))) {
            assertThat(out + err.toString()).doesNotContain(secret);
            assertThat(commands.toString()).doesNotContain(secret);
        }
        assertThat(inputs).allSatisfy(bytes -> assertThat(bytes).isEmpty());
        try (var paths = Files.list(host.files.at("/tmp"))) {
            assertThat(paths.toList()).isEmpty();
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
        return new Answer(code, out.toString(), err.toString());
    }

    @Test
    void allRefsMustBeAtTheMigratedAddressAndUseCentralsAuthority() throws Exception {
        final String pending = commit(localPath, "refs/heads/task/pending", first);
        final String before = ProjectTestGit.git(localPath, "show-ref");
        final var refused = check(Map.of(), "alpha", "code");
        assertThat(refused.code()).as(refused.err()).isEqualTo(65);
        assertThat(refused.err()).contains("code", "unpushed");
        assertThat(ProjectTestGit.git(localPath, "show-ref")).isEqualTo(before);
        ProjectTestGit.git(
                centralPath,
                "fetch",
                "-q",
                localPath.toString(),
                "refs/heads/task/pending:refs/tags/kept");
        assertThat(ProjectTestGit.git(centralPath, "rev-parse", "refs/tags/kept"))
                .isEqualTo(pending);
        final String centralBefore = ProjectTestGit.git(centralPath, "show-ref");
        final var okay = check(Map.of(), "alpha", "code");
        assertThat(ProjectTestGit.git(centralPath, "show-ref")).isEqualTo(centralBefore);
        assertThat(ProjectTestGit.git(localPath, "show-ref")).isEqualTo(before);
        assertThat(okay.code()).as(okay.err()).isZero();
        final String systemCa = host.files.at("/etc/ssl/certs/ca-certificates.crt").toString();
        assertThat(environments.stream().filter(env -> env.containsKey("GIT_SSL_CAINFO")))
                .allSatisfy(env -> assertThat(env.get("GIT_SSL_CAINFO")).isEqualTo(systemCa));
        host.write("/etc/porelo-host/forge/central-ca.pem", "custom fixture-ca");
        final String customCa = host.files.etc.resolve("forge/central-ca.pem").toString();
        host.write("/etc/porelo-host/forge/central-ca.conf", customCa + "\n");
        environments.clear();
        assertThat(check(Map.of(), "alpha", "code").code()).isZero();
        assertThat(environments.stream().filter(env -> env.containsKey("GIT_SSL_CAINFO")))
                .allSatisfy(env -> assertThat(env.get("GIT_SSL_CAINFO")).isEqualTo(customCa));
    }

    // Harm: a central that sends without end fills the host's disk.
    @Test
    void aFetchLargerThanItsBoundIsEndedAndNamed() throws Exception {
        ProjectTestGit.large(centralPath, "refs/heads/main", 300_000);
        host.fetchBound(100_000);
        final var refused = check(Map.of(), "alpha", "code");
        assertThat(refused.code()).as(refused.err()).isEqualTo(69);
        ProjectFixture.endedAtItsBound(refused.err(), "code", "0.0001 GB");
        host.fetchBound(1_000_000);
        final var taken = check(Map.of(), "alpha", "code");
        assertThat(taken.code()).as(taken.err()).isZero();
    }

    // Harm: a central that lists refs without end fills the host's disk with a file for each.
    @Test
    void theRefsOfCentralLieInOneFileAndAreBounded() throws Exception {
        ProjectTestGit.branches(centralPath, first, 1);
        final List<Path> loose = new ArrayList<>();
        onCommand =
                argv -> {
                    if (argv.contains("rev-list")) {
                        try (var files = Files.walk(host.files.at("/tmp"))) {
                            files.filter(path -> path.endsWith("many/0000000")).forEach(loose::add);
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(commands).as("the refs were looked at").anyMatch(a -> a.contains("rev-list"));
        assertThat(loose).as("the bound on one file holds the refs too").isEmpty();
        ProjectTestGit.branches(centralPath, first, 500_000);
        ProjectFixture.tooManyRefs(check(Map.of(), "alpha", "code"), "code");
    }

    // Harm: a fetch of many small objects passes the bound, each in a file of its own.
    @Test
    void whatTheFetchBringsLiesInOnePack() throws Exception {
        final String made = commit(centralPath, "refs/heads/more", first);
        final String loose = "objects/" + made.substring(0, 2) + "/" + made.substring(2);
        final List<Path> found = new ArrayList<>();
        onCommand =
                argv -> {
                    if (argv.contains("rev-list")) {
                        try (var files = Files.walk(host.files.at("/tmp"))) {
                            files.filter(path -> path.endsWith(loose)).forEach(found::add);
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(commands).as("the fetch was looked at").anyMatch(a -> a.contains("rev-list"));
        assertThat(found).as("the bound on one file holds the whole transfer").isEmpty();
    }

    // Harm: the forge's own copy, which no setting speaks of, is refused by central's bound.
    @Test
    void theHostsOwnCopyIsNotHeldToCentralsBound() throws Exception {
        ProjectTestGit.large(centralPath, "refs/heads/main", 300_000);
        ProjectTestGit.git(
                localPath, "fetch", "-q", centralPath.toString(), "+refs/heads/*:refs/heads/*");
        host.fetchBound(100_000);
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
    }

    // Harm: the central token is sent to an address no read key confirms.
    @ParameterizedTest
    @ValueSource(strings = {"key_id 0", "no entry"})
    void aRepositoryWithoutAConfirmedEntryIsSentNoToken(String defect) {
        switch (defect) {
            case "key_id 0" -> keyId = 0;
            default -> {
                // The forge answers the repository, the entries name none.
                onCommand =
                        argv -> {
                            if (argv.contains("/usr/bin/cat")) {
                                try {
                                    host.write(
                                            "/etc/porelo-host/organization/read/projects/alpha/repositories.json",
                                            "[]");
                                } catch (IOException ex) {
                                    throw new AssertionError(ex);
                                }
                            }
                        };
            }
        }
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err())
                .contains("the project's read keys hold no confirmed central address for code");
        noClone();
        assertThat(commands).noneMatch(argv -> fromCentral(argv));
    }

    // Harm: the central token is sent to another repository or to another forge.
    @ParameterizedTest
    @CsvSource({
        "https://forge.example.org/acme/other.git, names another one",
        "https://elsewhere.example.org/acme/code.git, central forge differs"
    })
    void anEntryThatNamesAnotherPlaceIsSentNoToken(String entry, String why) {
        address = entry;
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(answer.err()).contains(why);
        noClone();
        assertThat(commands).noneMatch(argv -> fromCentral(argv));
    }

    @Test
    void anSshEntryIsAskedAtCentralsHttpsAddress() {
        address = "git@forge.example.org:acme/code.git";
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(commands).anySatisfy(argv -> assertThat(argv).contains("--reference", ADDRESS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stdin-symlink", "unreadable"})
    void aFailedTokenReadNeverGetsTheCentralCredentialOrStartsGit(String defect) throws Exception {
        centralInput =
                new InputStream() {
                    @Override
                    public int read() {
                        throw new AssertionError("central stdin must stay unread");
                    }
                };
        if (defect.equals("stdin-symlink")) {
            adminFile = root.resolve("api.token");
            Files.createSymbolicLink(adminFile, Path.of("/dev/stdin"));
        }
        tokenStatus = defect.equals("unreadable") ? 1 : 0;
        token = "";
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).isEqualTo(66);
        assertThat(answer.err()).contains("api.token").doesNotContain("Token for");
        assertThat(apiCalls).isZero();
        assertThat(commands).noneMatch(argv -> argv.getFirst().equals("/usr/bin/git"));
    }

    @Test
    void theApiUsesTheGateSocketAndGitTheLiteralLoopbackGate() {
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(apiCalls).isEqualTo(2);
        assertThat(commands)
                .anySatisfy(
                        argv ->
                                assertThat(argv)
                                        .contains(
                                                "clone",
                                                "--mirror",
                                                "http://127.0.0.1:3012/alpha/code.git"));
        for (int i = 0; i < commands.size(); i++) {
            if (fromHost(commands.get(i))) {
                assertThat(environments.get(i))
                        .containsEntry("GIT_CONFIG_VALUE_1", "false")
                        .doesNotContainKey("GIT_SSL_CAINFO");
            }
            if (fromCentral(commands.get(i))) {
                assertThat(environments.get(i))
                        .containsEntry("GIT_CONFIG_VALUE_1", "false")
                        .containsKey("GIT_SSL_CAINFO");
            }
        }
    }

    // Harm: one forge's token is sent under the user name of the other forge's adapter.
    @Test
    void theCloneAndTheFetchEachCarryTheUserNameOfTheirOwnForge() {
        final var answer = check(Map.of(), "alpha", "code");

        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(sentBy(HostProjectCentralCheckTest::fromHost))
                .isEqualTo("own-user:" + ADMIN_TOKEN);
        assertThat(sentBy(HostProjectCentralCheckTest::fromCentral))
                .isEqualTo("central-user:" + CENTRAL_TOKEN);
    }

    private String sentBy(java.util.function.Predicate<List<String>> which) {
        for (int i = 0; i < commands.size(); i++) {
            if (which.test(commands.get(i))) {
                return new String(
                        Base64.getDecoder()
                                .decode(
                                        environments
                                                .get(i)
                                                .get("GIT_CONFIG_VALUE_0")
                                                .substring("Authorization: Basic ".length())),
                        StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("no such clone");
    }

    @Test
    void anAdapterThatIsNotInstalledRefusesBeforeAnyTokenIsReadOrSent() {
        ownUser = null;

        final var answer = check(Map.of(), "alpha", "code");

        assertThat(answer.code()).isEqualTo(69);
        assertThat(answer.err()).contains("porelo-adapter-forge-a").doesNotContain("Token for");
        noClone();
        assertThat(apiCalls).isZero();
        forgeIsFree("the check has refused");
    }

    // Harm: the forge's own token is sent although the check cannot reach central.
    @Test
    void aCentralAdapterThatIsNotInstalledRefusesBeforeAnyClone() {
        centralUser = null;

        final var answer = check(Map.of(), "alpha", "code");

        assertThat(answer.code()).isEqualTo(69);
        assertThat(answer.err()).contains("porelo-adapter-forge-b");
        noClone();
        forgeIsFree("the check has refused");
    }

    @Test
    void aForgeFileWithoutItsAdapterIsRefusedWithWhatWritesIt() throws Exception {
        host.write("/etc/porelo-host/forge.conf", "account=forge\ngit_port=3012\n");

        final var answer = check(Map.of(), "alpha", "code");

        assertThat(answer.code()).isEqualTo(69);
        assertThat(answer.err())
                .contains("no valid adapter", "install the forge again to write it");
        noClone();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUDO_UID", "SUDO_USER"})
    void sudoNeverBypassesMembershipToReadPrivateRepositories(String key) {
        assertThat(
                        check(Map.of(key, key.equals("SUDO_USER") ? "alice" : "0"), "alpha", "code")
                                .code())
                .isEqualTo(77);
        assertThat(commands).isEmpty();
        assertThat(apiCalls).isZero();
    }

    @Test
    void repeatedOrMalformedPagesNeverStartGit() {
        unendingPages = true;
        assertThat(check(Map.of(), "alpha", "code").code()).isEqualTo(69);
        assertThat(commands).noneMatch(argv -> argv.getFirst().equals("/usr/bin/git"));
        unendingPages = false;
        invalidPage = true;
        assertThat(check(Map.of(), "alpha", "code").code()).isEqualTo(69);
    }

    @Test
    void anUnsafeCentralAuthorityConfigurationIsAFileRefusalBeforeCredentials() throws Exception {
        host.write(
                "/etc/porelo-host/forge/central-ca.conf",
                host.files.at("/etc/ssl/certs/ca-certificates.crt") + "\n");
        ProjectFixture.mode(host.files.etc.resolve("forge/central-ca.conf"), 0666);
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).isEqualTo(66);
        assertThat(answer.err()).contains("central-ca.conf").doesNotContain("Token");
        assertThat(commands).isEmpty();
    }

    @Test
    void unknownOrDuplicateRepositoriesAreRefused() {
        assertThat(check(Map.of(), "alpha", "code", "code").code()).isEqualTo(64);
        assertThat(commands).isEmpty();
        assertThat(check(Map.of(), "alpha", "absent").code()).isEqualTo(69);
        assertThat(commands).noneMatch(argv -> argv.getFirst().equals("/usr/bin/git"));
    }

    @Test
    void aRootOwnedAuthorityCanBeReachedThroughASystemSymlink() throws Exception {
        final Path ca = host.files.at("/etc/ssl/certs/ca-certificates.crt");
        final Path actual = ca.resolveSibling("actual.pem");
        Files.move(ca, actual);
        Files.createSymbolicLink(ca, Path.of("actual.pem"));
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
    }

    @Test
    void anAuthorityPathCanContainParentComponents() throws Exception {
        host.write(
                "/etc/porelo-host/forge/central-ca.conf",
                host.files.at("/etc/ssl") + "/../ssl/certs/ca-certificates.crt\n");
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
    }

    @Test
    void slowCentralTransfersHaveNoDeadlineOfTheirOwn() {
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isZero();
        for (int i = 0; i < commands.size(); i++) {
            if (commands.get(i).contains("clone")) {
                assertThat(timeouts.get(i))
                        .as("transfer has the caller's lifetime")
                        .isEqualTo(Duration.ZERO);
            }
        }
    }

    @Test
    void manyUnpushedCommitsRemainAWorkRefusal() throws Exception {
        final var history = new StringBuilder();
        for (int value = 0; value < 27000; value++) {
            final String message = "pending " + value;
            history.append(
                            "commit refs/heads/task/pending\ncommitter Test <test@example.org> 1700000000 +0000\ndata ")
                    .append(message.length())
                    .append('\n')
                    .append(message)
                    .append('\n');
            if (value == 0) {
                history.append("from ").append(first).append('\n');
            }
            history.append('\n');
        }
        final var imported =
                new HostPrograms(Duration.ofSeconds(60), 1024 * 1024, Path::of)
                        .run(
                                List.of(
                                        "/usr/bin/git",
                                        "-C",
                                        localPath.toString(),
                                        "fast-import",
                                        "--quiet"),
                                history.toString().getBytes(StandardCharsets.US_ASCII),
                                Map.of(
                                        "PATH",
                                        "/usr/bin:/bin",
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1"));
        assertThat(imported.exitCode()).isZero();
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(answer.err()).contains("unpushed commits remain");
    }

    @Test
    void checkCentralKeepsThePushDiagnosticPrefix() {
        final var answer = host.run("check-central", "alpha");
        assertThat(answer.code()).isEqualTo(64);
        assertThat(answer.err()).startsWith("porelo-host: ");
    }

    @Test
    void anEmptyTokenLineStillPrintsExactlyOneNewline() {
        centralInput = new ByteArrayInputStream(new byte[] {'\n'});
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).isEqualTo(75);
        assertThat(answer.err())
                .startsWith("Token for the central forge (not shown): \nno token was given");
    }

    @Test
    void anAuthorityBelowAnUntrustedDirectoryIsRefusedBeforeReadingCredentials() throws Exception {
        final Path ca = host.files.at("/etc/ssl/certs/ca-certificates.crt");
        final Path unsafe = host.files.at("/etc/unsafe");
        Files.createDirectory(unsafe);
        final Path target = unsafe.resolve("ca.pem");
        Files.move(ca, target);
        Files.createSymbolicLink(ca, target);
        ProjectFixture.mode(unsafe, 0777);
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).isEqualTo(66);
        assertThat(answer.err()).doesNotContain("Token for");
        assertThat(commands).isEmpty();
    }

    @Test
    void authorityDirectoryLinksAndLinkCyclesHaveDefinedAnswers() throws Exception {
        final Path directory = host.files.at("/etc/ssl/certs");
        final Path actual = directory.resolveSibling("actual");
        Files.move(directory, actual);
        Files.createSymbolicLink(directory, actual.getFileName());
        assertThat(check(Map.of(), "alpha", "code").code()).isZero();
        final Path ca = actual.resolve("ca-certificates.crt");
        Files.delete(ca);
        Files.createSymbolicLink(ca, ca.getFileName());
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).isEqualTo(66);
        assertThat(answer.err()).doesNotContain("Token for");
    }

    @Test
    void thePasswdLookupHasNoDeadlineInThePushScript() {
        assertThat(check(Map.of(), "alpha", "code").code()).isZero();
        assertThat(timeouts.getFirst()).isEqualTo(Duration.ZERO);
    }

    @Test
    void aForgeBeingTakenOutIsSentNoToken() throws Exception {
        final var removal = (FeatureLocks.Taken) features.take("forge");
        try (AutoCloseable taken = removal.lock()) {
            final var answer = check(Map.of(), "alpha", "code");
            assertThat(answer.code()).as(answer.err()).isEqualTo(69);
            assertThat(answer.err()).contains("code: ", "being taken out");
        }
        noClone();
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "link"})
    void aForgeWhoseLockCannotBeHeldIsSentNoToken(String defect) throws Exception {
        final Path lock = features.lockFile("forge");
        Files.delete(lock);
        if (defect.equals("link")) {
            Files.createSymbolicLink(lock, root.resolve("elsewhere"));
        }
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err())
                .contains("code: ", defect.equals("missing") ? "is missing" : "cannot be checked");
        noClone();
    }

    @Test
    void theForgeIsHeldForEachCloneAndNoLonger() {
        repositories = List.of("code", "docs");
        final List<String> seen = new ArrayList<>();
        onCommand =
                argv -> {
                    if (fromHost(argv)) {
                        seen.add("clone");
                        assertThat(features.take("forge"))
                                .as("a removal is refused while the token is lent")
                                .isInstanceOf(FeatureLocks.HeldBy.class);
                    } else if (fromCentral(argv)) {
                        seen.add("fetch");
                        forgeIsFree("the central fetch holds up no removal");
                    }
                };
        centralInput =
                new FilterInputStream(centralInput) {
                    @Override
                    public int read() throws IOException {
                        forgeIsFree("the prompt for the central token holds up no removal");
                        seen.add("prompt");
                        return super.read();
                    }

                    @Override
                    public int read(final byte[] into, final int from, final int most)
                            throws IOException {
                        forgeIsFree("the prompt for the central token holds up no removal");
                        seen.add("prompt");
                        return super.read(into, from, most);
                    }
                };
        final var answer = check(Map.of(), "alpha", "code", "docs");
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(seen.stream().distinct()).containsExactly("prompt", "clone", "fetch");
        assertThat(seen.stream().filter(each -> !each.equals("prompt")))
                .containsExactly("clone", "fetch", "clone", "fetch");
        forgeIsFree("the check has ended");
    }

    @Test
    void aFailedCloneLetsTheForgeGo() {
        localPath = root.resolve("absent.git");
        final List<Object> removals = new ArrayList<>();
        onCommand =
                argv -> {
                    if (argv.contains("clone")) {
                        removals.add(features.take("forge"));
                    }
                };
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("local refs could not be read");
        assertThat(removals)
                .as("a removal while the clone ran")
                .singleElement()
                .isInstanceOf(FeatureLocks.HeldBy.class);
        forgeIsFree("the clone has failed");
    }

    @Test
    void aPortChangedSinceTheCheckBeganIsSentNoToken() {
        onCommand =
                argv -> {
                    if (argv.contains("/usr/bin/cat")) {
                        try {
                            host.write(
                                    "/etc/porelo-host/forge.conf",
                                    "account=forge\nadapter=forge-a\ngit_port=3013\n");
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("code: ", "git_port");
        noClone();
        forgeIsFree("the check has refused");
    }

    @Test
    void aPortGoneSinceTheCheckBeganIsRefusedWithTheRepositorysName() {
        onCommand =
                argv -> {
                    if (argv.contains("/usr/bin/cat")) {
                        try {
                            host.write(
                                    "/etc/porelo-host/forge.conf",
                                    "account=forge\nadapter=forge-a\n");
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                };
        final var answer = check(Map.of(), "alpha", "code");
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err()).contains("code: ");
        noClone();
    }

    @Test
    void aProjectRemovalWhileTheForgeIsBeingTakenOutIsUnavailableNotWrongUse() throws Exception {
        host.write(
                "/etc/porelo-host/forge.conf",
                "account=forge\nadapter=forge-a\nhost=build-host\ngit_port=3012\n");
        host.add();
        host.repositories.put("alpha/code", Map.of("name", "code"));
        host.program =
                argv ->
                        argv.contains("check-central")
                                ? new HostPrograms.Result(
                                        check(Map.of(), "alpha", "code").code(), "")
                                : null;
        host.clear();
        final var removal = (FeatureLocks.Taken) features.take("forge");
        try (AutoCloseable taken = removal.lock()) {
            final var answer = host.runInput("remove", CENTRAL_TOKEN + "\n", "alpha");
            assertThat(answer.code()).as(answer.err()).isEqualTo(69);
            assertThat(answer.err()).contains("check exited 69");
        }
        noClone();
        host.onlyClosedForAWhile();
    }
}
