package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.fuin.porelo.build.api.*;
import org.fuin.porelo.contracts.base.Json;

/**
 * A request-level forge and checked command stand-ins; no account or external service is reached.
 */
final class ProjectFixture implements AutoCloseable {
    static final String KEY = key();
    static final String CENTRAL_TOKEN = "central-test-token";
    static final String ADMIN_TOKEN = "0123456789abcdef0123456789abcdef01234567";
    static final String PUBLISHER_TOKEN = "1".repeat(40);
    static final String READ_TOKEN = "2".repeat(40);
    static final String ADDRESS = "https://forge.example.org/acme/code.git";
    final Path root;
    ProjectFiles files;
    ProjectRuntime runtime;
    final ProjectRecords records;
    final List<List<String>> commands = new ArrayList<>();
    final List<Map<String, String>> environments = new ArrayList<>();
    final List<Duration> timeouts = new ArrayList<>();
    final List<Call> calls = new CopyOnWriteArrayList<>();
    final Set<String> organizations = ConcurrentHashMap.newKeySet();
    final Set<String> users = ConcurrentHashMap.newKeySet();
    final Map<Long, Map<String, Object>> teams = new ConcurrentHashMap<>();
    final Map<String, Object> secrets = new ConcurrentHashMap<>();
    final Map<String, Object> variables = new ConcurrentHashMap<>();
    final Map<String, Map<String, Object>> repositories = new ConcurrentHashMap<>();
    final Map<String, List<Object>> packages = new ConcurrentHashMap<>();
    final List<Map<String, Object>> centralKeys = new CopyOnWriteArrayList<>();
    final List<String> centralCalls = new CopyOnWriteArrayList<>();
    private static final String ADMIN_TOKENS = "/admin/users/porelo-admin/tokens";
    final Map<Long, String> adminTokens = new java.util.concurrent.ConcurrentSkipListMap<>();
    private long nextToken = 1;
    final Map<Long, String> centralOwners = new ConcurrentHashMap<>();
    long nextKeyId = 100;
    RuntimeException centralFailure;
    RuntimeException addFailure;
    UnaryOperator<CentralForge> centralSession = api -> api;
    boolean unknownAdd;
    boolean unknownRemove;
    boolean applyUnknown = true;
    Consumer<Boolean> adding = readOnly -> {};
    final Map<String, Reply> replies = new ConcurrentHashMap<>();
    final Map<String, List<List<Object>>> pages = new ConcurrentHashMap<>();
    final Map<String, Object> protectedBranches = new ConcurrentHashMap<>();
    final Map<String, Object> mergeStyle = new ConcurrentHashMap<>();
    boolean unavailable;
    boolean realKeygen;
    boolean realSocket;
    Path socketOverride;
    boolean rejectInterruptedRequests;
    int umask = -1;
    HostProject.Locking locking = ProjectLock::acquire;
    Consumer<Call> beforeCall = call -> {};

    /** Answers a request in place of the fixture's own forge, or null to leave it to that one. */
    Function<Call, Reply> forge = this::landingReply;

    Function<List<String>, HostPrograms.Result> program = this::landingProgram;

    /**
     * Central and this host's forge as real git repositories, by name. The first landing of a name
     * makes them.
     */
    final Map<String, LandingForge> landings = new TreeMap<>();

    /** What this host's forge holds or held: every landing's repository, of every project. */
    final List<LandingForge> forgeHolds = new ArrayList<>();

    /** The addresses repositories left, each with the id of the one it redirects to. */
    final Map<String, Long> left = new TreeMap<>();

    /** The id the forge gave last; it gives none twice. */
    long lastRepository = 100;

    /** The administrator's tokens of every landing, by the id the forge gave them. */
    final Map<Long, String> landingTokens = new TreeMap<>();

    long lastToken;

    /** What happens at each question to central's API. */
    Runnable onCentral = () -> {};

    /** The port this host's forge answers git on, as its settings name it. */
    int gitPort = 3012;

    String home = "/home/forge";
    String uid = "1234";
    String localCommits = "a".repeat(40) + "\n";
    String centralCommits = localCommits;
    String centralMain = "a".repeat(40);
    String localMain = centralMain;
    int ancestor = 0;
    int behind = 1;
    String ahead = "3\n";
    int gitFailure;
    int pushFailure;
    String pushError = "";
    String pushInput;
    long teamId = 1;
    boolean holdDeployKey;
    String gitError = "";

    record Call(String method, String path, Object body) {}

    record Reply(int status, Object body) {}

    record Answer(int code, String out, String err) {}

    ProjectFixture(Path root) throws Exception {
        this.root = root;
        files = new ProjectFiles(root, (int) Files.getAttribute(root, "unix:uid"));
        records = new ProjectRecords(files);
        directories(
                "/etc/porelo-host/people",
                "/etc/porelo-host/organization/read",
                "/etc/porelo-host/forge",
                "/run/user/1234/porelo-forge",
                "/tmp",
                "/usr/sbin");
        write("/etc/porelo-host/forge.conf", "account=forge\nhost=build-host\ngit_port=3012\n");
        write("/etc/porelo-host/people/alice.conf", person("member=host-admin\n", false, false));
        write("/etc/porelo-host/people/bob.conf", person("member=host-admin\n", false, false));
        write(
                "/etc/porelo-host/organization/applied.json",
                "{\"projects\":[{\"project\":\"alpha\",\"members\":[{\"login\":\"alice\",\"role\":\"admin\"}]},{\"project\":\"beta\",\"members\":[{\"login\":\"bob\",\"role\":\"admin\"}]}],\"revoked\":[]}");
        write(
                "/etc/porelo-host/organization/organization.yml",
                "adapter: git\nsettings:\n  repository: git@forge.example.org:acme/organization.git\n");
        write("/etc/porelo-host/organization/known_hosts", "fixture-host-key\n");
        write(
                "/etc/porelo-host/forge/organization.json",
                "{\"variables\":{\"PROJECT\":\"{project}\"},\"placeholder_secrets\":[\"JF_ACCESS_TOKEN\"]}");
        write("/usr/sbin/porelo-host", "fixture only\n");
        users.addAll(List.of("alice", "bob"));
        runtime =
                new ProjectRuntime(
                        files,
                        this::command,
                        Path::of,
                        path -> true,
                        new ProjectRuntime.ForgeFactory() {
                            @Override
                            public LocalForge open(Path path, char[] token) {
                                assertThat(path)
                                        .as(
                                                "the local admin transport is bound to the forge's Unix socket")
                                        .isEqualTo(
                                                files.at("/run/user/1234/porelo-forge/http.sock"));
                                return realSocket
                                        // A short test socket fits the 108-byte limit; the
                                        // runtime
                                        // path is checked above.
                                        ? new LocalForge(
                                                socketOverride == null ? path : socketOverride,
                                                token)
                                        : TestForgeAdmin.create(
                                                token, ProjectFixture.this::localExchange);
                            }

                            @Override
                            public LocalForge unauthenticated(Path path) {
                                return TestForgeAdmin.create(
                                        ADMIN_TOKEN.toCharArray(),
                                        ProjectFixture.this::localExchange);
                            }
                        },
                        (argv, input, output, environment, timeout) -> {
                            final var result =
                                    command(argv, input.readAllBytes(), environment, timeout);
                            output.write(result.output().getBytes(StandardCharsets.UTF_8));
                            return new HostPrograms.Result(result.exitCode(), "");
                        });
        runtime = runtime.limited(org.fuin.porelo.wire.LimitFactors.parse("polling=0.1"));
    }

    TestForgeAdmin.Response localExchange(
            String method, String path, byte[] authorization, byte[] body) throws IOException {
        if (rejectInterruptedRequests && Thread.currentThread().isInterrupted()) {
            throw new IOException("interrupted transport");
        }
        if (unavailable) {
            throw new IOException("fixture socket unavailable");
        }
        if (path.equals("/version")) {
            assertThat(authorization).as("a presence probe needs no admin credential").isEmpty();
            calls.add(new Call(method, "/api/v1" + path, null));
            return responseBytes(
                    replies.getOrDefault(
                            "GET /api/v1/version", new Reply(200, Map.of("version", "fixture"))));
        }
        assertThat(new String(authorization, StandardCharsets.US_ASCII))
                .as("local administration uses only its admin token")
                .isEqualTo("token " + ADMIN_TOKEN);
        final Call call = new Call(method, "/api/v1" + path, parseBody(body));
        if (path.startsWith(ADMIN_TOKENS)) {
            final Reply own = forge.apply(call);
            return responseBytes(own != null ? own : adminTokens(call));
        }
        calls.add(call);
        beforeCall.accept(call);
        return responseBytes(response(call));
    }

    CentralForge central(char[] token) {
        final String supplied = new String(token);
        return new CentralForge(
                () -> {
                    assertThat(supplied)
                            .as("no local forge credential reaches central")
                            .isNotIn(ADMIN_TOKEN, PUBLISHER_TOKEN, READ_TOKEN);
                    if (!CENTRAL_TOKEN.equals(supplied)) {
                        throw new ForgeAdminRefused(ForgeAdminRefused.Reason.CREDENTIAL_REFUSED);
                    }
                    return new CentralForge.Admin() {
                        private List<Map<String, Object>> mine(ProjectAddress address) {
                            return centralKeys.stream()
                                    .filter(
                                            item ->
                                                    (address.owner() + "/" + address.repository())
                                                            .equals(
                                                                    centralOwners.getOrDefault(
                                                                            ((Number)
                                                                                            item
                                                                                                    .get(
                                                                                                            "id"))
                                                                                    .longValue(),
                                                                            "acme/code")))
                                    .toList();
                        }

                        @Override
                        public List<DeployKey> list(ProjectAddress address) {
                            onCentral.run();
                            centralCalls.add(
                                    "list " + address.owner() + "/" + address.repository());
                            if (centralFailure != null) throw centralFailure;
                            return mine(address).stream()
                                    .map(
                                            item ->
                                                    new DeployKey(
                                                            item.get("id").toString(),
                                                            (String) item.get("title"),
                                                            (String) item.get("key"),
                                                            Boolean.TRUE.equals(
                                                                    item.get("read_only"))))
                                    .toList();
                        }

                        @Override
                        public DeployKeyAdded add(
                                ProjectAddress address,
                                String title,
                                String key,
                                boolean readOnly) {
                            onCentral.run();
                            centralCalls.add("add " + address.owner() + "/" + address.repository());
                            adding.accept(readOnly);
                            if (addFailure != null) throw addFailure;
                            final long id = nextKeyId++;
                            if (!unknownAdd || applyUnknown) {
                                centralKeys.add(
                                        new LinkedHashMap<>(
                                                Map.of(
                                                        "id",
                                                        id,
                                                        "title",
                                                        title,
                                                        "key",
                                                        key,
                                                        "read_only",
                                                        readOnly)));
                                centralOwners.put(id, address.owner() + "/" + address.repository());
                            }
                            if (unknownAdd)
                                throw new ForgeAdminRefused(
                                        ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                            return new DeployKeyAdded(Long.toString(id), true);
                        }

                        @Override
                        public void remove(ProjectAddress address, String id) {
                            onCentral.run();
                            centralCalls.add(
                                    "remove "
                                            + address.owner()
                                            + "/"
                                            + address.repository()
                                            + " "
                                            + id);
                            if (!holdDeployKey && (!unknownRemove || applyUnknown)) {
                                centralKeys.removeIf(
                                        item ->
                                                id.equals(item.get("id").toString())
                                                        && mine(address).contains(item));
                            }
                            if (unknownRemove)
                                throw new ForgeAdminRefused(
                                        ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                        }
                    };
                });
    }

    private static TestForgeAdmin.Response responseBytes(Reply reply) {
        return new TestForgeAdmin.Response(
                reply.status,
                reply.body == null
                        ? new byte[0]
                        : Json.write(reply.body).getBytes(StandardCharsets.UTF_8));
    }

    /** The administrator's tokens on the forge, which a verb makes and must take away again. */
    private Reply adminTokens(Call call) {
        if (call.method().equals("DELETE")) {
            adminTokens.remove(
                    Long.valueOf(call.path().substring(call.path().lastIndexOf('/') + 1)));
            return new Reply(204, null);
        }
        return new Reply(
                200,
                call.path().endsWith("page=1")
                        ? adminTokens.entrySet().stream()
                                .map(each -> Map.of("id", each.getKey(), "name", each.getValue()))
                                .toList()
                        : List.of());
    }

    private HostPrograms.Result command(
            List<String> argv, byte[] input, Map<String, String> env, Duration timeout)
            throws IOException {
        onDisk(files, argv, env);
        commands.add(List.copyOf(argv));
        environments.add(Map.copyOf(env));
        timeouts.add(timeout);
        if (argv.contains("for-each-ref") && argv.get(1).startsWith("--git-dir=/")) {
            final Path copy = Path.of(argv.get(1).substring("--git-dir=".length()));
            // This fixture only pretends to make most clones.
            return Files.exists(copy.resolve("HEAD"))
                    ? new HostPrograms(timeout, 1024 * 1024, Path::of).run(argv, input, env)
                    : new HostPrograms.Result(0, "");
        }
        final HostPrograms.Result custom = program.apply(argv);
        if (custom != null) {
            return custom;
        }
        if (argv.getFirst().equals("/usr/bin/id")) {
            return new HostPrograms.Result(0, uid + "\n");
        }
        if (argv.getFirst().equals("/usr/bin/getent")) {
            return new HostPrograms.Result(0, "forge:x:1234:1234::" + home + ":/bin/false\n");
        }
        if (argv.contains("generate-access-token")) {
            final String scope = argv.get(argv.indexOf("--scopes") + 1);
            if (argv.contains("porelo-admin")) {
                adminTokens.put(nextToken++, argv.get(argv.indexOf("--token-name") + 1));
            }
            return new HostPrograms.Result(
                    0,
                    scope.equals("write:package")
                            ? PUBLISHER_TOKEN
                            : scope.equals("read:package") ? READ_TOKEN : ADMIN_TOKEN);
        }
        if (argv.contains("create") && argv.contains("--username")) {
            users.add(argv.get(argv.indexOf("--username") + 1));
            return new HostPrograms.Result(0, "discarded-random-password");
        }
        if (argv.getFirst().endsWith("/porelo-host") && argv.contains("check-central")) {
            pushInput = new String(input, StandardCharsets.UTF_8);
            return new HostPrograms.Result(pushFailure, "", pushError);
        }
        if (argv.getFirst().equals("/usr/bin/ssh-keygen")) {
            if (realKeygen) {
                return new HostPrograms(timeout, 1024 * 1024, Path::of).run(argv, input, env);
            }
            final Path path = Path.of(argv.getLast());
            if (argv.contains("-y")) {
                return new HostPrograms.Result(
                        gitFailure, gitFailure == 0 ? KEY : "private bytes must not escape");
            }
            Files.writeString(path, "fixture private material");
            mode(path, 0600);
            Files.writeString(Path.of(path + ".pub"), KEY + "\n");
            mode(Path.of(path + ".pub"), 0644);
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("ls-remote")) {
            return new HostPrograms.Result(
                    gitFailure, centralMain == null ? "" : centralMain + "\trefs/heads/main\n");
        }
        if (argv.contains("clone")) {
            if (gitFailure != 0) {
                return new HostPrograms.Result(gitFailure, gitError);
            }
            if (umask >= 0) {
                assertThat(
                                (int)
                                                Files.getAttribute(
                                                        Path.of(argv.getLast()).getParent(),
                                                        "unix:mode")
                                        & 0777)
                        .as(
                                "the mirror scratch directory is usable and private under the caller's umask")
                        .isEqualTo(0700);
                final HostPrograms programs = new HostPrograms(timeout, 65536, Path::of);
                final Path source = root.resolve("source.git");
                final var initialized =
                        programs.run(
                                List.of(
                                        "/usr/bin/sh",
                                        "-c",
                                        "umask 077; exec \"$@\"",
                                        "fixture",
                                        "/usr/bin/git",
                                        "init",
                                        "--bare",
                                        source.toString()),
                                input,
                                env);
                assertThat(initialized.exitCode())
                        .as("the source is a local fixture, with no network")
                        .isZero();
                final List<String> clone = new ArrayList<>(argv);
                clone.set(clone.size() - 2, source.toString());
                return programs.run(clone, input, env);
            }
            Files.createDirectory(Path.of(argv.getLast()));
            mode(Path.of(argv.getLast()), 0700);
            return new HostPrograms.Result(0, "");
        }
        if (argv.getFirst().equals("/usr/bin/git") && argv.contains("rev-list")) {
            return new HostPrograms.Result(gitFailure, centralCommits);
        }
        if (argv.contains("rev-list") && argv.contains("--all")) {
            return new HostPrograms.Result(0, localCommits);
        }
        if (argv.contains("flush-queues")) {
            return new HostPrograms.Result(0, "Flushed\n");
        }
        if (argv.stream().anyMatch(argument -> argument.contains("receive-pack"))) {
            return new HostPrograms.Result(0, "none\n");
        }
        if (argv.contains("rev-parse")) {
            return new HostPrograms.Result(
                    localMain == null ? 1 : 0, localMain == null ? "" : localMain + "\n");
        }
        if (argv.contains("merge-base")) {
            return new HostPrograms.Result(
                    argv.get(argv.indexOf("--is-ancestor") + 1).equals("refs/heads/main")
                            ? behind
                            : ancestor,
                    "");
        }
        if (argv.contains("--count")) {
            return new HostPrograms.Result(0, ahead);
        }
        if (argv.contains("test")) {
            return new HostPrograms.Result(repositories.isEmpty() ? 1 : 0, "");
        }
        if (argv.contains("ls")) {
            return new HostPrograms.Result(
                    0,
                    repositories.keySet().stream()
                            .map(name -> name.substring(name.indexOf('/') + 1) + ".git\n")
                            .sorted()
                            .collect(java.util.stream.Collectors.joining()));
        }
        throw new IOException("Unexpected fixture command");
    }

    /** Lets one file of a fetch from central take so many bytes, far below the smallest setting. */
    void fetchBound(long bytes) {
        final HostLimits limits = runtime.host();
        runtime =
                runtime.limited(
                        new HostLimits(
                                limits.factors(),
                                limits.certificateDays(),
                                limits.lentTokenDays(),
                                bytes));
    }

    /** A refusal of a fetch that met its bound names the repository, the size and the key. */
    static void endedAtItsBound(String said, String repository, String size) {
        assertThat(said)
                .as("the administrator sees what ended and where its size is set")
                .contains(
                        "the fetch of " + repository + " from the central forge",
                        size,
                        "fetch_gigabytes",
                        "/etc/porelo-host/host.yml");
    }

    /** A refusal of a repository with more refs than a host takes names it and their number. */
    static void tooManyRefs(Answer answer, String repository) {
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(answer.err())
                .as("the administrator sees what was refused and why")
                .contains(repository, "more than 500000 refs");
    }

    Answer run(String action, String... args) {
        return runInput(action, "", args);
    }

    /** The arming of a landed repository, which only a landing may ask for. */
    ProjectLanding.Arming arming =
            (from, place, objects) ->
                    landings.values().stream()
                            .filter(each -> each.lands(place))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("nothing lands here"))
                            .arm(from, place, objects);

    /** Gives central and this host's forge real git repositories of these names from now on. */
    void landings(String... names) throws Exception {
        for (String name : names) {
            landings.put(name, new LandingForge(this, name, gitPort));
        }
    }

    /** Whether a command belongs to a landing, or works on what one has made. */
    static boolean landing(List<String> argv) {
        return argv.contains("for-each-ref")
                || argv.contains("flush-queues")
                || argv.stream()
                        .anyMatch(
                                argument ->
                                        argument.contains("porelo-project-landing-")
                                                || argument.startsWith(
                                                        "porelo-host-landing-push-"));
    }

    private HostPrograms.Result landingProgram(List<String> argv) {
        if (!landing(argv)) return null;
        if (argv.contains("clone")) {
            final String address = argv.get(argv.size() - 2);
            final String name =
                    address.substring(address.lastIndexOf('/') + 1, address.length() - 4);
            if (!landings.containsKey(name)) {
                try {
                    landings(name);
                } catch (Exception ex) {
                    throw new AssertionError(ex);
                }
            }
        }
        return LandingForge.programs(landings.values(), argv);
    }

    private Reply landingReply(Call call) {
        final String path = call.path().split("\\?", 2)[0];
        if (replies.containsKey(call.method() + " " + path.substring("/api/v1".length()))) {
            return null;
        }
        for (var each : landings.entrySet()) {
            final String held = "alpha/" + each.getKey();
            if (!each.getValue().membersReach()
                    && repositories.containsKey(held)
                    && path.startsWith("/api/v1/repos/" + held)) continue;
            final Reply answer = each.getValue().reply(call);
            if (answer == null) continue;
            final var repository = each.getValue().repository;
            if (each.getValue().membersReach()) repositories.put(held, repository);
            else repositories.remove(held);
            if (!call.method().equals("GET") || !path.endsWith("/branch_protections")) {
                return answer;
            }
            // The landing asks for main's rule alone, the follow for every rule.
            final boolean shown =
                    answer.status() == 200
                            && (!call.path().contains("page=") || call.path().endsWith("page=1"));
            return new Reply(200, shown ? List.of(answer.body()) : List.of());
        }
        return null;
    }

    HostProject project() {
        return new HostProject(
                files,
                runtime,
                (origin, token) -> centralSession.apply(central(token)),
                locking,
                arming);
    }

    Answer runInput(String action, String input, String... args) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final HostProject host = project();
        final int code =
                host.run(
                        action,
                        List.of(args),
                        new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                        new PrintWriter(out),
                        new PrintWriter(err));
        for (String secret :
                List.of(
                        ADMIN_TOKEN,
                        PUBLISHER_TOKEN,
                        READ_TOKEN,
                        CENTRAL_TOKEN,
                        "discarded-random-password")) {
            assertThat(out + err.toString())
                    .as("diagnostics contain no credential")
                    .doesNotContain(secret);
            assertThat(commands.toString())
                    .as("argv contains no credential")
                    .doesNotContain(secret);
            assertThat(environments.toString())
                    .as("environment contains no credential")
                    .doesNotContain(secret);
        }
        return new Answer(code, out.toString(), err.toString());
    }

    void add() {
        assertThat(run("add", "alpha", "alice", "--signed-by", KEY))
                .as("fixture registration succeeds")
                .extracting(Answer::code, Answer::err)
                .containsExactly(0, "");
    }

    Answer off(String token) {
        return runInput(
                "take-off",
                Json.write(ProjectRecords.object("repository", "code", "token", token)),
                "alpha");
    }

    Path manifest() {
        return files.etc.resolve("organization/read/projects/alpha/repositories.json");
    }

    Path keyPath() {
        return manifest().getParent().resolve("code");
    }

    void readKeys() throws IOException {
        directories("/etc/porelo-host/organization/read/projects/alpha");
        write(
                "/etc/porelo-host/organization/read/projects/alpha/repositories.json",
                "[{\"name\":\"code\",\"address\":\""
                        + ADDRESS
                        + "\",\"key_id\":1,\"title\":\"porelo host build-host project alpha\"}]\n");
        write("/etc/porelo-host/organization/read/projects/alpha/code", "fixture private material");
        write("/etc/porelo-host/organization/read/projects/alpha/code.pub", KEY + "\n");
        repositories.put(
                "alpha/code", new LinkedHashMap<>(Map.of("name", "code", "original_url", ADDRESS)));
        centralKeys.add(
                new LinkedHashMap<>(
                        Map.of(
                                "id",
                                1L,
                                "title",
                                "porelo host build-host project alpha",
                                "key",
                                KEY,
                                "read_only",
                                true)));
    }

    void write(String absolute, String text) throws IOException {
        Files.writeString(files.at(absolute), text);
        mode(files.at(absolute), 0600);
    }

    /** No copy of central's repository stays, on disk or in memory. */
    static void nothingFetchedStays(ProjectFiles files) {
        for (String place : List.of("/tmp", ProjectScratch.PARENT)) {
            if (Files.exists(files.at(place))) {
                assertThat(files.at(place)).isEmptyDirectory();
            }
        }
    }

    /** What makes a git that handles a repository's objects fit the follow's bound of memory. */
    private static final String SMALL =
            "-c, pack.threads=1, -c, core.bigFileThreshold=1m, -c, core.deltaBaseCacheLimit=16m,"
                    + " -c, pack.windowMemory=32m";

    /** Each of these brings, indexes, sends or bundles a whole repository. */
    private static final List<String> WHOLE = List.of("clone", "fetch", "push", "bundle");

    /** No command gets a path in {@code /tmp}, which lies in memory on a host. */
    static void onDisk(ProjectFiles files, List<String> argv, Map<String, String> environment) {
        assertThat(argv + " " + environment)
                .as("what is fetched from central lies on disk")
                .doesNotContain(files.at("/tmp") + "/porelo-", files.at("/run") + "/porelo-host-");
        if (argv.contains("prlimit") || argv.toString().contains("/prlimit")) {
            assertThat(environment.get("TMPDIR"))
                    .as("git's own temporary files too")
                    .startsWith(files.at(ProjectScratch.PARENT).toString());
        }
        if (argv.stream().anyMatch(each -> each.matches("(/usr/bin/)?git"))
                && argv.stream().anyMatch(WHOLE::contains)) {
            assertThat(argv.toString()).as("git keeps to little memory").contains(SMALL);
        }
        if (Files.exists(files.at("/tmp"))) {
            assertThat(files.at("/tmp")).as("nor is it passed on from there").isEmptyDirectory();
        }
    }

    void directories(String... paths) throws IOException {
        for (String path : paths) {
            Path next = root;
            for (String part : path.substring(1).split("/")) {
                next = next.resolve(part);
                if (!Files.exists(next)) {
                    Files.createDirectory(next);
                    mode(next, 0700);
                }
            }
        }
    }

    static void mode(Path path, int mode) throws IOException {
        Files.setAttribute(path, "unix:mode", mode);
    }

    static String person(String members, boolean locked, boolean pending) {
        return members
                + "locked="
                + locked
                + "\nssh="
                + KEY
                + "\nexpires=2999-01-01\n"
                + (pending ? "lock=pending\n" : "");
    }

    void noMutation() {
        assertThat(calls)
                .as("a refusal performs no forge mutation")
                .allMatch(call -> call.method.equals("GET"));
    }

    /**
     * A refusal after the repositories were closed: each is open again and nothing else changed.
     */
    void onlyClosedForAWhile() {
        assertThat(calls)
                .as("a refusal closes, opens and changes nothing else")
                .allMatch(
                        call ->
                                call.method.equals("GET")
                                        || call.method.equals("PATCH")
                                                && ((Map<?, ?>) call.body)
                                                        .keySet()
                                                        .equals(Set.of("archived")))
                .anyMatch(call -> call.method.equals("PATCH"));
        assertThat(repositories.values())
                .as("every repository takes pushes again")
                .allMatch(repository -> Boolean.FALSE.equals(repository.get("archived")));
    }

    void noCommands() {
        assertThat(commands).as("local refusal precedes any account or token command").isEmpty();
    }

    void clear() {
        calls.clear();
        commands.clear();
        environments.clear();
        timeouts.clear();
    }

    private final Map<String, Long> repositoryIds = new ConcurrentHashMap<>();
    private long nextRepositoryId = 1;

    /** The forge's id of a repository, which no later one of that name gets again. */
    synchronized long id(String name) {
        return repositoryIds.computeIfAbsent(name, key -> nextRepositoryId++);
    }

    private Map<String, Object> shown(String name) {
        final Map<String, Object> shown = copy(repositories.get(name));
        shown.putIfAbsent("id", id(name));
        return shown;
    }

    private synchronized Reply response(Call call) {
        final String method = call.method;
        final Reply own = forge.apply(call);
        if (own != null) {
            return own;
        }
        final String raw = call.path.substring("/api/v1".length());
        final String path = raw.split("\\?", 2)[0];
        final String override = method + " " + path;
        if (replies.containsKey(override)) {
            return replies.get(override);
        }
        if (method.equals("GET") && pages.containsKey(path)) {
            final int page = Integer.parseInt(raw.substring(raw.lastIndexOf("page=") + 5));
            final List<List<Object>> list = pages.get(path);
            return new Reply(200, list.get(Math.min(page - 1, list.size() - 1)));
        }
        if (method.equals("GET") && raw.contains("page=") && !raw.endsWith("page=1")) {
            return new Reply(200, List.of());
        }
        final String[] parts = path.substring(1).split("/");
        if (method.equals("POST") && path.equals("/admin/users/porelo-admin/orgs")) {
            final String project = (String) ((Map<?, ?>) call.body).get("username");
            organizations.add(project);
            teams.put(
                    teamId++,
                    new LinkedHashMap<>(
                            Map.of(
                                    "name",
                                    "Owners",
                                    "id",
                                    teamId - 1,
                                    "org",
                                    project,
                                    "members",
                                    new ArrayList<>(List.of("porelo-admin")))));
            return new Reply(201, Map.of("username", project));
        }
        if (parts[0].equals("teams") && method.equals("PUT")) {
            ((List<String>) teams.get(Long.parseLong(parts[1])).get("members")).add(parts[3]);
            return new Reply(204, null);
        }
        if (parts[0].equals("orgs") && parts.length >= 3) {
            final String project = parts[1];
            if (parts[2].equals("teams")) {
                if (method.equals("GET")) {
                    return new Reply(
                            200,
                            teams.values().stream()
                                    .filter(team -> project.equals(team.get("org")))
                                    .sorted(Comparator.comparing(team -> (Long) team.get("id")))
                                    .toList());
                }
                final Map<String, Object> team = copy((Map<?, ?>) call.body);
                team.put("org", project);
                team.put("id", teamId++);
                team.put("members", new ArrayList<String>());
                teams.put((Long) team.get("id"), team);
                return new Reply(201, team);
            }
            if (parts[2].equals("repos")) {
                return new Reply(
                        200,
                        repositories.entrySet().stream()
                                .filter(entry -> entry.getKey().startsWith(project + "/"))
                                .map(Map.Entry::getValue)
                                .toList());
            }
            if (parts[2].equals("actions")) {
                if (parts[3].equals("secrets")) {
                    if (method.equals("GET")) {
                        return new Reply(
                                200,
                                secrets.keySet().stream()
                                        .filter(key -> key.startsWith(project + "/"))
                                        .sorted()
                                        .map(
                                                key ->
                                                        Map.of(
                                                                "name",
                                                                key.substring(
                                                                        project.length() + 1)))
                                        .toList());
                    }
                    if (method.equals("DELETE")) {
                        secrets.remove(project + "/" + parts[4]);
                        return new Reply(204, null);
                    }
                    secrets.put(project + "/" + parts[4], ((Map<?, ?>) call.body).get("data"));
                    return new Reply(204, null);
                }
                variables.put(project + "/" + parts[4], ((Map<?, ?>) call.body).get("value"));
                return new Reply(201, null);
            }
        }
        if (parts[0].equals("orgs")) {
            if (method.equals("GET")) {
                return new Reply(
                        organizations.contains(parts[1]) ? 200 : 404,
                        organizations.contains(parts[1]) ? Map.of("username", parts[1]) : null);
            }
            organizations.remove(parts[1]);
            teams.values().removeIf(team -> parts[1].equals(team.get("org")));
            return new Reply(204, null);
        }
        if (parts[0].equals("users")) {
            return new Reply(
                    users.contains(parts[1]) ? 200 : 404,
                    users.contains(parts[1]) ? Map.of() : null);
        }
        if (parts[0].equals("admin") && method.equals("DELETE")) {
            users.remove(parts[2]);
            return new Reply(204, null);
        }
        if (parts[0].equals("packages")) {
            if (method.equals("GET")) {
                return new Reply(200, packages.getOrDefault(parts[1], List.of()));
            }
            packages.put(parts[1], new ArrayList<>());
            return new Reply(204, null);
        }
        if (parts[0].equals("repos")) {
            final String name = parts[1] + "/" + parts[2];
            if (parts.length > 3) {
                if (method.equals("GET")) {
                    return new Reply(
                            protectedBranches.containsKey(name) ? 200 : 404,
                            protectedBranches.get(name));
                }
                if (Boolean.TRUE.equals(repositories.get(name).get("archived"))) {
                    return new Reply(423, Map.of());
                }
                protectedBranches.put(name, call.body);
                return new Reply(201, call.body);
            }
            if (method.equals("GET")) {
                return new Reply(
                        repositories.containsKey(name) ? 200 : 404,
                        repositories.containsKey(name) ? shown(name) : null);
            }
            if (method.equals("DELETE")) {
                repositories.remove(name);
                repositoryIds.remove(name);
                return new Reply(204, null);
            }
            if (((Map<?, ?>) call.body).get("archived") instanceof Boolean archived) {
                if (!repositories.containsKey(name)) {
                    return new Reply(404, null);
                }
                final Map<String, Object> held = copy(repositories.get(name));
                held.put("archived", archived);
                repositories.put(name, held);
                return new Reply(200, shown(name));
            }
            mergeStyle.put(name, call.body);
            return new Reply(200, call.body);
        }
        throw new AssertionError("Unhandled fixture route " + method + " " + path);
    }

    static Object parseBody(byte[] bytes) {
        return bytes.length == 0
                ? null
                : Json.parseExact(new String(bytes, StandardCharsets.UTF_8));
    }

    static Map<String, Object> copy(Map<?, ?> map) {
        final Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((key, value) -> copy.put((String) key, value));
        return copy;
    }

    private static String key() {
        final byte[] bytes = new byte[51];
        final byte[] header =
                new byte[] {
                    0, 0, 0, 11, 's', 's', 'h', '-', 'e', 'd', '2', '5', '5', '1', '9', 0, 0, 0, 32
                };
        System.arraycopy(header, 0, bytes, 0, 19);
        for (int i = 0; i < 32; i++) {
            bytes[i + 19] = (byte) i;
        }
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(bytes);
    }

    @Override
    public void close() {}
}
