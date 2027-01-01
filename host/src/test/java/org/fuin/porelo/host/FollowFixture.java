package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;
import static org.fuin.porelo.host.HostJson.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.function.*;

/** Rootless host, account, ACL and systemd boundaries; Git project helpers remain in-process. */
final class FollowFixture {
    static final String ORG = FollowContext.ORG;
    final ProjectFixture project;
    final HostFiles host;
    final ProjectRuntime runtime;
    final List<List<String>> commands = new ArrayList<>();
    final List<Duration> timeouts = new ArrayList<>();
    final List<String> inputs = new ArrayList<>();
    final Map<Object, List<String>> acls = new HashMap<>();
    final Map<String, Long> accounts = new TreeMap<>();
    final Set<String> peopleGroup = new TreeSet<>();
    final Set<String> adminsGroup = new TreeSet<>();

    /** The groups a host with virtual machines has beside, each with its members. */
    final Map<String, Set<String>> machineGroups = new TreeMap<>();

    boolean adminsGroupMade;
    final Map<Object, Integer> groupOwners = new HashMap<>();
    final Map<String, Map<String, Object>> rules = new TreeMap<>();
    final StringWriter journal = new StringWriter();
    final Clock clock;
    Instant now = Instant.parse("2026-11-04T00:00:00Z");
    Map<String, Object> answer;
    Map<String, Object> verified =
            new LinkedHashMap<>(
                    Map.of(
                            "project",
                            "alpha",
                            "project_review",
                            "optional",
                            "repositories",
                            new LinkedHashMap<String, Object>()));
    int fetchCode, readKeyCode, verifyCode;
    String fetchErrors = "", advanceState = "up-to-date";
    @org.jspecify.annotations.Nullable String centralDiff;
    boolean noReadKeyAddedAnswer, noSigners, noForge;
    int advanceCount, verifyCount, copyCount, processReads;
    final org.fuin.porelo.core.process.LinuxProcesses processes =
            new org.fuin.porelo.core.process.LinuxProcesses(
                    path -> {
                        if (path.toString().endsWith("boot_id"))
                            return "12345678-1234-1234-1234-123456789abc";
                        processReads++;
                        return ProcessHandle.current().pid()
                                + " (fixture follow) S "
                                + "0 ".repeat(18)
                                + "456 0";
                    });
    Function<List<String>, HostPrograms.Result> override = argv -> null;

    /** The repositories that land for real, by the name central gives them. */
    final Map<String, LandingForge> landings = new TreeMap<>();

    /** Each account's hold of the host's: its reasons, as the account's porelo keeps them. */
    final Map<String, List<String>> holds = new TreeMap<>();

    /** The accounts whose porelo fails to change the host's hold. */
    final Set<String> holdFailing = new HashSet<>();

    /**
     * Whether every user manager answers active after its stop, as one logind keeps bringing up.
     */
    boolean managersStayActive;

    /** Whether sshd runs; started by its socket, it may not. */
    boolean sshRunning = true;

    /** What the follow's file for sshd held when sshd was last reloaded, or null for no file. */
    @org.jspecify.annotations.Nullable String sshReads;

    @FunctionalInterface
    interface BeforeCommand {
        void accept(List<String> arguments) throws IOException;
    }

    BeforeCommand before = argv -> {};
    Consumer<Path> hostInspection = path -> {};
    Consumer<ProjectFixture.Call> forgeBefore = call -> {};
    final Set<String> linger = new HashSet<>();
    final Set<String> missing = new HashSet<>();
    final Set<Path> sessionBuses = new HashSet<>();

    /**
     * The forge account's group: the caller's own, so the copy's chgrp is one the kernel allows. A
     * test sets it to {@link #groupApartFrom} for a machine whose account has a gid other than its
     * uid.
     */
    long forgeGid;

    FollowFixture(Path root) throws Exception {
        project = new ProjectFixture(root);
        final Map<Path, Integer> owners = new HashMap<>();
        // A file keeps its owner where it is moved.
        final Map<Object, Integer> moved = new HashMap<>();
        project.files =
                new ProjectFiles(
                        root,
                        project.files.owner,
                        Files::deleteIfExists,
                        path -> {
                            final var attrs =
                                    new HashMap<>(
                                            Files.readAttributes(
                                                    path,
                                                    "unix:uid,mode",
                                                    LinkOption.NOFOLLOW_LINKS));
                            final Integer owner =
                                    owners.getOrDefault(path, moved.get(identity(path)));
                            if (owner != null) attrs.put("uid", owner);
                            return attrs;
                        },
                        (path, uid, gid) -> {
                            owners.put(path, uid);
                            moved.put(identity(path), uid);
                            groupOwners.put(identity(path), gid);
                        });
        host =
                new HostFiles(
                        root,
                        path -> {
                            if (sessionBuses.contains(path)) {
                                return Map.of("uid", 0, "mode", 0140600);
                            }
                            final boolean descriptor = path.toString().startsWith("/proc/self/fd/");
                            final var attrs =
                                    new HashMap<>(
                                            Files.readAttributes(
                                                    path,
                                                    "unix:uid,mode",
                                                    descriptor
                                                            ? new LinkOption[0]
                                                            : new LinkOption[] {
                                                                LinkOption.NOFOLLOW_LINKS
                                                            }));
                            attrs.put("uid", 0);
                            if (path.getParent() != null
                                    && path.getParent()
                                            .equals(root.resolve("run/porelo-host/people"))) {
                                attrs.put("uid", owners.getOrDefault(path, project.files.owner));
                            }
                            if (!descriptor && !path.startsWith(root)) {
                                attrs.put("mode", 040755);
                            }
                            hostInspection.accept(path);
                            return attrs;
                        });
        clock =
                new Clock() {
                    public ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    public Clock withZone(ZoneId zone) {
                        return this;
                    }

                    public Instant instant() {
                        return now;
                    }
                };
        final long uid = ((Number) Files.getAttribute(root, "unix:uid")).longValue();
        forgeGid = ((Number) Files.getAttribute(root, "unix:gid")).longValue();
        for (String login : List.of("alice", "bob", "charlie", "forge")) {
            accounts.put(login, login.equals("forge") ? uid : uid + accounts.size() + 1);
        }
        write("/etc/login.defs", "UID_MIN 1000\n");
        write("/proc/self/mountinfo", "25 1 0:23 / / rw - ext4 /dev/x rw\n");
        Files.createDirectory(
                root.resolve("home"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwxr-xr-x")));
        write("/etc/subuid", "");
        write("/etc/subgid", "");
        write("/etc/porelo-host/forge.conf", "host=build-host\naccount=\npeople=9\n");
        Files.delete(project.files.at(ORG + "applied.json"));
        write(ORG + "pin", "alice " + key(1) + "\n");
        write(ORG + "read/organization.added", "added\n");
        write(ORG + "read/organization", "fixture-read-material");
        write(ORG + "read/organization.pub", key(0) + "\n");
        write("/etc/porelo-host/people/alice.conf", person("host-admin", 1));
        write("/etc/porelo-host/people/bob.conf", person("alpha project-admin", 2));
        write("/etc/porelo-host/people/charlie.conf", person("alpha developer", 3));
        peopleGroup.addAll(List.of("alice", "bob", "charlie"));
        answer =
                new LinkedHashMap<>(
                        fields(
                                "revision",
                                "a".repeat(40),
                                "host_card",
                                fields(
                                        "host",
                                        "build-host",
                                        "services",
                                        new ArrayList<>(
                                                List.of(
                                                        fields(
                                                                "name",
                                                                "forge-git",
                                                                "port",
                                                                3000,
                                                                "opens",
                                                                "git")))),
                                "persons",
                                new ArrayList<>(
                                        List.of(
                                                card("alice", 1),
                                                card("bob", 2),
                                                card("charlie", 3))),
                                "admins",
                                new ArrayList<>(List.of(admin("alice", 1))),
                                "projects",
                                new ArrayList<>(List.of(project("alpha")))));
        runtime =
                new ProjectRuntime(
                        project.files,
                        this::command,
                        name -> {
                            if (missing.contains(Path.of(name).getFileName().toString())) {
                                throw new UncheckedIOException(
                                        new org.fuin.porelo.wire.SystemProgram.Missing(
                                                name, List.of()));
                            }
                            return Path.of(name);
                        },
                        sessionBuses::contains,
                        (path, token) ->
                                TestForgeAdmin.create(
                                        token,
                                        (method, route, auth, body) -> {
                                            final String raw = route.split("\\?", 2)[0];
                                            final Object data = ProjectFixture.parseBody(body);
                                            final var call =
                                                    new ProjectFixture.Call(
                                                            method, "/api/v1" + route, data);
                                            forgeBefore.accept(call);
                                            if (raw.matches("/admin/users/[^/]+/tokens")
                                                    && method.equals("GET")) {
                                                project.calls.add(call);
                                                return response(200, List.of());
                                            }

                                            if (raw.matches("/admin/users/[^/]+")
                                                    && method.equals("PATCH")) {
                                                project.calls.add(call);
                                                return response(200, Map.of());
                                            }
                                            if (raw.matches("/teams/[0-9]+/members")
                                                    && method.equals("GET")) {
                                                project.calls.add(call);
                                                final long id = Long.parseLong(raw.split("/")[2]);
                                                final var team = project.teams.get(id);
                                                final var members =
                                                        team == null
                                                                ? List.of()
                                                                : (List<?>) team.get("members");
                                                return response(
                                                        200,
                                                        route.contains("page=1")
                                                                ? members.stream()
                                                                        .map(
                                                                                login ->
                                                                                        Map.of(
                                                                                                "login",
                                                                                                login))
                                                                        .toList()
                                                                : List.of());
                                            }
                                            if (raw.matches("/teams/[0-9]+/members/.*")
                                                    && method.equals("DELETE")) {
                                                project.calls.add(call);
                                                final long id = Long.parseLong(raw.split("/")[2]);
                                                ((List<String>)
                                                                project.teams
                                                                        .get(id)
                                                                        .get("members"))
                                                        .remove(
                                                                raw.substring(
                                                                        raw.lastIndexOf('/') + 1));
                                                return response(204, null);
                                            }
                                            if (raw.contains("branch_protections")
                                                    && !landings.containsKey(raw.split("/")[3])) {
                                                project.calls.add(call);
                                                if (method.equals("GET")) {
                                                    return response(
                                                            200, new ArrayList<>(rules.values()));
                                                }
                                                if (method.equals("POST")) {
                                                    rules.put(
                                                            String.valueOf(
                                                                    ((Map<?, ?>) data)
                                                                            .get("rule_name")),
                                                            ProjectFixture.copy((Map<?, ?>) data));
                                                    return response(201, data);
                                                }
                                                if (method.equals("PATCH")) {
                                                    final String rule =
                                                            raw.substring(raw.lastIndexOf('/') + 1);
                                                    final var updated =
                                                            new LinkedHashMap<>(
                                                                    rules.getOrDefault(
                                                                            rule,
                                                                            Map.of(
                                                                                    "rule_name",
                                                                                    rule)));
                                                    updated.putAll(
                                                            ProjectFixture.copy((Map<?, ?>) data));
                                                    rules.put(rule, updated);
                                                    return response(200, updated);
                                                }
                                                rules.remove(
                                                        raw.substring(raw.lastIndexOf('/') + 1));
                                                return response(204, null);
                                            }
                                            return project.localExchange(method, route, auth, body);
                                        }),
                        (argv, input, output, env, timeout) -> {
                            if (argv.contains("rev-list") || landing(argv)) {
                                final var result =
                                        command(argv, input.readAllBytes(), env, timeout);
                                output.write(result.output().getBytes(StandardCharsets.UTF_8));
                                return new HostPrograms.Result(result.exitCode(), "");
                            }
                            commands.add(List.copyOf(argv));
                            timeouts.add(timeout);
                            inputs.add("<binary>");
                            output.write("fixture bundle".getBytes(StandardCharsets.UTF_8));
                            return new HostPrograms.Result(
                                    argv.contains("post-receive")
                                                    && advanceState.equals("moved-unseen")
                                            ? 1
                                            : 0,
                                    "");
                        },
                        host);
    }

    private static TestForgeAdmin.Response response(int code, Object data) {
        return new TestForgeAdmin.Response(
                code,
                data == null ? new byte[0] : HostJson.write(data).getBytes(StandardCharsets.UTF_8));
    }

    static String key(int number) {
        final byte[] wire = Base64.getDecoder().decode(ProjectFixture.KEY.substring(12));
        Arrays.fill(wire, 19, 51, (byte) number);
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(wire);
    }

    static Map<String, Object> card(String login, int key) {
        return new LinkedHashMap<>(
                fields("login", login, "key", key(key), "expires", "2028-11-02", "revoked", false));
    }

    static Map<String, Object> admin(String login, int number) {
        return new LinkedHashMap<>(
                fields(
                        "login",
                        login,
                        "key",
                        key(number),
                        "fingerprint",
                        HostRecords.fingerprint(key(number)),
                        "backup",
                        false));
    }

    static Map<String, Object> project(String name) {
        return new LinkedHashMap<>(
                fields(
                        "project",
                        name,
                        "address",
                        "https://forge.example.org/acme/code.git",
                        "members",
                        new ArrayList<>(
                                List.of(
                                        fields("login", "bob", "role", "admin", "locked", false),
                                        fields(
                                                "login",
                                                "charlie",
                                                "role",
                                                "developer",
                                                "locked",
                                                false))),
                        "signing_keys",
                        new ArrayList<>(
                                List.of(
                                        fields(
                                                "login",
                                                "bob",
                                                "role",
                                                "admin",
                                                "key",
                                                key(2),
                                                "valid_from",
                                                "2026-11-02",
                                                "valid_until",
                                                "2028-11-02",
                                                "revoked_since",
                                                null)))));
    }

    static String person(String member, int number) {
        return "member=" + member + "\nlocked=false\nssh=" + key(number) + "\nexpires=2028-11-02\n";
    }

    void write(String name, String text) throws IOException {
        project.directories(
                ProjectFiles.parent(project.files.at(name))
                        .toString()
                        .substring(project.root.toString().length()));
        project.write(name, text);
    }

    Path path(String name) {
        return project.files.at(name);
    }

    Map<String, Object> person(int index) {
        return (Map<String, Object>) ((List<?>) answer.get("persons")).get(index);
    }

    Map<String, Object> project() {
        return (Map<String, Object>) ((List<?>) answer.get("projects")).getFirst();
    }

    Map<String, Object> progress() {
        return (Map<String, Object>) HostJson.parse(read(ORG + "host-projects.json"));
    }

    Map<String, Object> item() {
        return (Map<String, Object>) progress().get("alpha");
    }

    String read(String name) {
        try {
            return Files.readString(path(name));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    Map<String, Object> json(String name) {
        return (Map<String, Object>) HostJson.parse(read(name));
    }

    Map<String, Object> applied() {
        return json(ORG + "applied.json");
    }

    HostFollow follow() {
        return new HostFollow(
                host,
                project.files,
                runtime,
                clock,
                new PrintWriter(journal, true),
                (origin, token) -> project.central(token),
                processes);
    }

    Map<String, Object> run() throws IOException {
        return new LinkedHashMap<>(
                follow().run("follow", Map.of(), new ByteArrayInputStream(new byte[0])));
    }

    Map<String, Object> refresh(String token) throws IOException {
        return new LinkedHashMap<>(
                follow().run(
                                "refresh",
                                Map.of(),
                                new ByteArrayInputStream(token.getBytes(StandardCharsets.UTF_8))));
    }

    /** A refresh after the timer's pass has recorded what waits, as a person runs one. */
    Map<String, Object> passThenRefresh(String token) throws IOException {
        run();
        return refresh(token);
    }

    void next(String revision) {
        answer.put("revision", revision.repeat(40));
    }

    void forge() throws IOException {
        sessionBuses.add(path("/run/user/" + accounts.get("forge") + "/bus"));
        write(
                "/etc/porelo-host/forge.conf",
                "host=build-host\naccount=forge\nadapter=forgejo\nname=forge.example.org\ngit_port=3000\npeople=9\n");
        write("/etc/porelo-host/forge/central-ca.conf", "/etc/ssl/certs/ca-certificates.crt\n");
    }

    void migrated() throws Exception {
        forge();
        project.organizations.add("alpha");
        project.users.addAll(
                List.of(
                        "alice",
                        "bob",
                        "charlie",
                        "porelo-bob",
                        "porelo-charlie",
                        "porelo-publisher-alpha"));
        project.teams.put(
                1L,
                new LinkedHashMap<>(
                        Map.of(
                                "id",
                                1L,
                                "name",
                                "Owners",
                                "org",
                                "alpha",
                                "members",
                                new ArrayList<>())));
        project.teams.put(
                2L,
                new LinkedHashMap<>(
                        Map.of(
                                "id",
                                2L,
                                "name",
                                "developers",
                                "org",
                                "alpha",
                                "members",
                                new ArrayList<>())));
        project.directories("/etc/porelo-host/projects");
        write(
                "/etc/porelo-host/projects/alpha.conf",
                "admin=bob\nsigned_by=" + key(2) + "\npublisher=porelo-publisher-alpha\n");
        project.readKeys();
        write(
                ORG + "host-projects.json",
                HostJson.write(Map.of("alpha", Map.of("state", "carried", "migrated", true))));
    }

    /**
     * Writes project alpha's read-key entry of a repository, in place of one of that name, with its
     * key files; a {@code keyId} of 0 is a key central has not confirmed.
     */
    void centralEntry(String repository, String address, long keyId) throws IOException {
        final String folder = ORG + "read/projects/alpha/";
        final List<Object> entries =
                new ArrayList<>((List<?>) HostJson.parse(read(folder + "repositories.json")));
        entries.removeIf(entry -> repository.equals(((Map<?, ?>) entry).get("name")));
        entries.add(
                fields(
                        "name",
                        repository,
                        "address",
                        address,
                        "key_id",
                        keyId,
                        "title",
                        "porelo host build-host project alpha"));
        write(folder + "repositories.json", HostJson.write(entries));
        final String key = folder + repository.toLowerCase(java.util.Locale.ROOT);
        write(key, "fixture private material");
        write(key + ".pub", ProjectFixture.KEY + "\n");
    }

    /** A host whose imported identity carries project alpha's read key, and no repository yet. */
    void imported() throws Exception {
        forge();
        project.readKeys();
        final String manifest = ORG + "read/projects/alpha/repositories.json";
        write(manifest, read(manifest).replace("\"key_id\":1", "\"key_id\":1,\"taken_off\":true"));
        assertThat(read(manifest)).contains("taken_off");
        project.repositories.clear();
        landings("code");
    }

    /** Central and this host's forge hold real git repositories of these names from now on. */
    void landings(String... names) throws Exception {
        for (String name : names) {
            landings.put(name, new LandingForge(project, name, 3000));
        }
        project.forge = this::landingReply;
        project.program = this::landingProgram;
    }

    /** Central refuses the read key of a repository. */
    void centralRefuses(String name) {
        landings.get(name).centralAnswer =
                new HostPrograms.Result(
                        128, "", "git@forge.example.org: Permission denied (publickey).\n");
    }

    /** Central takes the read key of a repository again. */
    void centralTakes(String name) {
        landings.get(name).centralAnswer = null;
    }

    private static boolean landing(List<String> argv) {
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
        HostPrograms.Result answer = null;
        for (var each : landings.entrySet()) {
            final String file = "/" + each.getKey() + ".git";
            final boolean names =
                    argv.stream()
                            .anyMatch(
                                    argument ->
                                            argument.toLowerCase(Locale.ROOT)
                                                    .endsWith(file.toLowerCase(Locale.ROOT)));
            if (names) return each.getValue().program(argv);
        }
        // A command that names no repository works on the scratch copy; a token is known to all,
        // and the forge's queue is one for all.
        for (LandingForge each : landings.values()) {
            if (answer == null
                    || argv.contains("generate-access-token")
                    || argv.contains("flush-queues")) {
                answer = each.program(argv);
            }
        }
        return answer;
    }

    private ProjectFixture.Reply landingReply(ProjectFixture.Call call) {
        for (var each : landings.entrySet()) {
            final ProjectFixture.Reply answer = each.getValue().reply(call);
            if (answer == null) continue;
            final var held = each.getValue().repository;
            if (held == null) project.repositories.remove("alpha/" + each.getKey());
            else project.repositories.put("alpha/" + each.getKey(), held);
            final String path = call.path();
            if (!call.method().equals("GET")
                    || !path.split("\\?", 2)[0].endsWith("/branch_protections")) {
                return answer;
            }
            // The landing asks for main's rule alone, the follow for every rule.
            final boolean shown =
                    answer.status() == 200 && (!path.contains("page=") || path.endsWith("page=1"));
            return new ProjectFixture.Reply(200, shown ? List.of(answer.body()) : List.of());
        }
        return null;
    }

    /** The push configurations the follow handed to the members, in their order. */
    List<String> pushConfigurations() {
        return inputs.stream()
                .filter(text -> text.startsWith("# Written by porelo-host org follow"))
                .toList();
    }

    FollowContext context() {
        return new FollowContext(
                        host,
                        project.files,
                        runtime,
                        clock,
                        new PrintWriter(journal, true),
                        processes)
                .until(now.plusSeconds(300));
    }

    // A file system reuses a deleted file's inode: a new file must not inherit its ACL.
    private static List<Object> identity(Path file) throws IOException {
        return List.of(
                Files.getAttribute(file, "unix:ino"), Files.getAttribute(file, "creationTime"));
    }

    /** The group a file was given through the files' ownership, by the file itself. */
    Integer group(String name) throws IOException {
        return groupOwners.get(identity(path(name)));
    }

    List<String> readers(String name) throws IOException {
        return acls.getOrDefault(identity(path(name)), List.of());
    }

    private long gid(String login) {
        return login.equals("forge") ? forgeGid : accounts.get(login);
    }

    /** One of the caller's groups other than the one numbered like its uid. */
    static long groupApartFrom(long uid) throws IOException {
        final long apart =
                Files.readAllLines(Path.of("/proc/self/status")).stream()
                        .filter(line -> line.startsWith("Groups:"))
                        .flatMap(line -> Arrays.stream(line.substring(7).trim().split("\\s+")))
                        .filter(group -> !group.isEmpty())
                        .mapToLong(Long::parseLong)
                        .filter(group -> group != uid)
                        .findFirst()
                        .orElse(-1);
        org.junit.jupiter.api.Assumptions.assumeTrue(
                apart >= 0, "the caller belongs to no group apart from its uid's");
        return apart;
    }

    /** The account's porelo, as it sets and takes the host's reasons and reads them back. */
    private HostPrograms.Result starts(List<String> argv) {
        final String login = argv.get(argv.indexOf("-u") + 1);
        if (holdFailing.contains(login)) {
            return new HostPrograms.Result(70, "", "porelo: the host's hold could not be changed");
        }
        final boolean hold = argv.contains("hold-starts");
        final List<String> after =
                argv.subList(
                        argv.indexOf(hold ? "hold-starts" : "release-starts") + 1, argv.size());
        final Set<String> set = new HashSet<>(), taken = new HashSet<>();
        for (int i = 0; i < after.size(); i++) {
            if (after.get(i).equals("--hold")) {
                set.add(after.get(++i));
            } else {
                (hold ? set : taken).add(after.get(i));
            }
        }
        final List<String> before = holds.getOrDefault(login, List.of());
        final List<String> now =
                List.of("lock", "down").stream()
                        .filter(r -> (before.contains(r) || set.contains(r)) && !taken.contains(r))
                        .toList();
        if (now.isEmpty()) {
            holds.remove(login);
        } else {
            holds.put(login, now);
        }
        return new HostPrograms.Result(
                0, HostJson.write(fields("reasons", now, "changed", !now.equals(before))) + "\n");
    }

    /** The lines of {@link #machineGroups}, numbered from 2002 in the order of their names. */
    private String machineGroups() {
        final StringBuilder lines = new StringBuilder();
        int gid = 2002;
        for (var group : machineGroups.entrySet()) {
            lines.append(group.getKey() + ":x:" + gid++ + ":")
                    .append(String.join(",", group.getValue()) + "\n");
        }
        return lines.toString();
    }

    /** Removes a tree of this fixture's own, as far as it goes. */
    private HostPrograms.Result removed(Path tree, int kept) {
        assertThat(tree.normalize())
                .as("only the fixture's own files go")
                .startsWithRaw(project.root)
                .isNotEqualTo(project.root);
        if (Files.exists(tree, LinkOption.NOFOLLOW_LINKS)) {
            try {
                project.files.removeTree(tree);
            } catch (IOException ex) {
                return new HostPrograms.Result(kept, "", "cannot remove " + ex.getMessage());
            }
        }
        return new HostPrograms.Result(0, "");
    }

    private HostPrograms.Result command(
            List<String> argv, byte[] input, Map<String, String> env, Duration timeout)
            throws IOException {
        commands.add(List.copyOf(argv));
        timeouts.add(timeout);
        inputs.add(new String(input, StandardCharsets.UTF_8));
        assertThat(env).doesNotContainKey("SUDO_USER");
        assertThat(timeout).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(300));
        before.accept(argv);
        final var custom = override.apply(argv);
        if (custom != null) {
            return custom;
        }
        if (landing(argv)) {
            return project.runtime.run(argv, input, env, timeout);
        }
        if (argv.contains("hold-starts") || argv.contains("release-starts")) {
            return starts(argv);
        }
        final String name = Path.of(argv.getFirst()).getFileName().toString();
        if (name.equals("getent")) {
            if (argv.get(1).equals("group")) {
                return new HostPrograms.Result(
                        0,
                        "porelo-people:x:2000:"
                                + String.join(",", peopleGroup)
                                + "\n"
                                + (adminsGroupMade
                                        ? HostStatusView.ADMINS
                                                + ":x:2001:"
                                                + String.join(",", adminsGroup)
                                                + "\n"
                                        : "")
                                + machineGroups());
            }
            if (argv.size() > 2) {
                final String login = argv.getLast();
                return accounts.containsKey(login)
                        ? new HostPrograms.Result(
                                0,
                                login
                                        + ":x:"
                                        + accounts.get(login)
                                        + ":"
                                        + gid(login)
                                        + ":"
                                        + ",,,,umask=0022"
                                        + ":/home/"
                                        + login
                                        + ":/bin/bash\n")
                        : new HostPrograms.Result(2, "");
            }
            final StringBuilder result = new StringBuilder();
            accounts.forEach(
                    (login, uid) ->
                            result.append(
                                    login
                                            + ":x:"
                                            + uid
                                            + ":"
                                            + gid(login)
                                            + "::/home/"
                                            + login
                                            + ":/bin/bash\n"));
            return new HostPrograms.Result(0, result.toString());
        }
        if (name.equals("id")) {
            return new HostPrograms.Result(0, "" + accounts.get("forge"));
        }
        if (name.equals("systemd-run")) {
            if (argv.contains("fetch")) {
                return new HostPrograms.Result(fetchCode, HostJson.write(answer), fetchErrors);
            }
            if (argv.contains("add-read-key")) {
                return new HostPrograms.Result(
                        readKeyCode,
                        noReadKeyAddedAnswer ? "{}" : "{\"added\":true}",
                        "read key refused");
            }
            if (argv.contains("signers")) {
                final String project = argv.get(argv.indexOf("--project") + 1);
                return new HostPrograms.Result(
                        0,
                        HostJson.write(
                                fields(
                                        "project",
                                        project,
                                        "revision",
                                        answer.get("revision"),
                                        "signers",
                                        noSigners ? "" : "bob namespaces=\"git\" " + key(2) + "\n",
                                        "certifiers",
                                        "task:"
                                                + project
                                                + ":* cert-authority,namespaces=\"git\" "
                                                + key(2)
                                                + "\n")));
            }
            if (argv.contains("verify")) {
                verifyCount++;
                return new HostPrograms.Result(
                        verifyCode, HostJson.write(verified), "file refused");
            }
        }
        if (name.equals("setfacl")) {
            acls.put(
                    identity(Path.of(argv.getLast())),
                    List.of(argv.get(argv.indexOf("--modify") + 1).split(",")));
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("ssh-keygen")) {
            return new HostPrograms(timeout, 1024 * 1024, Path::of).run(argv, input, env);
        }
        if (name.equals("usermod")) {
            if (argv.contains("--groups")) {
                peopleGroup.add(argv.getLast());
                for (String group : argv.get(argv.indexOf("--groups") + 1).split(",")) {
                    if (machineGroups.containsKey(group)) {
                        machineGroups.get(group).add(argv.getLast());
                    }
                }
            }
            if (argv.contains("--add-subuids") || argv.contains("--add-subgids")) {
                final String kind = argv.contains("--add-subuids") ? "subuid" : "subgid";
                final String[] span = argv.get(2).split("-");
                write(
                        "/etc/" + kind,
                        read("/etc/" + kind)
                                + argv.getLast()
                                + ":"
                                + span[0]
                                + ":"
                                + (Long.parseLong(span[1]) - Long.parseLong(span[0]) + 1)
                                + "\n");
            }
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("gpasswd") && argv.getLast().equals(HostStatusView.ADMINS)) {
            if (argv.contains("--add")) {
                adminsGroup.add(argv.get(2));
            } else {
                adminsGroup.remove(argv.get(2));
            }
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("groupadd") && argv.getLast().equals(HostStatusView.ADMINS)) {
            adminsGroupMade = true;
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("gpasswd") && machineGroups.containsKey(argv.getLast())) {
            machineGroups.get(argv.getLast()).remove(argv.get(2));
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("gpasswd")) {
            peopleGroup.remove(argv.get(2));
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("loginctl")) {
            if (argv.contains("enable-linger")) {
                linger.add(argv.getLast());
            }
            if (argv.contains("disable-linger")) {
                linger.remove(argv.getLast());
            }
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("useradd")) {
            accounts.put(
                    argv.getLast(),
                    accounts.values().stream().mapToLong(Long::longValue).max().orElse(1000) + 1);
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("pgrep") && argv.contains("-U")) {
            return new HostPrograms.Result(1, "");
        }
        if (name.equals("rm")) {
            assertThat(argv.subList(1, argv.size() - 1))
                    .as("a tree goes on its own file system alone, and its name is no option")
                    .containsExactly("-rf", "--one-file-system", "--");
            return removed(Path.of(argv.getLast()), 1);
        }
        if (name.equals("userdel")) {
            // As the real one: the account first, then the home, with 12 for one that stays.
            accounts.remove(argv.getLast());
            return removed(path("/home/" + argv.getLast()), 12);
        }
        if (name.equals("sshd")) {
            // As the real one does without its directory, which goes when its unit stops.
            return Files.isDirectory(path("/run/sshd"))
                    ? new HostPrograms.Result(0, "")
                    : new HostPrograms.Result(
                            255, "", "Missing privilege separation directory: /run/sshd\n");
        }
        if (name.equals("systemctl") && argv.getLast().equals("ssh.service")) {
            if (argv.contains("is-active")) {
                return sshRunning
                        ? new HostPrograms.Result(0, "active\n")
                        : new HostPrograms.Result(3, "inactive\n");
            }
            assertThat(argv).as("sshd is only ever reloaded").contains("reload");
            final Path file = path("/etc/ssh/sshd_config.d/20-porelo-host-waiting.conf");
            sshReads = Files.exists(file) ? Files.readString(file) : null;
            return new HostPrograms.Result(0, "");
        }
        if (name.equals("systemctl") && argv.contains("is-active")) {
            return managersStayActive
                    ? new HostPrograms.Result(0, "active\n")
                    : new HostPrograms.Result(3, "inactive\n");
        }
        if (name.equals("systemctl") || name.equals("groupadd")) {
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("cat") && argv.getLast().endsWith("admin-token")) {
            return new HostPrograms.Result(0, "matrix-private-token\n");
        }
        if (argv.contains("sh")
                && argv.contains("-c")
                && argv.stream().anyMatch(a -> a.contains("custom_hooks_dir"))) {
            return new HostPrograms.Result(
                    0,
                    argv.stream()
                            .filter(argument -> argument.startsWith("="))
                            .map(argument -> "repository " + argument.substring(1) + "\n")
                            .collect(java.util.stream.Collectors.joining()));
        }
        if (argv.contains("--property=MainPID")) {
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("setup")
                || argv.contains("--user")
                || argv.contains("--all") && argv.contains("porelo")
                || argv.contains("expel")
                || argv.contains("-c")
                        && argv.stream().anyMatch(a -> a.contains("porelo-host/push"))) {
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("vault") && argv.contains("clear")) {
            return new HostPrograms.Result(0, "{\"refused\":false,\"items\":[]}");
        }
        if (argv.contains("generate-access-token")) {
            return new HostPrograms.Result(0, ProjectFixture.ADMIN_TOKEN);
        }
        if (argv.contains("forgejo") && argv.contains("admin") && argv.contains("list")) {
            return new HostPrograms.Result(
                    0,
                    "ID Username Email\n1 alice alice@host\n2 bob bob@host\n3 charlie charlie@host\n4 porelo-bob x@host\n5 porelo-charlie x@host\n");
        }
        if (argv.contains("git") && argv.contains("log")) {
            return new HostPrograms.Result(
                    0, argv.contains("--format=%H") ? project.centralMain + "\n" : "");
        }
        if (argv.contains("git") && argv.contains("rev-parse")) {
            final String ref = argv.getLast();
            return new HostPrograms.Result(
                    0,
                    ref.contains(":project.yml")
                            ? "c".repeat(40)
                            : ref.startsWith("refs/porelo/central")
                                    ? project.centralMain
                                    : project.localMain);
        }
        if (argv.contains("git") && argv.contains("merge-base")) {
            final boolean localFirst = argv.get(argv.size() - 2).equals(project.localMain);
            return new HostPrograms.Result(
                    advanceState.equals("diverged")
                            ? 1
                            : advanceState.equals("ahead") ? (localFirst ? 1 : 0) : 0,
                    "");
        }
        if (argv.contains("git") && argv.contains("diff")) {
            return new HostPrograms.Result(
                    0,
                    centralDiff != null
                            ? centralDiff
                            : advanceState.equals("other-changes")
                                    ? "source.java\n"
                                    : "project.yml\n");
        }
        if (argv.contains("git") && argv.contains("show")) {
            return new HostPrograms.Result(0, "project: alpha\n");
        }
        if (argv.contains("git") && argv.contains("ls-tree")) {
            // A workflow holds the tip back to the signed file, whose reach judges the rest.
            return new HostPrograms.Result(
                    0, advanceState.equals("other-changes") ? ".forgejo/workflows/run.yml\n" : "");
        }
        if (argv.contains("git") && (argv.contains("fetch") || argv.contains("update-ref"))) {
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("forgejo") && (argv.contains("install") || argv.contains("rm"))) {
            return new HostPrograms.Result(0, "");
        }
        if (argv.contains("clone")) {
            copyCount++;
        }
        if (argv.contains("update-ref") && argv.contains("refs/heads/main")) {
            advanceCount++;
        }
        return project.runtime.run(argv, input, env, timeout);
    }
}
