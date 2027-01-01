package org.fuin.porelo.host;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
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
 * <p>A record beside the project's read keys names the refs a run is about to push. It is written
 * before the repository is made and deleted once everything is settled, so it alone proves that a
 * repository belongs to an unfinished landing.
 */
final class ProjectLanding {
    /** The record's name before its repository's: no repository, so no key, starts with a dot. */
    static final String RECORD = ".landing-";

    static final String REF_FORMAT = "--format=%(objectname) %(refname)";

    /** The fetch of every branch and tag from central, and their push into the local forge. */
    static final Duration TRANSFER = Duration.ofMinutes(10);

    /** A local git step on the scratch repository. */
    private static final Duration LOCAL_GIT = Duration.ofSeconds(30);

    /** The forge's own account the host administers it with, the only one that may push main. */
    private static final String PUSHER = "porelo-admin";

    private final ProjectFiles files;
    private final ProjectRuntime runtime;
    private final ProjectReadKeys keys;
    private final ProjectForgePort forgePort;
    private final Arming arming;

    /** Puts the judge of every push before a repository and records what it held until then. */
    interface Arming {
        /** Whether a repository's history is recorded, so that it lists no more of it. */
        boolean armed(String project, String repository) throws IOException;

        /**
         * Arms one repository.
         *
         * @param objects What the landing brought: only what they reach is recorded as migrated.
         */
        void arm(
                String account,
                String project,
                String repository,
                java.util.Collection<String> objects)
                throws IOException;
    }

    ProjectLanding(ProjectFiles files, ProjectRuntime runtime, Arming arming) {
        this.arming = arming;
        this.files = files;
        this.runtime = runtime;
        keys = new ProjectReadKeys(files, runtime);
        forgePort = new ProjectForgePort(files, FeatureLocks.at(files.at(Features.DIRECTORY)));
    }

    /** One repository of this host's forge, and the account the forge runs as. */
    private record Place(String account, String project, String name) {
        String route() {
            return "/repos/" + project + "/" + name;
        }

        @Override
        public String toString() {
            return project + "/" + name;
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

    /** Drops the record of a repository the local forge no longer holds. */
    static void forget(ProjectFiles files, String project, String repository) throws IOException {
        files.delete(record(files, project, repository));
    }

    private static Path record(ProjectFiles files, String project, String repository) {
        return files.etc.resolve(
                "organization/read/projects/"
                        + project
                        + "/"
                        + RECORD
                        + ProjectReadKeys.lower(repository));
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
        final boolean unfinished = unfinished(files, project, place.name());
        if (held && !unfinished) {
            if (item.containsKey(ProjectReadKeys.TAKEN_OFF)) {
                throw new HostRefusal(
                        69, "the local forge has no migration from the project's central address");
            }
            ProjectMigration.arrange(forge, place.route());
            return;
        }
        if (held) {
            final Map<String, String> recorded = recorded(place);
            final Map<String, String> present = refs(runtime, place);
            // An armed one was whole, and what came since stands before the judge.
            final boolean whole =
                    present.equals(recorded)
                            || present.keySet().containsAll(recorded.keySet())
                                    && arming.armed(project, place.name());
            if (!whole) {
                ownRefs(forge, place, present, recorded);
            } else {
                try {
                    settle(forge, place, present, recorded);
                } catch (RuntimeException | IOException ex) {
                    throw left(place, ex, null);
                }
                settled(place);
                return;
            }
        } else {
            // A run that ended between the deletion and its ledger's left one that would hide the
            // new repository's history.
            ProjectArrivals.forget(files, runtime, project, place.name());
            forget(files, project, place.name());
        }
        final String port = ProjectForgePort.port(records, values);
        final Path scratch =
                Files.createTempDirectory(
                        files.at("/tmp"),
                        "porelo-project-landing-",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        try {
            Files.setPosixFilePermissions(scratch, PosixFilePermissions.fromString("rwx------"));
            final Path copy = scratch.resolve("central.git");
            fetch(copy, ProjectAddress.parse(ProjectReadKeys.address(item)), ssh);
            final String listed =
                    keys.git(
                            List.of("--git-dir=" + copy, "for-each-ref", REF_FORMAT),
                            Map.of(),
                            runtime.limits().machines(LOCAL_GIT));
            final Map<String, String> refs = parse(listed, "the fetched copy");
            try (ProjectRuntime.Session own =
                    runtime.unbudgeted().projectSession(values, records.conf())) {
                if (held) {
                    discard(forge, runtime, place, recorded(place));
                }
                files.publish(record(files, project, place.name()), ".repositories-", listed);
                make(forge, own, place, port, copy, refs);
            }
        } finally {
            files.removeTree(scratch);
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
        keys.git(
                List.of("init", "-q", "--bare", "--", copy.toString()),
                Map.of(),
                runtime.limits().machines(LOCAL_GIT));
        final String name = address.repository();
        final String silent = "the central forge did not answer the fetch of " + name;
        final HostPrograms.Result fetched;
        try {
            fetched =
                    keys.run(
                            List.of(
                                    "-c",
                                    "transfer.fsckObjects=true",
                                    "-c",
                                    "gc.auto=0",
                                    "-c",
                                    "maintenance.auto=false",
                                    "--git-dir=" + copy,
                                    "fetch",
                                    "-q",
                                    "--no-tags",
                                    "--no-recurse-submodules",
                                    "--",
                                    address.ssh(),
                                    "+refs/heads/*:refs/heads/*",
                                    "+refs/tags/*:refs/tags/*"),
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

    /** Makes the repository and fills it, or removes what it made. */
    private void make(
            LocalForge forge,
            ProjectRuntime.Session own,
            Place place,
            String port,
            Path copy,
            Map<String, String> refs)
            throws IOException {
        try {
            forge.request(
                    "POST",
                    "/orgs/" + place.project() + "/repos",
                    ProjectRecords.object(
                            "name",
                            place.name(),
                            "private",
                            true,
                            "auto_init",
                            false,
                            "default_branch",
                            "main"),
                    201);
        } catch (LocalForge.Refusal ex) {
            if (ex.refusedByForge()) {
                // Nothing was made, so whatever stands under that name is not this landing's.
                forget(files, place.project(), place.name());
            } else {
                undo(own, place, refs, ex, false);
            }
            throw ex;
        }
        try {
            actions(forge, place, false);
            final Map<String, @Nullable Object> open = ProjectMigration.rule();
            open.put("enable_push", true);
            open.put("enable_push_whitelist", true);
            open.put("push_whitelist_usernames", List.of(PUSHER));
            forge.request("POST", place.route() + "/branch_protections", open, 201);
            if (!refs.isEmpty()) {
                push(own, place, port, copy);
            }
            settle(forge, place, refs, refs);
        } catch (RuntimeException | IOException ex) {
            undo(own, place, refs, ex, true);
            throw ex;
        }
        settled(place);
    }

    /** Ends a landing whose repository is whole: nothing but this says so. */
    private void settled(Place place) {
        try {
            final ProjectReadKeys.Manifest manifest = keys.manifest(place.project());
            final Map<String, @Nullable Object> item = manifest.find(place.name(), false);
            if (item != null && item.remove(ProjectReadKeys.TAKEN_OFF) != null) {
                keys.writeManifest(manifest);
            }
            forget(files, place.project(), place.name());
        } catch (RuntimeException | IOException ex) {
            throw left(place, ex, null);
        }
    }

    /** Pushes every branch and tag at once, with a token that ends with the push. */
    private void push(ProjectRuntime.Session own, Place place, String port, Path copy)
            throws IOException {
        final String tokenName = ProjectRuntime.tokenName("porelo-host-landing-push-");
        final HostPrograms.Result pushed;
        try (Closeable _ = () -> uninterrupted(() -> own.drop(PUSHER, Set.of(tokenName)))) {
            final char[] token =
                    runtime.token(place.account(), PUSHER, tokenName, "write:repository");
            try {
                pushed =
                        forgePort.held(
                                place.project(),
                                place.name(),
                                port,
                                "the migration",
                                address ->
                                        keys.run(
                                                List.of(
                                                        "--git-dir=" + copy,
                                                        "push",
                                                        "--quiet",
                                                        "--atomic",
                                                        "--",
                                                        address,
                                                        "refs/heads/*:refs/heads/*",
                                                        "refs/tags/*:refs/tags/*"),
                                                ProjectForgePort.credential(PUSHER, token),
                                                runtime.limits().services(TRANSFER)));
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
                            + ")");
        }
    }

    /**
     * Everything after the push: main closes before the refs are judged, and the repository is
     * armed before the rest opens.
     *
     * @param refs What the repository must hold.
     * @param landed What the landing brought.
     */
    private void settle(
            LocalForge forge, Place place, Map<String, String> refs, Map<String, String> landed)
            throws IOException {
        close(forge, place);
        if (!refs(runtime, place).equals(refs)) {
            throw new HostRefusal(
                    69, "the refs of " + place + " are not the ones fetched from central");
        }
        if (!arming.armed(place.project(), place.name())) {
            arming.arm(place.account(), place.project(), place.name(), landed.values());
        }
        ProjectMigration.settings(forge, place.route());
        runtime.settleForge(place.account());
        actions(forge, place, true);
    }

    /** Leaves main's rule as a migration with a token makes it, whatever rule stands. */
    private static void close(LocalForge forge, Place place) {
        final Map<String, @Nullable Object> closed = ProjectMigration.rule();
        final String rules = place.route() + "/branch_protections";
        if (forge.request("GET", rules + "/main", null, 200, 404) == null) {
            forge.request("POST", rules, closed, 201);
        } else {
            closed.remove("rule_name");
            closed.put("enable_push_whitelist", false);
            closed.put("push_whitelist_usernames", List.of());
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
            ProjectRuntime.Session own,
            Place place,
            Map<String, String> refs,
            Exception cause,
            boolean made)
            throws IOException {
        uninterrupted(
                () -> {
                    try {
                        if (discard(own.forge(), runtime.unbudgeted(), place, refs) || made) {
                            forget(files, place.project(), place.name());
                        }
                    } catch (RuntimeException | IOException failed) {
                        throw left(place, cause, failed);
                    }
                });
    }

    /**
     * Deletes an unfinished repository, which must hold nothing but what its record names.
     *
     * @return Whether there was one.
     */
    private boolean discard(
            LocalForge forge, ProjectRuntime reading, Place place, Map<String, String> recorded)
            throws IOException {
        if (forge.request("GET", place.route(), null, 200, 404) == null) {
            return false;
        }
        ownRefs(forge, place, refs(reading, place), recorded);
        forge.request("DELETE", place.route(), null, 204);
        if (forge.request("GET", place.route(), null, 200, 404) != null) {
            throw new HostRefusal(69, "the forge still holds " + place);
        }
        // A ledger armed for the deleted repository would hide the next one's history.
        ProjectArrivals.forget(files, reading, place.project(), place.name());
        return true;
    }

    /** Refuses a repository with somebody's work in it, once main and its Actions are closed. */
    private static void ownRefs(
            LocalForge forge,
            Place place,
            Map<String, String> present,
            Map<String, String> recorded) {
        if (recorded.entrySet().containsAll(present.entrySet())) {
            return;
        }
        final HostRefusal kept =
                new HostRefusal(
                        69,
                        place + " holds refs its unfinished migration did not bring; keeping it");
        try {
            actions(forge, place, false);
            close(forge, place);
        } catch (LocalForge.Refusal ex) {
            kept.addSuppressed(ex);
        }
        throw kept;
    }

    private static Map<String, String> refs(ProjectRuntime reading, Place place)
            throws IOException {
        final HostPrograms.Result listed =
                reading.refs(place.account(), place.project(), place.name());
        if (listed.exitCode() != 0) {
            throw new HostRefusal(69, "the local forge could not list the refs of " + place);
        }
        return parse(listed.output(), place.toString());
    }

    private Map<String, String> recorded(Place place) throws IOException {
        final Path record = record(files, place.project(), place.name());
        files.trusted(record, true);
        // Unbounded: a repository's refs are as many as central holds.
        return parse(Files.readString(record), record.toString());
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
