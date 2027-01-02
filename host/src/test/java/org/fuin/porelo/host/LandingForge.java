package org.fuin.porelo.host;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.host.ProjectFixture.Call;
import org.fuin.porelo.host.ProjectFixture.Reply;

/**
 * Central and the local forge as two real bare repositories behind the project fixture. The local
 * one refuses what Forgejo refuses: a push to a main whose rule does not let the pusher in, a push
 * with a token it does not hold, and a second repository of one name.
 */
final class LandingForge implements ProjectLanding.Arming {
    static final String PUSH_TOKEN = "3".repeat(40);
    private static final String TOKENS = "/api/v1/admin/users/porelo-admin/tokens";

    final ProjectFixture host;
    private final String name;
    private final String address;
    private final String route;
    final Path central;
    final Path local;
    final FeatureLocks features;
    final Map<Long, String> tokens = new TreeMap<>();
    final List<String> tokensMade = new ArrayList<>();

    /** What reached central or changes the local forge, in order. */
    final List<String> acts = new ArrayList<>();

    Map<String, Object> repository;
    Map<String, Object> rule;
    int runs;

    /** Whether the forge still has to look at a push, by the Actions setting of that moment. */
    private boolean queued;

    HostPrograms.Result centralAnswer;
    Consumer<String> onAct = act -> {};

    /** The act the local forge fails. */
    String refused = "";

    /** The objects the repository was armed with, or null while it is not. */
    @org.jspecify.annotations.Nullable List<String> armed;

    private long nextToken = 1;

    /** The act after which the run is ended as by a signal, or none. */
    String endsAfter = "";

    private boolean ended;

    /** The end of a run by a signal: whatever it still does reaches neither forge nor central. */
    static final class Ended extends Error {}

    /** Lets another run begin, which finds only what the ended one left. */
    void nextRun() {
        ended = false;
        endsAfter = "";
        acts.clear();
        // An ended run cannot take its tokens back; what the next one leaves is its own.
        tokens.clear();
    }

    /** An exchange with a repository, which a file can fail. */
    private interface Exchange<T> {
        T run() throws IOException;
    }

    private <T> T alive(Exchange<T> exchange) {
        if (ended) {
            throw new Ended();
        }
        final int before = acts.size();
        final T answer;
        try {
            answer = exchange.run();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        if (acts.subList(before, acts.size()).contains(endsAfter)) {
            ended = true;
            throw new Ended();
        }
        return answer;
    }

    LandingForge(ProjectFixture host) throws Exception {
        this(host, "code", 3012);
        host.write(
                "/etc/porelo-host/forge.conf", "account=forge\nhost=build-host\ngit_port=3012\n");
        host.add();
        host.readKeys();
        host.repositories.clear();
        host.forge = this::reply;
        host.program = this::program;
        host.arming = this;
        host.clear();
    }

    /** One more repository of project alpha, on a host its caller has set up. */
    LandingForge(ProjectFixture host, String name, int port) throws Exception {
        this.host = host;
        this.name = name;
        address = "http://127.0.0.1:" + port + "/alpha/" + name + ".git";
        route = "/api/v1/repos/alpha/" + name;
        central = host.root.resolve("central-" + name + ".git");
        local = host.root.resolve("local-" + name + ".git");
        host.directories("/run/porelo-features");
        host.write("/run/porelo-features/forge.lock", "");
        features = FeatureLocks.at(host.files.at("/run/porelo-features"));
        Files.createDirectory(central);
        ProjectTestGit.git(central, "init", "--bare", "-q", "-b", "main");
        final String first = HostProjectCentralCheckTest.commit(central, "refs/heads/main", null);
        HostProjectCentralCheckTest.commit(central, "refs/heads/task/one", first);
        ProjectTestGit.git(central, "tag", "-a", "-m", "release", "v1", first);
        HostProjectCentralCheckTest.commit(central, "refs/pull/1/head", first);
        HostProjectCentralCheckTest.commit(central, "refs/notes/commits", null);
    }

    /** Every ref of a repository with its object, as git lists them. */
    static String refs(Path path) throws IOException {
        return ProjectTestGit.git(path, "for-each-ref", "--format=%(objectname) %(refname)");
    }

    /** The branches and tags central holds, which is all that may land. */
    String wanted() throws IOException {
        return ProjectTestGit.git(
                central,
                "for-each-ref",
                "--format=%(objectname) %(refname)",
                "refs/heads",
                "refs/tags");
    }

    Path record() {
        return host.manifest().resolveSibling(".landing-" + ProjectReadKeys.lower(name));
    }

    /** Leaves what a landing that died left: its record and a repository holding some refs. */
    void unfinished(String recorded, String... refspecs) throws IOException {
        make();
        rule = new LinkedHashMap<>(ProjectMigration.rule());
        rule.put("enable_push", true);
        rule.put("enable_push_whitelist", true);
        rule.put("push_whitelist_usernames", List.of("porelo-admin"));
        repository.put("has_actions", false);
        if (refspecs.length > 0) {
            final List<String> push = new ArrayList<>(List.of("push", "-q", local.toString()));
            push.addAll(List.of(refspecs));
            ProjectTestGit.git(central, push.toArray(String[]::new));
        }
        Files.writeString(record(), recorded + "\n");
        ProjectFixture.mode(record(), 0600);
    }

    /** The bare repository the forge makes: empty, its Actions on and main without a rule. */
    void make() throws IOException {
        Files.createDirectory(local);
        ProjectTestGit.git(local, "init", "--bare", "-q", "-b", "main");
        repository =
                new LinkedHashMap<>(Map.of("name", name, "original_url", "", "has_actions", true));
    }

    /** Takes the repository from the forge with everything that stands at it. */
    void lose() throws IOException {
        if (repository != null) {
            host.files.removeTree(local);
        }
        repository = null;
        rule = null;
        armed = null;
    }

    boolean names(String repository) {
        return name.equalsIgnoreCase(repository);
    }

    @Override
    public boolean armed(String project, String repository) {
        return alive(() -> armed != null);
    }

    @Override
    public void arm(
            String account,
            String project,
            String repository,
            java.util.Collection<String> objects) {
        alive(
                () -> {
                    act("arm");
                    if (refused.equals("arm")) {
                        throw new HostRefusal(69, "the forge could not arm alpha/code");
                    }
                    armed = List.copyOf(objects);
                    return armed;
                });
    }

    private void act(String act) {
        acts.add(act);
        onAct.accept(act);
    }

    Reply reply(Call call) {
        return alive(() -> exchange(call));
    }

    private Reply exchange(Call call) throws IOException {
        final String path = call.path().split("\\?", 2)[0];
        if (path.equals(TOKENS)) {
            return new Reply(
                    200,
                    call.path().endsWith("page=1")
                            ? tokens.entrySet().stream()
                                    .map(
                                            each ->
                                                    Map.of(
                                                            "id",
                                                            each.getKey(),
                                                            "name",
                                                            each.getValue()))
                                    .toList()
                            : List.of());
        }
        if (path.startsWith(TOKENS + "/")) {
            tokens.remove(Long.valueOf(path.substring(TOKENS.length() + 1)));
            return new Reply(204, null);
        }
        final Map<String, Object> body =
                call.body() == null ? Map.of() : ProjectFixture.copy((Map<?, ?>) call.body());
        final boolean making =
                call.method().equals("POST")
                        && path.equals("/api/v1/orgs/alpha/repos")
                        && name.equals(body.get("name"));
        if (!making && !path.equals(route) && !path.startsWith(route + "/")) {
            return null;
        }
        if (!call.method().equals("GET")) {
            final String act = act(call, path, making, body);
            act(act);
            if (act.equals(refused)) {
                return new Reply(500, Map.of());
            }
            if (act.equals("actions true") && queued) {
                runs++;
            }
        }
        if (making) {
            if (repository != null) {
                return new Reply(409, Map.of());
            }
            make();
            return new Reply(201, repository);
        }
        if (repository == null) {
            return new Reply(404, null);
        }
        return path.equals(route) ? repository(call, body) : rule(call, body);
    }

    private String act(Call call, String path, boolean making, Map<String, Object> body) {
        if (making) {
            return "make";
        }
        if (!path.equals(route)) {
            return "rule " + body.get("enable_push");
        }
        if (call.method().equals("DELETE")) {
            return "delete";
        }
        return body.containsKey("has_actions") ? "actions " + body.get("has_actions") : "settings";
    }

    private Reply repository(Call call, Map<String, Object> body) throws IOException {
        if (call.method().equals("DELETE")) {
            lose();
            return new Reply(204, null);
        }
        repository.putAll(body);
        return new Reply(200, repository);
    }

    private Reply rule(Call call, Map<String, Object> body) {
        if (call.method().equals("GET")) {
            return new Reply(rule == null ? 404 : 200, rule);
        }
        if (rule == null) {
            rule = new LinkedHashMap<>();
            rule.put("enable_push_whitelist", false);
            rule.put("push_whitelist_usernames", List.of());
        }
        // A change keeps what it leaves out, so the whitelist's names stay with a closed rule.
        rule.putAll(body);
        if (Boolean.FALSE.equals(rule.get("enable_push"))) {
            rule.put("enable_push_whitelist", false);
        }
        return new Reply(call.method().equals("POST") ? 201 : 200, rule);
    }

    HostPrograms.Result program(List<String> argv) {
        return alive(() -> execute(argv));
    }

    private HostPrograms.Result execute(List<String> argv) throws IOException {
        if (argv.contains("generate-access-token")) {
            final String name = argv.get(argv.indexOf("--token-name") + 1);
            final String scopes = argv.get(argv.indexOf("--scopes") + 1);
            tokens.put(nextToken++, name);
            tokensMade.add(name + " " + scopes);
            return new HostPrograms.Result(
                    0, scopes.contains("write:admin") ? ProjectFixture.ADMIN_TOKEN : PUSH_TOKEN);
        }
        if (argv.contains("flush-queues")) {
            if (refused.equals("flush")) {
                return new HostPrograms.Result(1, "", "Flush queues timed out");
            }
            queued = false;
            return new HostPrograms.Result(0, "Flushed\n");
        }
        final String stored =
                "--git-dir=/var/lib/gitea/git/repositories/alpha/"
                        + ProjectReadKeys.lower(name)
                        + ".git";
        if (argv.contains(stored)) {
            if (repository == null) {
                return new HostPrograms.Result(128, "");
            }
            final List<String> inside =
                    new ArrayList<>(List.of("/usr/bin/git", "--git-dir=" + local));
            inside.addAll(argv.subList(argv.indexOf(stored) + 1, argv.size()));
            return real(inside);
        }
        if (argv.contains("clone") && argv.contains("--bare")) {
            act("fetch");
            return centralAnswer != null ? centralAnswer : real(argv);
        }
        if (argv.contains("push")) {
            act("push");
            return pushed(argv);
        }
        return argv.contains("/usr/bin/git") ? real(argv) : null;
    }

    private HostPrograms.Result pushed(List<String> argv) throws IOException {
        final var environment = host.environments.getLast();
        final String sent =
                new String(
                        Base64.getDecoder()
                                .decode(
                                        environment
                                                .getOrDefault("GIT_CONFIG_VALUE_0", "")
                                                .replace("Authorization: Basic ", "")),
                        StandardCharsets.UTF_8);
        if (!(features.take("forge") instanceof FeatureLocks.HeldBy)) {
            throw new AssertionError("the forge's token is sent while nobody holds its port");
        }
        if (!"false".equals(environment.get("GIT_CONFIG_VALUE_1"))) {
            throw new AssertionError("a redirect would carry the forge's token on");
        }
        if (!argv.contains("--atomic")
                || argv.contains("--force")
                || argv.contains("--mirror")
                || !argv.contains(address)) {
            throw new AssertionError("not the push that was asked for: " + argv);
        }
        if (repository == null
                || !sent.equals("porelo-admin:" + PUSH_TOKEN)
                || tokens.values().stream().noneMatch(name -> name.contains("landing-push"))) {
            return new HostPrograms.Result(128, "", "fatal: Authentication failed");
        }
        final boolean open =
                rule != null
                        && Boolean.TRUE.equals(rule.get("enable_push"))
                        && List.of("porelo-admin").equals(rule.get("push_whitelist_usernames"));
        if (!open || refused.equals("push")) {
            return new HostPrograms.Result(
                    1, "", "! [remote rejected] main -> main (pre-receive hook declined)");
        }
        if (!Boolean.FALSE.equals(repository.get("has_actions"))) {
            runs++;
        }
        queued = true;
        final var result = real(argv);
        act("pushed");
        return result;
    }

    private HostPrograms.Result real(List<String> argv) throws IOException {
        final List<String> mapped =
                argv.stream()
                        .map(
                                each ->
                                        each.equals(
                                                        "ssh://git@forge.example.org/acme/"
                                                                + name
                                                                + ".git")
                                                // A path alone would be linked, not sent.
                                                ? "file://" + central
                                                : each.equals(address) ? local.toString() : each)
                        .toList();
        return new HostPrograms(Duration.ofSeconds(60), 1024 * 1024, Path::of)
                .run(mapped, new byte[0], host.environments.getLast());
    }
}
