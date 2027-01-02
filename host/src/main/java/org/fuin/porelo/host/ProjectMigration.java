package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.DeployKey;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/** Migration and taking a repository off preserve deploy-key recovery information. */
final class ProjectMigration {
    private final ProjectFiles files;

    /** ssh-keygen making or recovering a project's read key. */
    private static final Duration KEYGEN = Duration.ofSeconds(30);

    private final ProjectRuntime runtime;
    private final ProjectReadKeys keys;
    private final Central central;
    private final ProjectLanding landing;
    private final ProjectClosing closing;

    @FunctionalInterface
    interface Central {
        CentralForge open(String origin, char[] token);
    }

    ProjectMigration(
            ProjectFiles files,
            ProjectRuntime runtime,
            Central central,
            ProjectLanding.Arming arming) {
        this.files = files;
        this.runtime = runtime;
        this.keys = new ProjectReadKeys(files, runtime);
        this.central = central;
        this.landing = new ProjectLanding(files, runtime, arming);
        this.closing = new ProjectClosing(files, runtime);
    }

    /**
     * Migrates a repository with central's token, or lands one whose read key the host carries when
     * the request's token is null.
     */
    void migrate(LocalForge forge, String project, String supplied) throws IOException {
        final Object parsed =
                ProjectRecords.json(
                        supplied, "migration requires a JSON request on standard input", 64);
        if (!(parsed instanceof Map<?, ?> request)
                || !request.keySet().equals(Set.of("address", "token"))
                || !(request.get("address") instanceof String source)
                || request.get("token") != null
                        && (!(request.get("token") instanceof String given)
                                || !given.matches("[!-~]{1,4096}"))) {
            throw new HostRefusal(
                    64,
                    "migration requires an address and one printable token or null on standard input");
        }
        if (!(request.get("token") instanceof String secret)) {
            final ProjectAddress address = ProjectAddress.parse(source);
            openLeft(project, address);
            landing.land(forge, project, address);
            return;
        }
        final char[] token = secret.toCharArray();
        try {
            final ProjectAddress address = ProjectAddress.parse(source);
            keys.organizationOrigin(address.origin(), "migration");
            openLeft(project, address);
            final ProjectReadKeys.Manifest manifest = keys.manifest(project);
            files.directory(files.etc.resolve("organization/read"), true, false);
            for (Path path :
                    List.of(ProjectFiles.parent(manifest.directory()), manifest.directory())) {
                files.mkdir(path, 0700);
            }
            Map<String, @Nullable Object> item = manifest.find(address.repository(), false);
            final String route = "/repos/" + project + "/" + address.repository();
            final boolean held = forge.request("GET", route, null, 200, 404) != null;
            // Only an entry confirmed by an earlier migration says that a repository held here
            // came from central; the one this call writes would say it of any, and a marked one
            // speaks of a repository that was not brought here.
            if (held
                    && (item == null
                            || ProjectReadKeys.id(item) <= 0
                            || item.containsKey(ProjectReadKeys.TAKEN_OFF)
                                    && !ProjectLanding.unfinished(
                                            files, project, address.repository()))) {
                throw new HostRefusal(
                        69, "the local forge has no migration from the project's central address");
            }
            if (item == null) {
                item =
                        ProjectRecords.object(
                                "name", address.repository(), "address", source, "key_id", 0L);
                manifest.entries().add(item);
                keys.writeManifest(manifest);
            } else if (!ProjectAddress.parse(ProjectReadKeys.address(item))
                    .https()
                    .equals(address.https())) {
                throw new HostRefusal(
                        65,
                        "the project's recorded central address differs; keeping the existing repository");
            }
            final String publicKey = publicKey(manifest.directory(), address.repository());
            final String user;
            try (CentralForge api = central.open(address.origin(), token)) {
                // Before a key is written: an adapter that names no user ends the act unbegun.
                user = api.tokenUser();
                if (ProjectReadKeys.id(item) > 0
                        && !carriedKeyStands(api, address, publicKey, item)) {
                    item.put("key_id", 0L);
                }
                if (ProjectReadKeys.id(item) == 0) {
                    deployKey(api, project, address, publicKey, item, manifest);
                }
            } catch (ForgeAdminRefused | BuildReaderException | FunctionNotSupported ex) {
                throw CentralForge.refusal(ex);
            }
            if (held && ProjectLanding.unfinished(files, project, address.repository())) {
                // The key is confirmed now; what the landing left is its own to finish or remove.
                landing.land(forge, project, address);
                return;
            }
            if (!held) {
                ProjectArrivals.forget(files, runtime, project, address.repository());
                ProjectLanding.forget(files, project, address.repository());
                forge.request(
                        "POST",
                        "/repos/migrate",
                        ProjectRecords.object(
                                "clone_addr",
                                address.https(),
                                "repo_name",
                                address.repository(),
                                "repo_owner",
                                project,
                                "service",
                                "git",
                                "mirror",
                                false,
                                "private",
                                true,
                                "auth_username",
                                user,
                                "auth_password",
                                secret),
                        201);
                if (item.remove(ProjectReadKeys.TAKEN_OFF) != null) {
                    keys.writeManifest(manifest);
                }
            }
            arrange(forge, route);
        } finally {
            Arrays.fill(token, '\0');
        }
    }

    /**
     * Opens what a killed run left closed, since the forge changes nothing in a closed repository.
     * One whose landing did not end stays closed for that landing to finish or remove.
     */
    private void openLeft(String project, ProjectAddress address) throws IOException {
        if (!ProjectLanding.unfinished(files, project, address.repository())) {
            closing.openLeft(project);
        }
    }

    /** Leaves a repository held here with the project's merge settings and a rule for main. */
    static void arrange(LocalForge forge, String route) {
        settings(forge, route);
        if (forge.request("GET", route + "/branch_protections/main", null, 200, 404) == null) {
            forge.request("POST", route + "/branch_protections", rule(), 201);
        }
    }

    static void settings(LocalForge forge, String route) {
        forge.request(
                "PATCH",
                route,
                ProjectRecords.object(
                        "allow_fast_forward_only_merge",
                        true,
                        "default_merge_style",
                        "fast-forward-only",
                        "allow_merge_commits",
                        false,
                        "allow_rebase",
                        false,
                        "allow_rebase_explicit",
                        false,
                        "allow_squash_merge",
                        false,
                        "allow_manual_merge",
                        false),
                200);
    }

    /** Main's rule of a migrated repository: no push, and a merge one member approved. */
    static Map<String, @Nullable Object> rule() {
        return ProjectRecords.object(
                "rule_name",
                "main",
                "enable_push",
                false,
                "required_approvals",
                1L,
                "dismiss_stale_approvals",
                true,
                "enable_approvals_whitelist",
                true,
                "approvals_whitelist_teams",
                List.of("Owners", "developers"),
                "enable_merge_whitelist",
                true,
                "merge_whitelist_teams",
                List.of("Owners", "developers"),
                "enable_status_check",
                false,
                "apply_to_admins",
                true);
    }

    private String publicKey(Path directory, String name) throws IOException {
        final Path key = directory.resolve(ProjectReadKeys.lower(name));
        if (!files.exists(key)) {
            final HostPrograms.Result made =
                    runtime.run(
                            List.of(
                                    "/usr/bin/ssh-keygen",
                                    "-q",
                                    "-t",
                                    "ed25519",
                                    "-N",
                                    "",
                                    "-C",
                                    "",
                                    "-f",
                                    key.toString()),
                            new byte[0],
                            ProjectRuntime.SAFE_ENV,
                            runtime.limits().machines(KEYGEN));
            if (made.exitCode() != 0) {
                throw new HostRefusal(69, "the project's read key could not be made");
            }
            // ssh-keygen inherits the caller's umask; normalize both halves before any read.
            ProjectFiles.write(
                    key,
                    () -> {
                        java.nio.file.Files.setAttribute(key, "unix:mode", 0600);
                        java.nio.file.Files.setAttribute(Path.of(key + ".pub"), "unix:mode", 0600);
                    });
        }
        files.trusted(key, true);
        final Path publicPath = Path.of(key + ".pub");
        if (!files.exists(publicPath)) {
            final HostPrograms.Result recovered =
                    runtime.run(
                            List.of("/usr/bin/ssh-keygen", "-y", "-P", "", "-f", key.toString()),
                            new byte[0],
                            ProjectRuntime.SAFE_ENV,
                            runtime.limits().machines(KEYGEN));
            if (recovered.exitCode() != 0) {
                throw new HostRefusal(69, "the project's public read key could not be recovered");
            }
            final String publicKey =
                    ProjectRecords.signingKey(recovered.output().strip(), "signing key", 65);
            files.publish(publicPath, ".repositories-", publicKey + "\n");
        }
        return ProjectRecords.signingKey(files.text(publicPath, false).strip(), "signing key", 65);
    }

    /** A complete adapter list is the sole source of deploy-key identity. */
    private static boolean carriedKeyStands(
            CentralForge api,
            ProjectAddress address,
            String publicKey,
            Map<String, @Nullable Object> item) {
        final String keyId = Long.toString(ProjectReadKeys.id(item));
        for (DeployKey held : api.list(address)) {
            if (held.id().equals(keyId)) {
                if (!held.readOnly() || !publicKey.equals(held.key())) {
                    throw new HostRefusal(
                            69, "the central forge confirmed no matching read-only deploy key");
                }
                return true;
            }
        }
        return false;
    }

    private String title(String project) throws IOException {
        final ProjectRecords records = new ProjectRecords(files);
        final String host =
                ProjectRecords.setting(
                        records.values(records.conf(), 69),
                        "host",
                        "[a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?",
                        records.conf(),
                        69);
        return "porelo host " + host + " project " + project;
    }

    private static void ownReadKey(DeployKey held, String title) {
        if (!held.readOnly() || !title.equals(held.title())) {
            throw new HostRefusal(
                    65,
                    "the central forge holds a key with write access or under another title; keeping it");
        }
    }

    private void deployKey(
            CentralForge api,
            String project,
            ProjectAddress address,
            String publicKey,
            Map<String, @Nullable Object> item,
            ProjectReadKeys.Manifest manifest)
            throws IOException {
        final String title = title(project);
        final List<DeployKey> listed = api.list(address);
        final List<DeployKey> existing =
                listed.stream().filter(key -> publicKey.equals(key.key())).toList();
        final List<DeployKey> stale =
                listed.stream()
                        .filter(key -> title.equals(key.title()) && !publicKey.equals(key.key()))
                        .toList();
        // Validate the whole snapshot before deleting even the first stale key.
        for (DeployKey held : listed) {
            if (title.equals(held.title()) && !held.readOnly()) {
                throw new HostRefusal(
                        publicKey.equals(held.key()) ? 69 : 65,
                        publicKey.equals(held.key())
                                ? "the central forge confirmed no matching read-only deploy key"
                                : "the central forge holds a key with write access under this host's title; keeping it");
            }
        }
        for (DeployKey held : stale) {
            ownReadKey(held, title);
            remove(api, address, held, false, project + "/" + address.repository());
        }
        final DeployKey made;
        if (existing.size() == 1) {
            made = existing.getFirst();
        } else if (existing.isEmpty()) {
            @Nullable String id = null;
            try {
                final DeployKeyAdded added = api.add(address, title, publicKey);
                id = added.id();
            } catch (ForgeAdminRefused refused) {
                if (refused.reason() != ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN)
                    throw refused;
            }
            // A cut-off add is never resent; one list settles it, or the outcome stays unknown.
            final @Nullable String expected = id;
            final List<DeployKey> matching =
                    api.settle(address).stream()
                            .filter(
                                    key ->
                                            publicKey.equals(key.key())
                                                    && title.equals(key.title())
                                                    && key.readOnly()
                                                    && (expected == null
                                                            || expected.equals(key.id())))
                            .toList();
            if (matching.size() != 1) {
                if (id == null)
                    throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                throw new HostRefusal(
                        69, "the central forge confirmed no matching read-only deploy key");
            }
            made = matching.getFirst();
        } else {
            throw new HostRefusal(
                    69, "the central forge confirmed no matching read-only deploy key");
        }
        if (!made.readOnly() || !publicKey.equals(made.key())) {
            throw new HostRefusal(
                    69, "the central forge confirmed no matching read-only deploy key");
        }
        final long id;
        try {
            id = Long.parseLong(made.id());
        } catch (NumberFormatException ex) {
            throw new HostRefusal(
                    69, "the central forge confirmed no matching read-only deploy key");
        }
        item.put("key_id", id);
        item.put("title", made.title());
        keys.writeManifest(manifest);
    }

    private static void remove(
            CentralForge api,
            ProjectAddress address,
            DeployKey held,
            boolean confirm,
            String name) {
        boolean unknown = false;
        try {
            api.remove(address, held.id());
        } catch (ForgeAdminRefused refused) {
            if (refused.reason() != ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN) throw refused;
            unknown = true;
        }
        if (confirm || unknown) {
            final boolean remains =
                    api.settle(address).stream().anyMatch(key -> held.id().equals(key.id()));
            if (remains) {
                if (unknown)
                    throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
                throw new HostRefusal(69, "the central forge still holds the read key of " + name);
            }
        }
    }

    Map<String, @Nullable Object> takeOff(
            LocalForge forge, String account, String project, String supplied) throws IOException {
        final Object parsed =
                ProjectRecords.json(
                        supplied,
                        "taking a repository off requires a JSON request on standard input",
                        64);
        if (!(parsed instanceof Map<?, ?> request)
                || !request.keySet().equals(Set.of("repository", "token"))
                || !(request.get("repository") instanceof String name)
                || !name.matches(ProjectRecords.REPOSITORY)
                || request.get("token") != null
                        && (!(request.get("token") instanceof String secret)
                                || !secret.matches("[!-~]{1,4096}"))) {
            throw new HostRefusal(
                    64,
                    "taking a repository off requires a repository's name and one printable token or null");
        }
        try {
            return takeOff(forge, account, project, name, request);
        } catch (RuntimeException | IOException ex) {
            closing.openAfter(project, ex);
            throw ex;
        }
    }

    private Map<String, @Nullable Object> takeOff(
            LocalForge forge, String account, String project, String name, Map<?, ?> request)
            throws IOException {
        final ProjectReadKeys.Manifest manifest = keys.manifest(project);
        final Map<String, @Nullable Object> item = manifest.find(name, true);
        if (item != null) {
            keys.paths(project);
        }
        final Object found = forge.request("GET", "/repos/" + project + "/" + name, null, 200, 404);
        if (found != null
                && (!(found instanceof Map<?, ?> local)
                        || !(local.get("name") instanceof String actual)
                        || !actual.equalsIgnoreCase(name))) {
            throw new HostRefusal(
                    69, "the forge answered another repository for " + project + "/" + name);
        }
        final Map<String, @Nullable Object> row = new java.util.LinkedHashMap<>();
        if (found instanceof Map<?, ?> local) {
            local.forEach((key, value) -> row.put((String) key, value));
            row.put("name", item == null ? local.get("name") : ProjectReadKeys.name(item));
            // Looked at while it is open too, so that one with work of its own, which every follow
            // asks for again, never refuses its members' pushes.
            keys.check(account, project, List.of(row));
        }
        final Path arrivals =
                files.at(
                        "/var/lib/porelo-host/arrivals/"
                                + project
                                + "/"
                                + ProjectReadKeys.lower(name)
                                + ".jsonl");
        if (files.exists(arrivals)) {
            files.trusted(arrivals, true);
        }
        if (found != null) {
            closing.close(forge, account, project, name);
            keys.check(account, project, List.of(row));
        }
        final List<Map<String, @Nullable Object>> left = new ArrayList<>();
        if (item != null && ProjectReadKeys.id(item) > 0) {
            boolean removed = false;
            final String recordedTitle =
                    (String) item.getOrDefault("title", "porelo-host-" + project);
            if (request.get("token") != null) {
                final ProjectAddress address = ProjectAddress.parse(ProjectReadKeys.address(item));
                keys.organizationOrigin(address.origin(), "taking off");
                final char[] token = ((String) request.get("token")).toCharArray();
                try (CentralForge api = central.open(address.origin(), token)) {
                    final String id = Long.toString(ProjectReadKeys.id(item));
                    for (DeployKey held : api.list(address)) {
                        if (id.equals(held.id())) {
                            ownReadKey(held, recordedTitle);
                            remove(api, address, held, true, project + "/" + name);
                            removed = true;
                            break;
                        }
                    }
                } catch (ForgeAdminRefused | BuildReaderException | FunctionNotSupported ex) {
                    throw CentralForge.refusal(ex);
                } finally {
                    Arrays.fill(token, '\0');
                }
            }
            if (!removed) {
                left.add(
                        ProjectRecords.object(
                                "address", ProjectReadKeys.address(item), "title", recordedTitle));
            }
        }
        if (found instanceof Map<?, ?> local) {
            forge.request("DELETE", "/repos/" + project + "/" + local.get("name"), null, 204);
            if (forge.request("GET", "/repos/" + project + "/" + name, null, 200, 404) != null) {
                throw new HostRefusal(
                        69,
                        "the forge still holds " + project + "/" + name + "; keeping its read key");
            }
        }
        // Marked only now that the repository is gone: a take-off that failed before is run again.
        if (item != null && !left.isEmpty() && item.put(ProjectReadKeys.TAKEN_OFF, true) == null) {
            keys.writeManifest(manifest);
        }
        ProjectClosing.forget(files, project, name);
        ProjectLanding.forget(files, project, name);
        ProjectArrivals.forget(files, runtime, project, name);
        if (item != null && left.isEmpty()) {
            for (String suffix : List.of(".pub", "")) {
                files.delete(
                        manifest.directory()
                                .resolve(
                                        ProjectReadKeys.lower(ProjectReadKeys.name(item))
                                                + suffix));
            }
            manifest.entries().remove(item);
            keys.writeManifest(manifest);
        }
        final Map<String, @Nullable Object> answer =
                ProjectRecords.object("project", project, "repository", name, "removed", true);
        if (!left.isEmpty()) {
            answer.put("left_at_central", left);
        }
        return answer;
    }
}
