package org.fuin.porelo.host;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.jspecify.annotations.Nullable;

/**
 * Takes a repository whose read key the host carries from central with that key alone: no token of
 * central's forge, no request to its API and no workflow run.
 *
 * <p>It fills the repository in the account of the forge's administrator, which no member reaches,
 * under a name of its own, and hands it to the project once it is whole and every push to it is
 * judged. So two landings never want one place, and what stands in the project is never half a
 * repository.
 *
 * <p>A record beside the project's read keys holds that name, the forge's id of the repository once
 * the forge has made it, and the refs the landing brings. It is written before the repository is
 * made and deleted once everything is settled, so it alone proves that a repository belongs to an
 * unfinished landing.
 */
final class ProjectLanding {
    /** The record's name before its repository's: no repository, so no key, starts with a dot. */
    static final String RECORD = ".landing-";

    /** The folders of the projects' read keys, below the host's settings. */
    private static final String PROJECTS = "organization/read/projects";

    static final String REF_FORMAT = "--format=%(objectname) %(refname)";

    /** The fetch of every branch and tag from central, and their push into the local forge. */
    static final Duration TRANSFER = Duration.ofMinutes(10);

    /** A local git step on the scratch repository. */
    private static final Duration LOCAL_GIT = Duration.ofSeconds(30);

    /** The forge's own account the host administers it with, which no member reaches. */
    private static final String PUSHER = "porelo-admin";

    private final ProjectFiles files;
    private final ProjectRuntime runtime;
    private final ProjectReadKeys keys;
    private final ProjectForgePort forgePort;
    private final Arming arming;

    /** Puts the judge of every push before a repository and records what it held until then. */
    interface Arming {
        /**
         * Arms one repository where it stands.
         *
         * @param stands Where the forge holds the repository now.
         * @param place The place whose ledger takes the record: the one it will have.
         * @param objects What the landing brought: only what they reach is recorded as migrated.
         */
        void arm(Place stands, Place place, java.util.Collection<String> objects)
                throws IOException;
    }

    ProjectLanding(ProjectFiles files, ProjectRuntime runtime, Arming arming) {
        this.arming = arming;
        this.files = files;
        this.runtime = runtime;
        keys = new ProjectReadKeys(files, runtime);
        forgePort = new ProjectForgePort(files, FeatureLocks.at(files.at(Features.DIRECTORY)));
    }

    /** A repository's owner and name on this host's forge, and the account the forge runs as. */
    record Place(String account, String owner, String name) {
        String route() {
            return "/repos/" + owner + "/" + name;
        }

        /** Another place of the same forge. */
        Place at(String otherOwner, String otherName) {
            return new Place(account, otherOwner, otherName);
        }

        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }

    /**
     * What a landing has written down.
     *
     * @param filling The name of its own it fills the repository under.
     * @param id The forge's id of the repository, or 0 while the forge has not answered with it.
     * @param refs The refs it brings, as git lists them.
     */
    private record Begun(String filling, long id, String refs) {
        private static final java.util.regex.Pattern TEXT =
                java.util.regex.Pattern.compile(
                        "name (landing-[0-9a-f]{16})\n(?:id ([1-9][0-9]{0,17})\n)?(.*)",
                        java.util.regex.Pattern.DOTALL);

        static Begun under(String filling, String refs) {
            return new Begun(filling, 0, refs);
        }

        Begun made(long as) {
            return new Begun(filling, as, refs);
        }

        String text() {
            return "name " + filling + "\n" + (id == 0 ? "" : "id " + id + "\n") + refs;
        }

        static @Nullable Begun read(ProjectFiles files, String project, String repository)
                throws IOException {
            if (!unfinished(files, project, repository)) {
                return null;
            }
            final Path record = record(files, project, repository);
            final Begun begun = parsed(record);
            if (begun == null) {
                throw new HostRefusal(69, record + " is no record of a landing");
            }
            return begun;
        }

        /** What a record says, or null where it is none a landing wrote. */
        private static @Nullable Begun parsed(Path record) throws IOException {
            // Unbounded: a repository's refs are as many as central holds.
            final java.util.regex.Matcher text = TEXT.matcher(Files.readString(record));
            if (!text.matches()) {
                return null;
            }
            final String id = text.group(2);
            return new Begun(text.group(1), id == null ? 0 : Long.parseLong(id), text.group(3));
        }
    }

    /** A repository as the forge answers it. */
    private record Standing(long id, String owner, String name) {
        /** The repository at a route, or null where none is; an address left behind is none. */
        static @Nullable Standing at(LocalForge forge, String route) {
            final Object answer = forge.request("GET", route, null, 200, 301, 404);
            return answer == null ? null : of(answer);
        }

        static @Nullable Standing byId(LocalForge forge, long id) {
            return at(forge, "/repositories/" + id);
        }

        static Standing of(@Nullable Object answer) {
            if (answer instanceof Map<?, ?> repository
                    && repository.get("id") instanceof Number id
                    && id.longValue() > 0
                    && repository.get("name") instanceof String name
                    && name.matches(ProjectRecords.REPOSITORY)
                    && repository.get("owner") instanceof Map<?, ?> account
                    && account.get("login") instanceof String owner
                    && owner.matches(ProjectRecords.REPOSITORY)) {
                return new Standing(id.longValue(), owner, name);
            }
            throw new HostRefusal(69, "the forge answered a repository without an id or a place");
        }
    }

    /**
     * Returns whether a landing of a repository began and did not end, so what the local forge
     * holds of it may be incomplete and main may still take a push.
     */
    static boolean unfinished(ProjectFiles files, String project, String repository)
            throws IOException {
        final Path record = record(files, project, repository);
        if (!files.exists(record)) {
            return false;
        }
        files.trusted(record, true);
        return true;
    }

    /** Returns whether the repository with this id is the one an unfinished landing made. */
    static boolean made(ProjectFiles files, String project, String repository, @Nullable Object id)
            throws IOException {
        final Begun begun = Begun.read(files, project, repository);
        return begun != null
                && begun.id() != 0
                && id instanceof Number number
                && number.longValue() == begun.id();
    }

    /**
     * The names, in lower case, under which a project's unfinished landings fill their
     * repositories. One that stands in the project under such a name is on its way to being
     * deleted, and nothing but that is done to it or said of it.
     */
    static Set<String> fillings(ProjectFiles files, ProjectReadKeys.Manifest manifest)
            throws IOException {
        final String project = manifest.directory().getFileName().toString();
        final Set<String> names = new java.util.TreeSet<>();
        for (var entry : manifest.entries()) {
            final String repository = ProjectReadKeys.name(entry);
            // One that does not read stops its own landing, not its whole project.
            final Begun begun =
                    unfinished(files, project, repository)
                            ? Begun.parsed(record(files, project, repository))
                            : null;
            if (begun != null) {
                names.add(ProjectReadKeys.lower(begun.filling()));
            }
        }
        return names;
    }

    /** Drops the record of a repository the local forge no longer holds. */
    static void forget(ProjectFiles files, String project, String repository) throws IOException {
        files.delete(record(files, project, repository));
    }

    private static Path record(ProjectFiles files, String project, String repository) {
        return files.etc.resolve(
                PROJECTS + "/" + project + "/" + RECORD + ProjectReadKeys.lower(repository));
    }

    void land(LocalForge forge, String project, ProjectAddress address) throws IOException {
        keys.organizationOrigin(address.origin(), "migration");
        final ProjectReadKeys.Manifest manifest = keys.manifest(project);
        final Map<String, @Nullable Object> item = carried(manifest, address);
        final String ssh = keys.ssh(manifest.directory(), item);
        final ProjectRecords records = new ProjectRecords(files);
        final Map<String, String> values = records.values(records.conf(), 69);
        final Place place =
                new Place(
                        ProjectRecords.setting(
                                values, "account", ProjectRecords.ACCOUNT, records.conf(), 69),
                        project,
                        address.repository());
        final boolean held = forge.request("GET", place.route(), null, 200, 404) != null;
        final Begun begun = Begun.read(files, project, place.name());
        if (begun == null) {
            if (held) {
                if (item.containsKey(ProjectReadKeys.TAKEN_OFF)) {
                    throw new HostRefusal(
                            69,
                            "the local forge has no migration from the project's central address");
                }
                ProjectMigration.arrange(forge, place.route());
                return;
            }
        } else {
            final Standing own = begun.id() == 0 ? null : Standing.byId(forge, begun.id());
            if (own != null && own.owner().equals(project) && !own.name().equals(begun.filling())) {
                finish(forge, place, own);
                return;
            }
            if (held) {
                throw new HostRefusal(
                        69,
                        place
                                + " is not the repository its unfinished migration made; keeping"
                                + " it");
            }
        }
        final String port = ProjectForgePort.port(records, values);
        try (var scratch = runtime.scratch(files, ProjectScratch.LANDING)) {
            final Path copy = scratch.folder().resolve("central.git");
            fetch(copy, ProjectAddress.parse(ProjectReadKeys.address(item)), ssh);
            final String listed =
                    keys.git(
                            List.of("--git-dir=" + copy, "for-each-ref", REF_FORMAT),
                            scratch.environment(),
                            runtime.limits().machines(LOCAL_GIT));
            final Map<String, String> refs = parse(listed, "the fetched copy");
            try (ProjectRuntime.Session own =
                    runtime.unbudgeted().projectSession(values, records.conf())) {
                if (begun != null) {
                    discard(files, runtime, forge, place, begun);
                }
                // A run that ended between the deletion and its ledger's left one that would hide
                // the new repository's history.
                ProjectArrivals.forget(files, runtime, project, place.name());
                // A making without an answer may still end, so its name stays the landing's.
                final Begun next =
                        Begun.under(
                                begun != null && begun.id() == 0 ? begun.filling() : ownName(),
                                listed);
                write(place, next);
                make(forge, own, place, next, port, copy, refs);
            }
        }
    }

    /**
     * The entry of a repository the host carries a read key for, at the address asked for. That
     * address may name no port of central's ssh, so the fetch takes the entry's own.
     */
    private static Map<String, @Nullable Object> carried(
            ProjectReadKeys.Manifest manifest, ProjectAddress address) {
        final Map<String, @Nullable Object> item =
                ProjectCopies.requireKey(manifest, address.repository());
        if (!ProjectAddress.parse(ProjectReadKeys.address(item)).https().equals(address.https())) {
            throw new HostRefusal(
                    65,
                    "the project's recorded central address differs; keeping the existing repository");
        }
        return item;
    }

    /** Fetches central's branches and tags alone; git's own words stay out of a refusal. */
    private void fetch(Path copy, ProjectAddress address, String ssh) throws IOException {
        final String name = address.repository();
        final String silent = "the central forge did not answer the fetch of " + name;
        final HostPrograms.Result fetched;
        try {
            fetched =
                    keys.fromCentral(
                            name,
                            List.of(
                                    "-c",
                                    "transfer.fsckObjects=true",
                                    "-c",
                                    "gc.auto=0",
                                    "-c",
                                    "maintenance.auto=false",
                                    "clone",
                                    "-q",
                                    "--bare",
                                    "--",
                                    address.ssh(),
                                    copy.toString()),
                            Map.of("GIT_SSH_COMMAND", ssh),
                            runtime.limits().services(TRANSFER));
        } catch (IOException ex) {
            throw new HostRefusal(
                    69,
                    HostPrograms.timedOut(ex)
                            ? silent + " within its time limit"
                            : "the fetch of " + name + " from the central forge did not complete");
        }
        if (fetched.exitCode() == 0) {
            return;
        }
        if (fetched.error().contains("Permission denied (publickey")) {
            throw new HostRefusal(
                    69, "the central forge refused the project's read key for " + name);
        }
        // ssh starts a line with its own name when it found no way to the server.
        throw new HostRefusal(
                69,
                fetched.error().lines().anyMatch(line -> line.startsWith("ssh: "))
                        ? silent
                        : "the fetch of "
                                + name
                                + " from the central forge failed (git exit "
                                + fetched.exitCode()
                                + ")");
    }

    private static String ownName() {
        final byte[] random = new byte[8];
        new java.security.SecureRandom().nextBytes(random);
        return "landing-" + java.util.HexFormat.of().formatHex(random);
    }

    private void write(Place place, Begun begun) throws IOException {
        files.publish(record(files, place.owner(), place.name()), ".repositories-", begun.text());
    }

    /** Makes the repository, fills it and hands it to the project, or removes what it made. */
    private void make(
            LocalForge forge,
            ProjectRuntime.Session own,
            Place place,
            Begun begun,
            String port,
            Path copy,
            Map<String, String> refs)
            throws IOException {
        final Object answer;
        try {
            answer =
                    forge.request(
                            "POST",
                            "/admin/users/" + PUSHER + "/repos",
                            ProjectRecords.object(
                                    "name",
                                    begun.filling(),
                                    "private",
                                    true,
                                    "auto_init",
                                    false,
                                    "default_branch",
                                    "main"),
                            201);
        } catch (LocalForge.Refusal ex) {
            undo(own, place, begun, ex, false);
            throw ex;
        }
        Begun made = begun;
        final Standing handed;
        try {
            made = begun.made(Standing.of(answer).id());
            write(place, made);
            final Place filling = place.at(PUSHER, begun.filling());
            actions(forge, filling, false);
            if (!refs.isEmpty()) {
                push(own, place, filling, port, copy);
            }
            close(forge, filling, false);
            if (!refs(runtime, filling).equals(refs)) {
                throw new HostRefusal(
                        69, "the refs of " + place + " are not the ones fetched from central");
            }
            arming.arm(filling, place, refs.values());
            ProjectMigration.settings(forge, filling.route());
            runtime.settleForge(place.account());
            actions(forge, filling, true);
            handed = handOver(forge, place, filling, made);
        } catch (RuntimeException | IOException ex) {
            undo(own, place, made, ex, true);
            throw ex;
        }
        finish(forge, place, handed);
    }

    /**
     * Gives the filled repository its name and the project: the forge moves it whole, so a member
     * sees it with the judge before it or not at all.
     */
    private Standing handOver(LocalForge forge, Place place, Place filling, Begun made)
            throws IOException {
        final Place named = place.at(PUSHER, place.name());
        vacate(forge, named);
        forge.request("PATCH", filling.route(), ProjectRecords.object("name", place.name()), 200);
        transfer(forge, named, place.owner());
        final Standing handed = Standing.byId(forge, made.id());
        if (handed == null || !handed.owner().equals(place.owner())) {
            throw new HostRefusal(69, "the forge did not hand " + place + " to its project");
        }
        return handed;
    }

    /**
     * Frees a repository's name in the administrator's account: a landing of another project that
     * ended between the naming and the hand-over left its repository there, and gets the name of
     * its own back, under which it stood before.
     */
    private void vacate(LocalForge forge, Place named) throws IOException {
        final Standing there = Standing.at(forge, named.route());
        if (there == null) {
            return;
        }
        for (Path project : files.list(files.etc.resolve(PROJECTS))) {
            final Begun other = Begun.read(files, project.getFileName().toString(), named.name());
            if (other != null && other.id() == there.id()) {
                forge.request(
                        "PATCH",
                        named.route(),
                        ProjectRecords.object("name", other.filling()),
                        200);
                return;
            }
        }
        throw new HostRefusal(
                69, "the forge holds " + named + ", which no migration made; keeping it");
    }

    /** Ends the landing of a repository the project has: whole, and every push to it judged. */
    private void finish(LocalForge forge, Place place, Standing handed) throws IOException {
        try {
            // The administrator's account has no teams, so only here the rule can name them.
            close(forge, place.at(handed.owner(), handed.name()), true);
        } catch (RuntimeException ex) {
            throw left(place, ex, null);
        }
        settled(place);
    }

    /** Ends a landing whose repository is whole: nothing but this says so. */
    private void settled(Place place) {
        try {
            final ProjectReadKeys.Manifest manifest = keys.manifest(place.owner());
            final Map<String, @Nullable Object> item = manifest.find(place.name(), false);
            if (item != null && item.remove(ProjectReadKeys.TAKEN_OFF) != null) {
                keys.writeManifest(manifest);
            }
            forget(files, place.owner(), place.name());
        } catch (RuntimeException | IOException ex) {
            throw left(place, ex, null);
        }
    }

    /** Pushes every branch and tag at once, with a token that ends with the push. */
    private void push(
            ProjectRuntime.Session own, Place place, Place filling, String port, Path copy)
            throws IOException {
        final String tokenName = ProjectRuntime.tokenName("porelo-host-landing-push-");
        final HostPrograms.Result pushed;
        try (Closeable _ = () -> uninterrupted(() -> own.drop(PUSHER, Set.of(tokenName)))) {
            final char[] token =
                    runtime.token(place.account(), PUSHER, tokenName, "write:repository");
            try {
                pushed =
                        forgePort.held(
                                filling.owner(),
                                filling.name(),
                                port,
                                "the migration",
                                address -> {
                                    final var lent =
                                            new java.util.LinkedHashMap<>(
                                                    ProjectForgePort.credential(PUSHER, token));
                                    lent.putAll(ProjectScratch.environment(copy));
                                    return keys.run(
                                            List.of(
                                                    "--git-dir=" + copy,
                                                    "push",
                                                    "--quiet",
                                                    "--atomic",
                                                    "--",
                                                    address,
                                                    "refs/heads/*:refs/heads/*",
                                                    "refs/tags/*:refs/tags/*"),
                                            lent,
                                            runtime.limits().services(TRANSFER));
                                });
            } catch (IOException ex) {
                throw new HostRefusal(
                        69, "the push into the local forge's " + place + " did not complete");
            } finally {
                Arrays.fill(token, '\0');
            }
        }
        if (pushed.exitCode() != 0) {
            throw new HostRefusal(
                    69,
                    "the local forge did not take the push into "
                            + place
                            + " (git exit "
                            + pushed.exitCode()
                            + ")"
                            + pushed.words());
        }
    }

    /**
     * Closes main to every push, whatever rule stands.
     *
     * @param project Whether a project has the repository, whose teams approve and merge. Without
     *     one nobody does.
     */
    private static void close(LocalForge forge, Place stands, boolean project) {
        final Map<String, @Nullable Object> closed = ProjectMigration.rule();
        if (!project) {
            closed.remove("approvals_whitelist_teams");
            closed.remove("merge_whitelist_teams");
        }
        final String rules = stands.route() + "/branch_protections";
        if (forge.request("GET", rules + "/main", null, 200, 404) == null) {
            forge.request("POST", rules, closed, 201);
        } else {
            closed.remove("rule_name");
            forge.request("PATCH", rules + "/main", closed, 200);
        }
    }

    private static void actions(LocalForge forge, Place place, boolean on) {
        forge.request("PATCH", place.route(), ProjectRecords.object("has_actions", on), 200);
    }

    /**
     * Runs outside the caller's deadline, since it must happen after that ran out too.
     *
     * @param made Whether the forge said that it made the repository. Without that word it may make
     *     it after this look, so the record stays for the next run.
     */
    private void undo(
            ProjectRuntime.Session own, Place place, Begun begun, Exception cause, boolean made)
            throws IOException {
        uninterrupted(
                () -> {
                    try {
                        discard(files, runtime.unbudgeted(), own.forge(), place, begun);
                        if (made) {
                            forget(files, place.owner(), place.name());
                        }
                    } catch (RuntimeException | IOException failed) {
                        throw left(place, cause, failed);
                    }
                });
    }

    /**
     * Deletes what an unfinished landing of a repository left outside its project, for a caller
     * that takes the repository off. The record stays, and is to go last.
     */
    static void discard(
            ProjectFiles files,
            ProjectRuntime runtime,
            LocalForge forge,
            String account,
            String project,
            String repository)
            throws IOException {
        final Begun begun = Begun.read(files, project, repository);
        if (begun != null) {
            discard(files, runtime, forge, new Place(account, project, repository), begun);
        }
    }

    /**
     * Deletes the repository of an unfinished landing. Nobody but the landing could write to it
     * while it stood in the administrator's account; anywhere else it is kept.
     *
     * <p>The forge deletes what stands in an account only by a right over the whole account, which
     * the host's token has not. So it is moved into its project first, under the landing's own name
     * and archived: one that stands there under it is no landed repository but one to delete, and
     * takes no push.
     */
    private static void discard(
            ProjectFiles files, ProjectRuntime runtime, LocalForge forge, Place place, Begun begun)
            throws IOException {
        final Standing own =
                begun.id() == 0 ? unnamed(forge, place, begun) : Standing.byId(forge, begun.id());
        if (own == null) {
            return;
        }
        final Place stands = place.at(own.owner(), own.name());
        final Place leaving = place.at(place.owner(), begun.filling());
        if (!own.owner().equals(PUSHER) && !stands.equals(leaving)) {
            throw new HostRefusal(
                    69, "the repository of its migration stands as " + stands + "; keeping it");
        }
        if (begun.id() == 0 && !refs(runtime, stands).isEmpty()) {
            throw new HostRefusal(
                    69, stands + " holds refs, which no migration brought; keeping it");
        }
        if (!stands.equals(leaving)) {
            final Place filling = place.at(PUSHER, begun.filling());
            if (!stands.equals(filling)) {
                // Under its final name it would seem handed over, were this run to end now.
                forge.request(
                        "PATCH",
                        stands.route(),
                        ProjectRecords.object("name", begun.filling()),
                        200);
            }
            // The project's members reach it there, and a push of theirs would go with it.
            forge.request("PATCH", filling.route(), ProjectRecords.object("archived", true), 200);
            transfer(forge, filling, place.owner());
        }
        forge.request("DELETE", leaving.route(), null, 204);
        if (Standing.byId(forge, own.id()) != null) {
            throw new HostRefusal(69, "the forge still holds " + stands);
        }
        // A ledger armed for the deleted repository would hide the next one's history.
        ProjectArrivals.forget(files, runtime, place.owner(), place.name());
    }

    /** What a making without an answer made, or null: it stands under the landing's own name. */
    private static @Nullable Standing unnamed(LocalForge forge, Place place, Begun begun) {
        final Standing made = Standing.at(forge, place.at(PUSHER, begun.filling()).route());
        return made != null
                ? made
                : Standing.at(forge, place.at(place.owner(), begun.filling()).route());
    }

    private static void transfer(LocalForge forge, Place from, String owner) {
        forge.request(
                "POST", from.route() + "/transfer", ProjectRecords.object("new_owner", owner), 202);
    }

    private static Map<String, String> refs(ProjectRuntime reading, Place stands)
            throws IOException {
        final HostPrograms.Result listed =
                reading.refs(stands.account(), stands.owner(), stands.name());
        if (listed.exitCode() != 0) {
            throw new HostRefusal(69, "the local forge could not list the refs of " + stands);
        }
        return parse(listed.output(), stands.toString());
    }

    private static Map<String, String> parse(String listed, String source) {
        final Map<String, String> refs = new TreeMap<>();
        for (String line : listed.lines().toList()) {
            final String[] parts = line.split(" ", 2);
            if (parts.length != 2
                    || !parts[0].matches(ProjectRecords.COMMIT)
                    || !parts[1].startsWith("refs/")
                    || refs.put(parts[1], parts[0]) != null) {
                throw new HostRefusal(69, source + " lists an invalid ref");
            }
        }
        return refs;
    }

    private static HostRefusal left(Place place, Exception cause, @Nullable Exception cleanup) {
        final HostRefusal refusal =
                new HostRefusal(
                        69,
                        said(cause)
                                + "; "
                                + place
                                + " stays unfinished on the local forge"
                                + (cleanup == null ? "" : ": " + said(cleanup)));
        refusal.addSuppressed(cause);
        return refusal;
    }

    private static String said(Exception ex) {
        return ex instanceof HostRefusal || ex instanceof LocalForge.Refusal
                ? String.valueOf(ex.getMessage())
                : ex.getClass().getSimpleName();
    }

    @FunctionalInterface
    private interface Cleanup {
        void run() throws IOException;
    }

    /** An interrupted thread can ask the forge nothing, and the cleanup must still happen. */
    private static void uninterrupted(Cleanup cleanup) throws IOException {
        final boolean interrupted = Thread.interrupted();
        try {
            cleanup.run();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
