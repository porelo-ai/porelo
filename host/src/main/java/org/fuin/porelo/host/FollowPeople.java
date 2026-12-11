package org.fuin.porelo.host;

import static org.fuin.porelo.host.HostJson.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/** Reconciles the host's person admissions and grace period from the accepted organization. */
final class FollowPeople {
    private static final String GECOS = ",,,,umask=0022";

    /** {@code getent passwd}, for all accounts or one. */
    private static final Duration LOOKUP = Duration.ofSeconds(10);

    /** One account command: ssh-keygen, loginctl, systemctl or pgrep. */
    private static final Duration COMMAND = Duration.ofSeconds(60);

    /** How often a manager still active before userdel is stopped again. */
    private static final int MANAGER_STOPS = 2;

    private final FollowContext c;
    private final ProjectRecords records;

    /** Each host admin's pinned keys, the main one first, as the applied state names them. */
    private Map<String, List<String>> pinned = Map.of();

    /** Whether the last {@link #hostAdmins()} found a member whose key file holds a pinned key. */
    private boolean adminWithKey;

    FollowPeople(FollowContext context) {
        c = context;
        records = new ProjectRecords(c.files);
    }

    private HostStarts starts() {
        return new HostStarts(c.host, c.runtime, c.clock);
    }

    Map<String, ProjectRecords.Person> records() throws IOException {
        final Map<String, ProjectRecords.Person> result = new TreeMap<>();
        // The shared record reader judges all records, including their dates, before any access
        // changes.
        for (String login : new HostRecords(c.host).read().keySet()) {
            result.put(login, records.personRecord(login, records.person(login)));
        }
        return result;
    }

    Map<String, Long> accounts() throws IOException {
        final var result =
                c.run(
                        List.of("getent", "passwd"),
                        new byte[0],
                        c.runtime.limits().machines(LOOKUP));
        if (result.exitCode() != 0) {
            throw new HostRefusal(69, "the host's accounts could not be read");
        }
        final Map<String, Long> accounts = new TreeMap<>();
        for (String line : result.output().lines().toList()) {
            final String[] fields = line.split(":", -1);
            if (fields.length != 7
                    || !fields[2].matches("[0-9]{1,10}")
                    || Long.parseLong(fields[2]) >= 4294967295L
                    || accounts.putIfAbsent(fields[0], Long.valueOf(fields[2])) != null) {
                throw new HostRefusal(69, "the host's accounts could not be read");
            }
        }
        return accounts;
    }

    long minimumUid() {
        if (!c.host.exists("/etc/login.defs")) {
            return 1000;
        }
        for (String line : c.host.read("/etc/login.defs").lines().toList()) {
            final String[] fields = line.strip().split("\\s+");
            if (fields.length == 2
                    && fields[0].equals("UID_MIN")
                    && fields[1].matches("[0-9]{1,10}")) {
                return Long.parseLong(fields[1]);
            }
        }
        return 1000;
    }

    List<String> readerLogins(Map<String, @Nullable Object> project) throws IOException {
        final var persons = records();
        final var accounts = accounts();
        final List<String> result = new ArrayList<>();
        for (Object value : array(project.get("members"))) {
            final var member = object(value);
            final String login = string(member.get("login"));
            final var person = persons.get(login);
            if (Boolean.FALSE.equals(member.get("locked"))
                    && accounts.containsKey(login)
                    && person != null
                    && !person.locked()
                    && !person.pending()) {
                result.add(login);
            }
        }
        return result;
    }

    List<String> readers(Map<String, @Nullable Object> project) throws IOException {
        final var accounts = accounts();
        final List<String> result = new ArrayList<>();
        for (String login : readerLogins(project)) {
            result.add("user:" + accounts.get(login) + ":r--");
        }
        return result;
    }

    private static @Nullable String field(ProjectRecords.Person person, String field) {
        return person.card().stream()
                .filter(line -> line.startsWith(field + "="))
                .map(line -> line.substring(field.length() + 1))
                .findFirst()
                .orElse(null);
    }

    private void record(
            String login,
            List<String> memberships,
            boolean locked,
            String key,
            @Nullable Object expires,
            @Nullable String reason,
            @Nullable String day,
            boolean pending)
            throws IOException {
        final List<String> card =
                new ArrayList<>(
                        List.of("ssh=" + key, "expires=" + (expires == null ? "" : expires)));
        if (reason != null && !reason.isEmpty()) {
            card.add("reason=" + reason);
        }
        if (day != null) {
            card.add("locked_on=" + day);
        }
        c.write(
                records.person(login),
                new ProjectRecords.Person(memberships, locked, pending, card).format(memberships),
                0600);
    }

    void revokedBefore(
            Map<String, @Nullable Object> applied,
            @Nullable Map<String, @Nullable Object> previous,
            Map<String, ProjectRecords.Person> people)
            throws IOException {
        final Set<String> gone = new HashSet<>();
        for (Object v : array(applied.get("revoked"))) {
            gone.add(string(v));
        }
        if (previous != null) {
            for (Object v : array(previous.get("revoked"))) {
                gone.add(string(v));
            }
        }
        final Set<String> keys = new java.util.LinkedHashSet<>();
        for (var state : previous == null ? List.of(applied) : List.of(previous, applied)) {
            for (Object value : array(state.get("persons"))) {
                final var person = object(value);
                if ((state == applied ? array(applied.get("revoked")) : gone)
                        .contains(person.get("login"))) {
                    keys.add(string(person.get("ssh")));
                }
            }
        }
        people.forEach(
                (login, person) -> {
                    if (gone.contains(login)) {
                        keys.add(FollowState.keyOf(person));
                    }
                });
        if (!keys.isEmpty()) {
            krl(keys);
        }
    }

    private void krl(Set<String> keys) throws IOException {
        final Path target = c.path("/etc/ssh/porelo-revoked.krl");
        c.host.check(target, 73, false, false, -1);
        c.directories(ProjectFiles.parent(target), 0755);
        final Path directory =
                Files.createTempDirectory(ProjectFiles.parent(target), ".porelo-krl-");
        try {
            final Path source = directory.resolve("keys"),
                    output = directory.resolve("revoked.krl");
            c.write(source, String.join("\n", keys) + (keys.isEmpty() ? "" : "\n"), 0600);
            final List<String> argv = new ArrayList<>(List.of("ssh-keygen", "-q", "-k"));
            if (c.files.exists(target)) {
                Files.copy(target, output);
                argv.add("-u");
            }
            argv.addAll(List.of("-f", output.toString(), source.toString()));
            c.command(argv);
            final byte[] header;
            try (var stream = Files.newInputStream(output, LinkOption.NOFOLLOW_LINKS)) {
                header = stream.readNBytes(8);
            }
            if (!java.util.Arrays.equals(
                    header, "SSHKRL\n\0".getBytes(StandardCharsets.US_ASCII))) {
                throw new HostRefusal(69, "ssh-keygen produced no valid KRL");
            }
            Files.setAttribute(output, "unix:uid", c.files.owner, LinkOption.NOFOLLOW_LINKS);
            Files.setAttribute(output, "unix:mode", 0644, LinkOption.NOFOLLOW_LINKS);
            try (var channel =
                    java.nio.channels.FileChannel.open(
                            output,
                            java.nio.file.StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS)) {
                channel.force(true);
            }
            c.files.replace(output, target);
        } finally {
            c.files.removeTree(directory);
        }
    }

    private boolean revoked(String key) throws IOException {
        final Path krl = c.path("/etc/ssh/porelo-revoked.krl");
        c.host.check(krl, 69, true, false, -1);
        final Path directory = c.scratch("porelo-key");
        try {
            final Path file = directory.resolve("key.pub");
            c.write(file, key + "\n", 0600);
            final var result =
                    c.run(
                            List.of("ssh-keygen", "-Q", "-f", krl.toString(), file.toString()),
                            new byte[0],
                            c.runtime.limits().machines(COMMAND));
            if (result.exitCode() == 0) {
                return false;
            }
            if (result.exitCode() != 1 || !result.output().contains("REVOKED")) {
                throw new HostRefusal(69, "OpenSSH could not query the host KRL");
            }
            return true;
        } finally {
            c.files.removeTree(directory);
        }
    }

    void cards(
            Map<String, @Nullable Object> applied, @Nullable Map<String, @Nullable Object> previous)
            throws IOException {
        pinned(applied);
        final var states = new HostRecords(c.host).read();
        final List<String> errors =
                new ArrayList<>(new HostRevocations(c.host, c.runtime).retry(states));
        revokedBefore(applied, previous, records());
        // Even an organization without a revoked key needs an initialized KRL for the current-key
        // questions.
        if (!c.files.exists(c.path("/etc/ssh/porelo-revoked.krl"))) {
            krl(Set.of());
        }
        final var people = records();
        for (Object value : array(applied.get("persons"))) {
            final var person = object(value);
            final String login = string(person.get("login"));
            final var record = people.get(login);
            if (record == null) {
                continue;
            }
            try {
                if (Boolean.TRUE.equals(person.get("revoked"))
                        || revoked(string(person.get("ssh")))) {
                    lock(login, record, "key", field(record, "locked_on"));
                } else if (!record.pending() && !record.locked()) {
                    authorized(login, string(person.get("ssh")), person.get("expires"));
                    record(
                            login,
                            record.members(),
                            false,
                            string(person.get("ssh")),
                            person.get("expires"),
                            field(record, "reason"),
                            field(record, "locked_on"),
                            false);
                }
            } catch (HostRefusal ex) {
                errors.add(login + ": " + ex.getMessage());
            }
        }
        groups();
        if (!errors.isEmpty()) {
            throw new HostRefusal(
                    69,
                    "the organization is applied; the next follow retries host revocation: "
                            + String.join("; ", errors));
        }
    }

    private void lock(
            String login, ProjectRecords.Person person, String reason, @Nullable String day)
            throws IOException {
        record(
                login,
                person.members(),
                person.locked(),
                FollowState.keyOf(person),
                field(person, "expires"),
                reason,
                day,
                person.pending());
        final var states = new HostRecords(c.host).read();
        new HostRevocations(c.host, c.runtime)
                .lock(
                        login,
                        java.util.Objects.requireNonNull(
                                states.get(login), "The person was recorded before locking"),
                        states);
    }

    void memberships(Map<String, @Nullable Object> applied) throws IOException {
        pinned(applied);
        final var persons = new TreeMap<String, Map<String, @Nullable Object>>();
        final var memberships = new TreeMap<String, List<String>>();
        final Set<String> listed = new HashSet<>();
        for (Object value : array(applied.get("persons"))) {
            final var person = object(value);
            final String login = string(person.get("login"));
            persons.put(login, person);
            memberships.put(login, new ArrayList<>());
        }
        for (Object value : array(applied.get("projects"))) {
            final var project = object(value);
            for (Object m : array(project.get("members"))) {
                final var member = object(m);
                final String login = string(member.get("login"));
                listed.add(login);
                if (Boolean.FALSE.equals(member.get("locked"))) {
                    java.util.Objects.requireNonNull(
                                    memberships.get(login),
                                    "Validated project members name fetched persons")
                            .add(
                                    project.get("project")
                                            + " "
                                            + ("admin".equals(member.get("role"))
                                                    ? "project-admin"
                                                    : "developer"));
                }
            }
        }
        for (Object value : array(applied.get("admins"))) {
            final String login = string(object(value).get("login"));
            java.util.Objects.requireNonNull(
                            memberships.get(login), "Validated admins name fetched persons")
                    .add("host-admin");
            listed.add(login);
        }
        final var records = records();
        final Set<String> names = new TreeSet<>(records.keySet());
        names.addAll(persons.keySet());
        final List<String> errors = new ArrayList<>();
        final Set<String> purged = new HashSet<>(new HostRecords(c.host).purged());
        for (String login : names) {
            final var person = persons.get(login);
            final var record = records.get(login);
            final List<String> desired = memberships.getOrDefault(login, List.of());
            final Instant expiry =
                    person == null ? null : FollowState.expiry(person.get("expires"));
            try {
                final boolean permitted =
                        person != null
                                && !purged.contains(login)
                                && !Boolean.TRUE.equals(person.get("revoked"))
                                && !revoked(string(person.get("ssh")))
                                && (expiry == null || expiry.isAfter(c.clock.instant()));
                if (!permitted || desired.isEmpty()) {
                    if (record == null) {
                        continue;
                    }
                    final String day =
                            listed.contains(login)
                                    ? null
                                    : field(record, "locked_on") == null
                                            ? LocalDate.now(c.clock).toString()
                                            : field(record, "locked_on");
                    if (!record.locked() || record.pending()) {
                        lock(login, record, permitted ? "membership" : "key", day);
                    }
                    record(
                            login,
                            List.of(),
                            true,
                            FollowState.keyOf(record),
                            field(record, "expires"),
                            permitted ? "membership" : "key",
                            day,
                            false);
                    if (day != null
                            && !LocalDate.now(c.clock).isBefore(LocalDate.parse(day).plusDays(7))) {
                        purge(login);
                    }
                } else {
                    admit(
                            login,
                            record,
                            desired,
                            java.util.Objects.requireNonNull(
                                    person, "Permitted membership has a verified person"));
                }
            } catch (HostRefusal ex) {
                errors.add(login + ": " + ex.getMessage());
            }
        }
        try {
            adminKeys();
        } catch (HostRefusal ex) {
            errors.add(ex.getMessage());
        }
        groups();
        if (!errors.isEmpty()) {
            throw new HostRefusal(69, String.join("; ", errors));
        }
    }

    void pinned(Map<String, @Nullable Object> applied) {
        final Map<String, List<String>> keys = new TreeMap<>();
        for (Object value : array(applied.get("admins"))) {
            final var admin = object(value);
            final List<String> held =
                    keys.computeIfAbsent(string(admin.get("login")), login -> new ArrayList<>());
            if (Boolean.TRUE.equals(admin.get("backup"))) {
                held.add(string(admin.get("key")));
            } else {
                held.addFirst(string(admin.get("key")));
            }
        }
        pinned = keys;
    }

    /**
     * Brings every admitted person's key file to their own key and, for a host admin, the pinned
     * keys beside it: an admin whose right ended keeps only their own.
     */
    private void adminKeys() throws IOException {
        final var accounts = accounts();
        for (var entry : records().entrySet()) {
            final String login = entry.getKey();
            final var record = entry.getValue();
            final String key = FollowState.keyOf(record);
            if (record.locked()
                    || record.pending()
                    || key.isEmpty()
                    || !accounts.containsKey(login)) {
                continue;
            }
            final String path = "/etc/ssh/authorized_keys/" + login;
            final String text = authorizedText(login, key, field(record, "expires"));
            if (!c.host.exists(path) || !c.host.read(path).equals(text)) {
                c.write(path, text, 0644);
            }
        }
    }

    private void authorized(String login, String key, @Nullable Object expiry) throws IOException {
        c.write("/etc/ssh/authorized_keys/" + login, authorizedText(login, key, expiry), 0644);
    }

    /** The person's own key, then each pinned key of theirs that differs from it, one per line. */
    private String authorizedText(String login, String key, @Nullable Object expiry) {
        final Instant end = FollowState.expiry(expiry);
        final String option =
                end == null
                        ? ""
                        : "expiry-time=\""
                                + DateTimeFormatter.ofPattern("uuuuMMddHHmmss'Z'")
                                        .withZone(ZoneOffset.UTC)
                                        .format(end)
                                + "\" ";
        final StringBuilder text = new StringBuilder(option).append(key).append('\n');
        final Set<String> written = new HashSet<>(Set.of(key));
        for (String each : pinned.getOrDefault(login, List.of())) {
            if (written.add(each)) {
                text.append(option).append(each).append('\n');
            }
        }
        return text.toString();
    }

    private Set<String> groupNames() throws IOException {
        final String text = c.command(List.of("getent", "group"));
        final Set<String> names = new HashSet<>();
        for (String line : text.lines().toList()) {
            final String[] row = line.split(":", -1);
            if (row.length != 4) {
                throw new HostRefusal(69, "the host's groups could not be read");
            }
            names.add(row[0]);
        }
        return names;
    }

    private void join(String login, Set<String> groups) throws IOException {
        if (groups.add("porelo-people")) {
            c.command(List.of("groupadd", "--system", "porelo-people"));
        }
        final List<String> names = new ArrayList<>();
        for (String group : List.of("kvm", "libvirt", "porelo-people")) {
            if (groups.contains(group)) {
                names.add(group);
            }
        }
        c.command(List.of("usermod", "--append", "--groups", String.join(",", names), login));
    }

    private void subids(String login) throws IOException {
        for (String kind : List.of("subuid", "subgid")) {
            final String interval = range(login, kind);
            if (interval != null) {
                c.command(
                        List.of(
                                "usermod",
                                kind.equals("subuid") ? "--add-subuids" : "--add-subgids",
                                interval,
                                login));
            }
        }
    }

    private record SubordinateRange(String login, long first, long count) {}

    private List<SubordinateRange> ranges(String kind) {
        final List<SubordinateRange> result = new ArrayList<>();
        for (String line : c.host.read("/etc/" + kind).lines().toList()) {
            final String[] row = line.split(":", -1);
            if (row.length != 3
                    || !row[0].matches("[a-zA-Z0-9_-]+")
                    || !row[1].matches("[0-9]{1,10}")
                    || !row[2].matches("[0-9]{1,10}")) {
                throw new HostRefusal(69, kind + " holds a malformed subordinate ID range");
            }
            final long first = Long.parseLong(row[1]), count = Long.parseLong(row[2]);
            if (count < 1 || first + count > 4294967295L) {
                throw new HostRefusal(69, kind + " holds a malformed subordinate ID range");
            }
            result.add(new SubordinateRange(row[0], first, count));
        }
        return result;
    }

    private @Nullable String range(String login, String kind) {
        long start = 100000;
        boolean held = false;
        for (var range : ranges(kind)) {
            start = Math.max(start, range.first() + range.count());
            held |= range.login().equals(login);
        }
        if (held) {
            return null;
        }
        if (start + 65536 > 4294967295L) {
            throw new HostRefusal(69, "there is no free subordinate ID range");
        }
        return start + "-" + (start + 65535);
    }

    private void admit(
            String login,
            ProjectRecords.@Nullable Person record,
            List<String> desired,
            Map<String, @Nullable Object> person)
            throws IOException {
        if (record != null && record.pending()) {
            throw new HostRefusal(69, "a lock is unfinished, so the person is not admitted again");
        }
        if (record != null && record.locked() && c.runtime.find(login) == null) {
            return;
        }
        final String key = string(person.get("ssh"));
        final Object expiry = person.get("expires");
        final Set<String> groups = groupNames();
        if (record == null) {
            if (groups.contains(login)) {
                throw new HostRefusal(65, "an organization login belongs to an existing group");
            }
            for (String path :
                    List.of(
                            "/etc/ssh/authorized_keys/" + login,
                            "/etc/porelo-host/people/" + login + ".conf",
                            "/etc/tmpfiles.d/porelo-person-" + login + ".conf")) {
                c.host.check(c.path(path), 73, false, false, -1);
            }
            c.runtime.configuration(login);
            range(login, "subuid");
            range(login, "subgid");
            c.runtime.require("useradd", "usermod", "loginctl", "systemctl");
            if (!groups.contains("porelo-people")) {
                c.runtime.require("groupadd");
            }
            c.command(
                    List.of(
                            "useradd",
                            "--create-home",
                            "--user-group",
                            "--shell",
                            "/bin/bash",
                            "--comment",
                            GECOS,
                            "--key",
                            "SUB_UID_COUNT=0",
                            "--key",
                            "SUB_GID_COUNT=0",
                            login));
            try {
                // Held before lingering brings the manager up while the host is down.
                starts().due(login, false);
                join(login, groups);
                c.command(List.of("loginctl", "enable-linger", login));
                subids(login);
                runtime(login);
                authorized(login, key, expiry);
                forgeAdmit(login);
                // Again with the record, under the starts lock: a down recorded since finds the
                // person admitted, or the person finds the down.
                starts().serialized(
                                () -> {
                                    starts().due(login, false);
                                    record(login, desired, false, key, expiry, null, null, false);
                                    return Boolean.TRUE;
                                });
            } catch (HostRefusal | IOException ex) {
                record(login, List.of(), false, key, expiry, null, null, true);
                try {
                    lock(
                            login,
                            java.util.Objects.requireNonNull(
                                    records().get(login),
                                    "Admission failure recorded the created account"),
                            "membership",
                            null);
                } catch (HostRefusal failure) {
                    ex.addSuppressed(failure);
                }
                throw new HostRefusal(
                        ex instanceof HostRefusal refusal ? refusal.exitCode() : 73,
                        (ex instanceof HostRefusal
                                        ? ex.getMessage()
                                        : "cannot read or change the host's files")
                                + "; the account is locked, and purge "
                                + login
                                + " removes it");
            }
            daemon(login);
            return;
        }
        if (!record.locked()
                && record.members()
                        .equals(
                                desired.stream()
                                        .sorted(
                                                Comparator.comparing(
                                                        v ->
                                                                v.equals("host-admin")
                                                                        ? "0"
                                                                        : "1" + v))
                                        .toList())
                && key.equals(FollowState.keyOf(record))
                && java.util.Objects.equals(
                        expiry == null ? "" : expiry, field(record, "expires"))) {
            return;
        }
        if (record.locked()) {
            // Lingering starts the manager: the person's starts are held until the record says
            // they are admitted.
            starts().due(login, true);
            forgeDrop(login, false);
            join(login, groups);
            c.command(List.of("loginctl", "enable-linger", login));
            subids(login);
            c.command(List.of("usermod", "--expiredate", "", login));
            forgeAdmit(login);
            forgeUnlock(login);
        }
        join(login, groups);
        runtime(login);
        authorized(login, key, expiry);
        if (record.locked()) {
            // The lock's reason goes in the write that keeps a down's, before the record says
            // admitted; a lift that fails leaves the person locked for the next follow.
            starts().admit(
                            login,
                            () -> {
                                record(login, desired, false, key, expiry, null, null, false);
                                return Boolean.TRUE;
                            });
        } else {
            record(login, desired, false, key, expiry, null, null, false);
        }
        if (record.locked()) {
            c.command(List.of("usermod", "--comment", GECOS, login));
            daemon(login);
        }
    }

    boolean runtime(String login) throws IOException {
        final var account = c.runtime.required(login);
        final String rule = "/etc/tmpfiles.d/porelo-person-" + login + ".conf";
        c.host.check(c.path(rule), 73, false, false, -1);
        boolean changed = false;
        final Path directory = c.path("/run/porelo-host/people/" + login);
        c.directories(ProjectFiles.parent(directory), 0755);
        if (!c.files.exists(directory)) {
            Files.createDirectory(
                    directory,
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
            // The checked parent protects this new, still root-owned directory before chown.
            Files.setAttribute(directory, "unix:mode", 0700);
            final var passwd =
                    c.run(
                            List.of("getent", "passwd", login),
                            new byte[0],
                            c.runtime.limits().machines(LOOKUP));
            final String[] fields = passwd.output().strip().split(":", -1);
            if (passwd.exitCode() != 0 || fields.length != 7 || !fields[3].matches("[0-9]{1,10}")) {
                throw new HostRefusal(69, "the person's primary group could not be read");
            }
            c.files.owner(directory, (int) account.uid(), Integer.parseInt(fields[3]));
            changed = true;
        } else {
            final var attributes = c.files.attributes(directory);
            if (!Long.valueOf(account.uid())
                            .equals(
                                    ((Number)
                                                    java.util.Objects.requireNonNull(
                                                            attributes.get("uid"),
                                                            "Unix attributes include uid"))
                                            .longValue())
                    || (((int)
                                            java.util.Objects.requireNonNull(
                                                    attributes.get("mode"),
                                                    "Unix attributes include mode"))
                                    & 0177777)
                            != 0040700) {
                throw new HostRefusal(
                        73,
                        "the forge token delivery directory is not a private directory of the person's");
            }
        }
        final Path link = directory.resolve("porelod.sock");
        final String daemon = "/run/user/" + account.uid() + "/porelo/porelod.sock";
        if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createSymbolicLink(link, Path.of(daemon));
                changed = true;
            } catch (java.nio.file.FileAlreadyExistsException ex) {
                /* The person keeps their entry. */
            }
        }
        final String content =
                "d /run/porelo-host/people/"
                        + login
                        + " 0700 "
                        + login
                        + " "
                        + login
                        + " -\nL /run/porelo-host/people/"
                        + login
                        + "/porelod.sock - - - - "
                        + daemon
                        + "\n";
        if (!c.host.exists(rule)
                || !c.host.read(rule).equals(content)
                || (((Number)
                                                Files.getAttribute(
                                                        c.path(rule),
                                                        "unix:mode",
                                                        LinkOption.NOFOLLOW_LINKS))
                                        .intValue()
                                & 07777)
                        != 0644) {
            c.write(rule, content, 0644);
            changed = true;
        }
        return changed;
    }

    private void daemon(String login) throws IOException {
        try {
            starts().due(login, false);
            c.command(
                    List.of(
                            "systemctl",
                            "start",
                            "user@" + c.runtime.required(login).uid() + ".service"));
            final var setup = c.as(login, List.of("porelo", "setup"), new byte[0]);
            if (setup.exitCode() != 0) {
                throw new HostRefusal(69, "porelo setup failed");
            }
            final var active =
                    c.as(
                            login,
                            List.of("systemctl", "--user", "is-active", "--quiet", "porelod"),
                            new byte[0]);
            if (active.exitCode() != 0) {
                throw new HostRefusal(69, "porelod is not active");
            }
        } catch (HostRefusal ex) {
            c.err.println(
                    "porelo-host: porelod of "
                            + login
                            + " is not running ("
                            + ex.getMessage()
                            + "); 'porelo setup' as "
                            + login
                            + " starts it");
        }
    }

    Set<String> forgeUsers(String account) throws IOException {
        final var result = c.runtime.admin(account, "list");
        final List<String> lines = result.output().lines().toList();
        if (result.exitCode() != 0
                || lines.isEmpty()
                || !lines.getFirst().matches("ID\\s+Username\\s+Email\\b.*")) {
            throw new HostRefusal(69, "Forgejo answered no valid user list");
        }
        final Set<String> users = new HashSet<>();
        for (String line : lines.subList(1, lines.size())) {
            final String[] row = line.strip().split("\\s+");
            if (row.length < 3 || !row[0].matches("[0-9]+")) {
                throw new HostRefusal(69, "Forgejo answered no valid user list");
            }
            users.add(row[1]);
        }
        return users;
    }

    private void forgeAdmit(String login) throws IOException {
        final var config = c.runtime.configuration(login);
        if (config == null) {
            return;
        }
        final Set<String> users = forgeUsers(config.account());
        final String domain = c.setting("/etc/porelo-host/forge.conf", "name");
        if (!domain.matches("[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?")) {
            throw new HostRefusal(69, "forge.conf names no valid name");
        }
        for (String identity : config.identities().subList(0, 2)) {
            if (!users.contains(identity)
                    && c.runtime
                                    .admin(
                                            config.account(),
                                            "create",
                                            "--username",
                                            identity,
                                            "--email",
                                            identity + "@" + domain,
                                            "--random-password",
                                            "--must-change-password=false")
                                    .exitCode()
                            != 0) {
                throw new HostRefusal(69, "Forgejo could not create the person's identity");
            }
        }
    }

    private void forgeUnlock(String login) throws IOException {
        final var config = c.runtime.configuration(login);
        if (config == null) {
            return;
        }
        final Set<String> users = forgeUsers(config.account());
        try (var session = c.runtime.session(login)) {
            for (String identity : config.identities()) {
                if (users.contains(identity)) {
                    session.forge()
                            .requestUser(
                                    "PATCH",
                                    identity,
                                    200,
                                    Map.of(
                                            "login_name",
                                            identity,
                                            "source_id",
                                            0,
                                            "prohibit_login",
                                            false));
                }
            }
        } catch (LocalForge.Refusal ex) {
            throw new HostRefusal(
                    69,
                    java.util.Objects.requireNonNull(
                            ex.getMessage(), "The forge's refusal carries a safe diagnostic"));
        }
    }

    private void forgeDrop(String login, boolean purge) throws IOException {
        final var config = c.runtime.configuration(login);
        if (config == null) {
            return;
        }
        final Set<String> users = forgeUsers(config.account());
        try (var session = c.runtime.session(login)) {
            for (String identity : config.identities()) {
                if (users.contains(identity)) {
                    session.drop(identity, null);
                    if (purge) {
                        session.forge().requestUser("DELETE", identity, 204, null);
                    }
                }
            }
        } catch (LocalForge.Refusal ex) {
            throw new HostRefusal(
                    69,
                    java.util.Objects.requireNonNull(
                            ex.getMessage(), "The forge's refusal carries a safe diagnostic"));
        }
    }

    void purge(String login) throws IOException {
        purgePreflight(login);
        final var record =
                java.util.Objects.requireNonNull(
                        records().get(login), "Only a recorded person can be purged");
        lock(login, record, "membership", field(record, "locked_on"));
        c.host.writePerson(login, true, true);
        FollowRooms.expel(c, login);
        forgeDrop(login, true);
        c.host.remove("/etc/tmpfiles.d/porelo-person-" + login + ".conf");
        c.host.removeDelivery(login, c.runtime);
        final var account = c.runtime.find(login);
        if (account != null) {
            boolean deleted = false;
            try {
                if (c.runtime.available("porelo")) {
                    // Refused and tried again when the hold cannot be written and read back.
                    starts().due(login, true);
                    c.host.writePerson(login, false, true);
                    try {
                        c.command(List.of("usermod", "--expiredate", "", login));
                        // Kept up by linger while the tasks stop: logind stops the manager of a
                        // person without a session or linger after its stop delay.
                        c.command(List.of("loginctl", "enable-linger", login));
                        c.command(
                                List.of(
                                        "systemctl",
                                        "start",
                                        "user@" + account.uid() + ".service"));
                        final var stopped =
                                c.as(
                                        login,
                                        List.of("porelo", "task", "stop", "--all"),
                                        new byte[0]);
                        if (stopped.exitCode() != 0) {
                            throw new HostRefusal(69, "porelo task stop failed");
                        }
                        final var clear =
                                c.as(
                                        login,
                                        List.of(
                                                "porelo", "vault", "clear", "--yes", "--force",
                                                "--json"),
                                        new byte[0]);
                        if (clear.exitCode() != 0
                                && !(clear.exitCode() == 1 && onlyTransports(clear.output()))) {
                            throw new HostRefusal(
                                    69,
                                    "porelo vault clear kept more than the accounts a transport keeps elsewhere");
                        }
                    } finally {
                        finishCleanup(login, account.uid());
                    }
                }
                c.command(List.of("loginctl", "disable-linger", login));
                final var ended =
                        c.run(
                                List.of("loginctl", "terminate-user", login),
                                new byte[0],
                                c.runtime.limits().machines(COMMAND));
                if (ended.exitCode() != 0 && ended.exitCode() != 1) {
                    throw new HostRefusal(69, "loginctl failed");
                }
                c.command(List.of("systemctl", "stop", "user@" + account.uid() + ".service"));
                stopped(login, account.uid());
                c.command(List.of("userdel", "--remove", login));
                deleted = true;
            } finally {
                if (!deleted) {
                    finishCleanup(login, account.uid());
                }
            }
        }
        for (String kind : List.of("subuid", "subgid")) {
            final String text = c.host.read("/etc/" + kind),
                    remaining =
                            java.util.Arrays.stream(text.split("(?<=\n)", -1))
                                    .filter(line -> !line.startsWith(login + ":"))
                                    .collect(java.util.stream.Collectors.joining());
            if (!remaining.equals(text)) {
                c.write(
                        "/etc/" + kind,
                        remaining,
                        ((Number)
                                                Files.getAttribute(
                                                        c.path("/etc/" + kind),
                                                        "unix:mode",
                                                        LinkOption.NOFOLLOW_LINKS))
                                        .intValue()
                                & 07777);
            }
        }
        final Set<String> purged = new TreeSet<>(new HostRecords(c.host).purged());
        purged.add(login);
        c.write("/etc/porelo-host/people/purged", String.join("\n", purged) + "\n", 0600);
        c.files.delete(records.person(login));
    }

    private void purgePreflight(String login) throws IOException {
        final var states = new HostRecords(c.host).read();
        final Long uid = accounts().get(login);
        if (login.equals("root")
                || uid != null && (uid < minimumUid() || !states.containsKey(login))) {
            throw new HostRefusal(
                    65,
                    "the name belongs to root, a system account or an account outside the people records");
        }
        final var state = states.get(login);
        if (state == null) {
            throw new HostRefusal(65, "the person is unknown to the people records");
        }
        if (!state.members().isEmpty()) {
            throw new HostRefusal(65, "the person is still listed in the host's people records");
        }
        if (!state.locked() && !state.pending()) {
            throw new HostRefusal(65, "the person must be locked before purge");
        }
        final var day = state.lockedOn();
        if (day == null || LocalDate.now(c.clock).isBefore(day.plusDays(7))) {
            throw new HostRefusal(65, "the person's seven-day purge is not due");
        }
        HostPeople.unlisted(c, login);
        for (String kind : List.of("subuid", "subgid")) {
            ranges(kind);
            c.host.check(c.path("/etc/" + kind), 73, true, false, -1);
        }
        c.runtime.require("gpasswd");
        if (uid != null) {
            c.runtime.require("loginctl", "usermod", "systemctl", "userdel");
            if (c.runtime.available("porelo")) {
                c.runtime.require("runuser", "env");
            }
        }
    }

    private void finishCleanup(String login, long uid) throws IOException {
        try {
            c.command(List.of("usermod", "--expiredate", "1", login));
        } finally {
            try {
                c.command(List.of("loginctl", "disable-linger", login));
            } finally {
                c.command(List.of("systemctl", "stop", "user@" + uid + ".service"));
            }
        }
        c.host.writePerson(login, true, true);
    }

    /**
     * Waits until the person's manager is inactive, stopping it again while it is not: userdel
     * refuses a person with processes left. Bounded by {@value #MANAGER_STOPS} stops, each as long
     * as one command may take.
     */
    private void stopped(String login, long uid) throws IOException {
        final String unit = "user@" + uid + ".service";
        for (int stop = 0; ; stop++) {
            final String state =
                    c.run(
                                    List.of("systemctl", "is-active", unit),
                                    new byte[0],
                                    c.runtime.limits().machines(COMMAND))
                            .output()
                            .strip();
            if (state.equals("inactive") || state.equals("failed")) {
                return;
            }
            if (stop == MANAGER_STOPS) {
                throw new HostRefusal(
                        69,
                        "the user manager of "
                                + login
                                + " is still "
                                + (state.matches("[a-z-]{1,32}") ? state : "not inactive")
                                + " after its stop; the purge is tried again later");
            }
            c.command(List.of("systemctl", "stop", unit));
        }
    }

    private static boolean onlyTransports(String json) {
        final Object parsed =
                ProjectRecords.json(json, "porelo vault clear answered no valid JSON", 69);
        if (!(parsed instanceof Map<?, ?> map)
                || !Boolean.FALSE.equals(map.get("refused"))
                || !(map.get("items") instanceof List<?> items)) {
            return false;
        }
        final List<?> kept =
                items.stream()
                        .filter(
                                value ->
                                        value instanceof Map<?, ?> row
                                                && "NOT_REMOVED".equals(row.get("status")))
                        .toList();
        return !kept.isEmpty()
                && kept.stream()
                        .allMatch(
                                value ->
                                        value instanceof Map<?, ?> row
                                                && (java.util.Arrays.asList(
                                                                        "transport", "conversation")
                                                                .contains(row.get("kind"))
                                                        || row.get("transport")
                                                                        instanceof String transport
                                                                && !transport.isEmpty()));
    }

    private void groups() throws IOException {
        final var persons = records();
        final Set<String> desired = new TreeSet<>();
        persons.forEach(
                (login, p) -> {
                    if (!p.locked() && !p.pending() && !p.members().isEmpty()) {
                        desired.add(login);
                    }
                });
        final String groups = c.command(List.of("getent", "group"));
        final Set<String> names = new HashSet<>(), current = new TreeSet<>();
        for (String line : groups.lines().toList()) {
            final String[] row = line.split(":", -1);
            if (row.length != 4) {
                throw new HostRefusal(69, "the host's groups could not be read");
            }
            names.add(row[0]);
            if (row[0].equals("porelo-people") && !row[3].isEmpty()) {
                current.addAll(List.of(row[3].split(",")));
            }
        }
        for (String login : current) {
            if (!desired.contains(login)) {
                if (!login.matches("[a-z_][a-z0-9_-]{0,31}")) {
                    throw new HostRefusal(65, "porelo-people holds an invalid login");
                }
                c.command(List.of("gpasswd", "--delete", login, "porelo-people"));
            }
        }
        for (String login : desired) {
            if (!current.contains(login)) {
                join(login, names);
            }
            renewManager(login, groups);
        }
    }

    /**
     * Keeps the host admins' group to exactly the admitted persons marked host admin, creating it
     * when missing; anyone else in it, a person no longer marked among them, leaves it.
     *
     * @return The group's id, for the status view it reads.
     */
    int hostAdmins() throws IOException {
        adminWithKey = false;
        final var accounts = accounts();
        final Set<String> desired = new TreeSet<>();
        records()
                .forEach(
                        (login, p) -> {
                            if (!p.locked()
                                    && !p.pending()
                                    && p.members().contains("host-admin")
                                    && accounts.containsKey(login)) {
                                desired.add(login);
                            }
                        });
        List<String> row = adminsRow();
        if (row == null) {
            c.command(List.of("groupadd", "--system", HostStatusView.ADMINS));
            row = adminsRow();
            if (row == null) {
                throw new HostRefusal(69, "groupadd made no " + HostStatusView.ADMINS + " group");
            }
        }
        if (!row.get(2).matches("[0-9]{1,9}")) {
            throw new HostRefusal(69, "the host's groups could not be read");
        }
        final Set<String> current = new TreeSet<>();
        if (!row.get(3).isEmpty()) {
            current.addAll(List.of(row.get(3).split(",")));
        }
        for (String login : current) {
            if (!desired.contains(login)) {
                if (!login.matches("[a-z_][a-z0-9_-]{0,31}")) {
                    throw new HostRefusal(65, HostStatusView.ADMINS + " holds an invalid login");
                }
                c.command(List.of("gpasswd", "--delete", login, HostStatusView.ADMINS));
            }
        }
        for (String login : desired) {
            if (!current.contains(login)) {
                c.command(List.of("gpasswd", "--add", login, HostStatusView.ADMINS));
            }
        }
        adminWithKey = anyCanLogIn(desired);
        return Integer.parseInt(row.get(2));
    }

    /**
     * Whether this follow's {@link #hostAdmins()} left a member of the admins' group whose key file
     * holds one of their pinned keys: only then may root's key login close.
     */
    boolean adminWithKey() {
        return adminWithKey;
    }

    /**
     * Whether a member of the admins' group as it stands can log in as themselves: read before a
     * pass fetches, so a pass that cannot fetch still gives root's login back when none can.
     */
    boolean memberCanLogIn() throws IOException {
        final List<String> row = adminsRow();
        return row != null && !row.get(3).isEmpty() && anyCanLogIn(List.of(row.get(3).split(",")));
    }

    /**
     * Whether one of the logins can log in with a pinned key of theirs: a login shell, a plain key
     * file of root's alone, and a line holding that key whose expiry, if any, has not passed. The
     * collection reads the same condition before it closes root's login.
     */
    private boolean anyCanLogIn(java.util.Collection<String> logins) throws IOException {
        final Map<String, String> shells = shells();
        for (String login : logins) {
            final String shell = shells.get(login);
            final List<String> keys = pinned.getOrDefault(login, List.of());
            if (shell == null
                    || shell.isEmpty()
                    || shell.endsWith("/nologin")
                    || shell.endsWith("/false")
                    || keys.isEmpty()) {
                continue;
            }
            final String path = "/etc/ssh/authorized_keys/" + login;
            try {
                if (!c.host.check(c.path(path), 69, false, false, -1)) {
                    continue;
                }
            } catch (HostRefusal ex) {
                continue;
            }
            for (String line : c.host.read(path).lines().toList()) {
                if (keys.stream().anyMatch(line::endsWith) && !expired(line)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean expired(String line) {
        if (!line.startsWith("expiry-time=\"")) {
            return false;
        }
        final int end = line.indexOf('"', "expiry-time=\"".length());
        try {
            return !java.time.LocalDateTime.parse(
                            line.substring("expiry-time=\"".length(), end),
                            DateTimeFormatter.ofPattern("uuuuMMddHHmmss'Z'"))
                    .toInstant(ZoneOffset.UTC)
                    .isAfter(c.clock.instant());
        } catch (RuntimeException ex) {
            return true;
        }
    }

    private Map<String, String> shells() throws IOException {
        final var result =
                c.run(
                        List.of("getent", "passwd"),
                        new byte[0],
                        c.runtime.limits().machines(LOOKUP));
        if (result.exitCode() != 0) {
            throw new HostRefusal(69, "the host's accounts could not be read");
        }
        final Map<String, String> shells = new TreeMap<>();
        for (String line : result.output().lines().toList()) {
            final String[] fields = line.split(":", -1);
            if (fields.length == 7) {
                shells.put(fields[0], fields[6]);
            }
        }
        return shells;
    }

    private @Nullable List<String> adminsRow() throws IOException {
        List<String> found = null;
        for (String line : c.command(List.of("getent", "group")).lines().toList()) {
            final String[] row = line.split(":", -1);
            if (row.length != 4) {
                throw new HostRefusal(69, "the host's groups could not be read");
            }
            if (row[0].equals(HostStatusView.ADMINS)) {
                found = List.of(row);
            }
        }
        return found;
    }

    private void renewManager(String login, String groups) throws IOException {
        final String uid = "" + c.runtime.required(login).uid();
        final var shown =
                c.run(
                        List.of(
                                "systemctl",
                                "show",
                                "--property=MainPID",
                                "--value",
                                "user@" + uid + ".service"),
                        new byte[0],
                        c.runtime.limits().machines(COMMAND));
        final String pid = shown.output().strip();
        if (shown.exitCode() != 0 || !pid.matches("[1-9][0-9]*")) {
            return;
        }
        final String gid =
                groups.lines()
                        .filter(line -> line.startsWith("porelo-people:"))
                        .map(line -> line.split(":")[2])
                        .findFirst()
                        .orElse("");
        final Path status = c.path("/proc/" + pid + "/status");
        final String text;
        try (var stream = Files.newInputStream(status)) {
            final byte[] bytes = stream.readNBytes(65537);
            if (bytes.length > 65536) {
                return;
            }
            text = new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return;
        }
        final var held = text.lines().filter(line -> line.startsWith("Groups:")).findFirst();
        if (held.isEmpty() || List.of(held.get().split("\\s+")).contains(gid)) {
            return;
        }
        try {
            final var conmon =
                    c.run(
                            List.of("pgrep", "-u", login, "-x", "conmon"),
                            new byte[0],
                            c.runtime.limits().machines(COMMAND));
            if (conmon.exitCode() == 0) {
                c.err.println(
                        "porelo-host: porelod of "
                                + login
                                + " lacks porelo-people until their tasks end; the follow after that restarts it");
                return;
            }
            if (conmon.exitCode() != 1) {
                throw new HostRefusal(69, "pgrep failed");
            }
            starts().due(login, false);
            c.command(List.of("systemctl", "restart", "user@" + uid + ".service"));
            daemon(login);
        } catch (HostRefusal ex) {
            c.err.println(
                    "porelo-host: porelod of "
                            + login
                            + " lacks porelo-people and was not restarted ("
                            + ex.getMessage()
                            + ")");
        }
    }
}
