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
import java.util.function.Consumer;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.host.ProjectFixture.Call;
import org.fuin.porelo.host.ProjectFixture.Reply;

/**
 * Central and the local forge as two real bare repositories behind the project fixture. The local
 * one answers as Forgejo does: it refuses a push to a main whose rule does not let the pusher in, a
 * push with a token it does not hold and a second repository of one name, it gives each repository
 * an id that stays, and it redirects an address a repository left.
 *
 * <p>Each holds one repository of one project. Those of one host share its forge, so each answers
 * only for its own and for an address nobody has.
 */
final class LandingForge implements ProjectLanding.Arming {
    static final String PUSH_TOKEN = "3".repeat(40);
    static final String ADMIN = "porelo-admin";
    private static final String TOKENS = "/api/v1/admin/users/porelo-admin/tokens";
    private static final String STORE = "--git-dir=/var/lib/gitea/git/repositories/";

    final ProjectFixture host;
    private final String name;
    private final String project;
    private final String group;
    private final int port;
    final Path central;
    final Path local;
    final FeatureLocks features;
    final Map<Long, String> tokens;
    final List<String> tokensMade = new ArrayList<>();

    /** What reached central or changes the local forge, in order. */
    final List<String> acts = new ArrayList<>();

    Map<String, Object> repository;
    Map<String, Object> rule;
    int runs;

    /** Where the forge holds the repository: its owner, its name and the id it keeps. */
    String owner = "";

    String stands = "";
    long id;

    /** Whether the forge still has to look at a push, by the Actions setting of that moment. */
    private boolean queued;

    HostPrograms.Result centralAnswer;
    Consumer<String> onAct = act -> {};

    /** The act the local forge fails. */
    String refused = "";

    /** The objects the repository was armed with, or null while it is not. */
    @org.jspecify.annotations.Nullable List<String> armed;

    /** The act after which the run is ended as by a signal, or none. */
    String endsAfter = "";

    /** The exchange at which the run is ended as by a signal, counted from 1, or none. */
    int endsAt;

    /** Whether that exchange still happened, so only its answer never came. */
    boolean endHappens;

    /** The exchanges of this run. */
    int exchanges;

    /** What a member or another run does between two exchanges. */
    Runnable between = () -> {};

    private boolean ended;

    /** The end of a run by a signal: whatever it still does reaches neither forge nor central. */
    static final class Ended extends Error {}

    /** Lets another run begin, which finds only what the ended one left. */
    void nextRun() {
        ended = false;
        endsAfter = "";
        endsAt = 0;
        exchanges = 0;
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
        exchanges++;
        if (exchanges == endsAt && !endHappens) {
            ended = true;
            throw new Ended();
        }
        between.run();
        final int before = acts.size();
        final T answer;
        try {
            answer = exchange.run();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        if (exchanges == endsAt || acts.subList(before, acts.size()).contains(endsAfter)) {
            ended = true;
            throw new Ended();
        }
        return answer;
    }

    LandingForge(ProjectFixture host) throws Exception {
        this(host, "alpha", "acme", "code", 3012);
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
        this(host, "alpha", "acme", name, port);
    }

    /** A repository of any project, which central holds in a group. */
    LandingForge(ProjectFixture host, String project, String group, String name, int port)
            throws Exception {
        this.host = host;
        this.project = project;
        this.group = group;
        this.name = name;
        this.port = port;
        final String folder = group.equals("acme") ? name : group + "-" + name;
        host.forgeHolds.add(this);
        tokens = host.landingTokens;
        central = host.root.resolve("central-" + folder + ".git");
        local = host.root.resolve("local-" + folder + ".git");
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

    /** Has the host ask several landings' repositories, each for its own. */
    static void share(ProjectFixture host, LandingForge... all) {
        host.forge = call -> first(all, each -> each.reply(call));
        host.program = argv -> programs(List.of(all), argv);
        host.arming =
                (from, place, objects) -> {
                    for (LandingForge each : all) {
                        if (each.lands(place) && each.at(place(from.owner(), from.name()))) {
                            each.arm(from, place, objects);
                        }
                    }
                };
    }

    private static <T> @org.jspecify.annotations.Nullable T first(
            LandingForge[] all,
            java.util.function.Function<LandingForge, @org.jspecify.annotations.Nullable T> ask) {
        for (LandingForge each : all) {
            final T answer = ask.apply(each);
            if (answer != null) {
                return answer;
            }
        }
        return null;
    }

    /** A command goes to the repository it names; the forge's queue is one for all. */
    static HostPrograms.@org.jspecify.annotations.Nullable Result programs(
            java.util.Collection<LandingForge> all, List<String> argv) {
        HostPrograms.Result answer = null;
        for (LandingForge each : all) {
            if (answer == null || argv.contains("flush-queues")) {
                answer = each.program(argv);
            }
        }
        return answer;
    }

    boolean lands(ProjectLanding.Place place) {
        return place.toString().equalsIgnoreCase(project + "/" + name);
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
        return host.files.at(
                "/etc/porelo-host/organization/read/projects/"
                        + project
                        + "/.landing-"
                        + ProjectReadKeys.lower(name));
    }

    /** Writes the record a landing leaves, with the id of the repository or none. */
    void recorded(String filling, long as, String refs) throws IOException {
        Files.writeString(
                record(),
                "name " + filling + "\n" + (as == 0 ? "" : "id " + as + "\n") + refs + "\n");
        ProjectFixture.mode(record(), 0600);
    }

    /** Leaves what a landing that died left: its record and a repository holding some refs. */
    void unfinished(String... refspecs) throws IOException {
        final String filling = "landing-00000000000000aa";
        make(ADMIN, filling);
        repository.put("has_actions", false);
        fill(refspecs);
        recorded(filling, id, wanted());
    }

    /** Leaves what a landing left that died once the project had the repository. */
    void handedOver(String... refspecs) throws IOException {
        make();
        repository.put("default_merge_style", "fast-forward-only");
        rule = new LinkedHashMap<>(ProjectMigration.rule());
        rule.put("push_whitelist_usernames", List.of());
        rule.remove("merge_whitelist_teams");
        fill(refspecs);
        armed = List.of();
        recorded("landing-00000000000000aa", id, wanted());
    }

    private void fill(String... refspecs) throws IOException {
        if (refspecs.length > 0) {
            final List<String> push = new ArrayList<>(List.of("push", "-q", local.toString()));
            push.addAll(List.of(refspecs));
            ProjectTestGit.git(central, push.toArray(String[]::new));
        }
    }

    /** A repository somebody made in the project, as the forge makes each. */
    void make() throws IOException {
        make(project, name);
    }

    /** The bare repository the forge makes: empty, its Actions on and main without a rule. */
    void make(String owner, String as) throws IOException {
        Files.createDirectory(local);
        ProjectTestGit.git(local, "init", "--bare", "-q", "-b", "main");
        id = ++host.lastRepository;
        repository = new LinkedHashMap<>(Map.of("id", id, "original_url", "", "has_actions", true));
        stand(owner, as);
    }

    /** Gives the repository another place, as a renaming or a transfer does. */
    void stand(String owner, String as) {
        if (!stands.isEmpty()) {
            host.left.put(place(this.owner, stands), id);
        }
        this.owner = owner;
        stands = as;
        host.left.remove(place(owner, as));
        repository.put("name", as);
        repository.put("owner", Map.of("login", owner));
    }

    private static String place(String owner, String name) {
        return owner + "/" + ProjectReadKeys.lower(name);
    }

    private boolean at(String place) {
        return repository != null && place(owner, stands).equals(place);
    }

    private boolean free(String place) {
        return host.forgeHolds.stream().noneMatch(each -> each.at(place));
    }

    /** Whether a member of a project reaches the repository, whose teams write all it has. */
    boolean membersReach() {
        return repository != null && !owner.equals(ADMIN);
    }

    private String atCentral() {
        return "ssh://git@forge.example.org/" + group + "/" + name + ".git";
    }

    private String address() {
        return "http://127.0.0.1:" + port + "/" + owner + "/" + stands + ".git";
    }

    /** Takes the repository from the forge with everything that stands at it. */
    void lose() throws IOException {
        if (repository != null) {
            host.files.removeTree(local);
        }
        repository = null;
        rule = null;
        armed = null;
        owner = "";
        stands = "";
    }

    boolean names(String repository) {
        return name.equalsIgnoreCase(repository);
    }

    @Override
    public void arm(
            ProjectLanding.Place from,
            ProjectLanding.Place place,
            java.util.Collection<String> objects) {
        alive(
                () -> {
                    act("arm");
                    if (refused.equals("arm")) {
                        throw new HostRefusal(69, "the forge could not arm alpha/code");
                    }
                    if (!at(place(from.owner(), from.name())) || !lands(place)) {
                        throw new AssertionError("armed " + from + " for " + place);
                    }
                    armed = List.copyOf(objects);
                    return armed;
                });
    }

    private void act(String act) {
        acts.add(act);
        onAct.accept(act);
    }

    /** A question to central's API, which a run can end at too. */
    void central() {
        alive(() -> true);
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
        if (path.equals("/api/v1/admin/users/" + ADMIN + "/repos")) {
            return making(String.valueOf(body.get("name")));
        }
        final String[] parts = path.substring("/api/v1/".length()).split("/", 4);
        if (parts[0].equals("repositories")) {
            return repository != null && id == Long.parseLong(parts[1])
                    ? new Reply(200, repository)
                    : host.forgeHolds.stream()
                                    .anyMatch(
                                            each ->
                                                    each.repository != null
                                                            && each.id == Long.parseLong(parts[1]))
                            ? null
                            : new Reply(404, null);
        }
        if (!parts[0].equals("repos")) {
            return null;
        }
        final String place = place(parts[1], parts[2]);
        if (!at(place)) {
            if (!free(place) || !place.equals(place(project, name)) && !parts[1].equals(ADMIN)) {
                return null;
            }
            return host.left.containsKey(place)
                            && host.forgeHolds.stream()
                                    .anyMatch(
                                            each ->
                                                    each.repository != null
                                                            && each.id == host.left.get(place))
                    ? new Reply(301, null)
                    : new Reply(404, null);
        }
        if (!call.method().equals("GET")) {
            final String act = act(call, parts, body);
            act(act);
            if (act.equals(refused)) {
                return new Reply(500, Map.of());
            }
            if (act.equals("actions true") && queued) {
                runs++;
            }
        }
        return parts.length == 3
                ? repository(call, body)
                : parts[3].equals("transfer")
                        ? moved(String.valueOf(body.get("new_owner")), stands, 202)
                        : rule(call, body);
    }

    /** The record is written before the making, so it tells whose repository this is. */
    private Reply making(String filling) throws IOException {
        if (!Files.exists(record())
                || !Files.readString(record()).startsWith("name " + filling + "\n")) {
            return null;
        }
        act("make");
        if (refused.equals("make")) {
            return new Reply(500, Map.of());
        }
        if (!free(place(ADMIN, filling))) {
            return new Reply(409, Map.of());
        }
        make(ADMIN, filling);
        return new Reply(201, repository);
    }

    private Reply moved(String to, String as, int status) {
        if (!at(place(to, as)) && !free(place(to, as))) {
            return new Reply(422, Map.of());
        }
        stand(to, as);
        return new Reply(status, repository);
    }

    private static String act(Call call, String[] parts, Map<String, Object> body) {
        if (parts.length > 3) {
            return parts[3].equals("transfer") ? "transfer" : "rule " + body.get("enable_push");
        }
        if (call.method().equals("DELETE")) {
            return "delete";
        }
        if (body.containsKey("archived")) {
            return "archive";
        }
        return body.containsKey("name")
                ? "name"
                : body.containsKey("has_actions")
                        ? "actions " + body.get("has_actions")
                        : "settings";
    }

    private Reply repository(Call call, Map<String, Object> body) throws IOException {
        if (call.method().equals("DELETE")) {
            // As Forgejo does: what stands in an account goes only by a right the host's token has
            // not.
            if (owner.equals(ADMIN)) {
                return new Reply(403, Map.of("message", "token does not have required scope"));
            }
            lose();
            return new Reply(204, null);
        }
        if (body.get("name") instanceof String as) {
            return moved(owner, as, 200);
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
            tokens.put(++host.lastToken, name);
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
                argv.stream().filter(each -> each.startsWith(STORE)).findFirst().orElse("");
        if (!stored.isEmpty()) {
            final String place =
                    stored.substring(STORE.length(), stored.length() - ".git".length());
            if (!at(place)) {
                return free(place) ? new HostPrograms.Result(128, "") : null;
            }
            final List<String> inside =
                    new ArrayList<>(List.of("/usr/bin/git", "--git-dir=" + local));
            inside.addAll(argv.subList(argv.indexOf(stored) + 1, argv.size()));
            return real(inside);
        }
        if (argv.stream()
                .anyMatch(
                        each ->
                                each.startsWith("ssh://git@forge.example.org/")
                                        && !each.equals(atCentral()))) {
            return null;
        }
        if (argv.contains("clone") && argv.contains("--bare")) {
            act("fetch");
            return centralAnswer != null ? centralAnswer : real(argv);
        }
        if (argv.contains("push")) {
            if (host.forgeHolds.stream()
                    .anyMatch(
                            each ->
                                    each != this
                                            && each.repository != null
                                            && argv.contains(each.address()))) {
                return null;
            }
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
                || !argv.contains(address())) {
            throw new AssertionError("not the push that was asked for: " + argv);
        }
        if (repository == null
                || !sent.equals("porelo-admin:" + PUSH_TOKEN)
                || tokens.values().stream().noneMatch(name -> name.contains("landing-push"))) {
            return new HostPrograms.Result(128, "", "fatal: Authentication failed");
        }
        final boolean open =
                rule == null
                        || Boolean.TRUE.equals(rule.get("enable_push"))
                                && List.of(ADMIN).equals(rule.get("push_whitelist_usernames"));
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
                                        each.equals(atCentral())
                                                // A path alone would be linked, not sent.
                                                ? "file://" + central
                                                : repository != null && each.equals(address())
                                                        ? local.toString()
                                                        : each)
                        .toList();
        return new HostPrograms(Duration.ofSeconds(60), 1024 * 1024, Path::of)
                .run(mapped, new byte[0], host.environments.getLast());
    }
}
