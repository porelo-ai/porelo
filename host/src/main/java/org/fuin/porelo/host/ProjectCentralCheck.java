package org.fuin.porelo.host;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;

/** Root's full-ref comparison with central before a project can be removed. */
final class ProjectCentralCheck {
    private final ProjectFiles files;

    /** Reading the forge account's token file. */
    private static final Duration TOKEN_READ = Duration.ofSeconds(10);

    private final ProjectRuntime runtime;

    private final FeatureLocks features;

    private final UnaryOperator<String> ownUser;

    private final UnaryOperator<String> centralUser;

    /** A token with the user name of its own forge's adapter: the two are never mixed. */
    private record Lent(String user, char[] token) {
        @Override
        public String toString() {
            return "a token sent as " + user;
        }
    }

    ProjectCentralCheck(ProjectFiles files, ProjectRuntime runtime) {
        this(
                files,
                runtime,
                FeatureLocks.system(),
                adapter -> new HostForgeAdapters(files, runtime.limits()).tokenUser(adapter),
                origin -> new HostForgeAdapters(files, runtime.limits()).tokenUserAt(origin));
    }

    /**
     * With the feature locks of a folder of its own and the adapters' answers, as a test lays them
     * out.
     *
     * @param ownUser Answers the user name of the adapter of this host's own forge, by its name.
     * @param centralUser Answers the user name of the central forge's adapter, by its origin.
     */
    ProjectCentralCheck(
            ProjectFiles files,
            ProjectRuntime runtime,
            FeatureLocks features,
            UnaryOperator<String> ownUser,
            UnaryOperator<String> centralUser) {
        this.files = files;
        this.runtime = runtime;
        this.features = features;
        this.ownUser = ownUser;
        this.centralUser = centralUser;
    }

    void check(
            List<String> arguments,
            Map<String, String> environment,
            InputStream input,
            PrintWriter err)
            throws IOException {
        if (!environment.getOrDefault("SUDO_USER", "").isEmpty()
                || !environment.getOrDefault("SUDO_UID", "").isEmpty()) {
            throw new HostRefusal(77, "--check runs only as root without sudo");
        }
        if (arguments.size() < 2) {
            throw new HostRefusal(64, "--check needs an organization and its repository names");
        }
        final String project = arguments.getFirst();
        if (!project.matches(ProjectRecords.PROJECT)) {
            throw new HostRefusal(64, "--check needs a valid project organization");
        }
        final var records = new ProjectRecords(files);
        final var values = records.values(records.conf(), 69);
        final String port = gitPort(records, values);
        if (Integer.parseInt(port) > 65535) {
            throw new HostRefusal(69, records.conf() + " names no valid git_port");
        }
        final String adapter =
                ProjectRecords.forgeAdapter(values.get("adapter"), records.conf().toString());
        final List<String> targets = arguments.subList(1, arguments.size());
        final var named = new HashSet<String>();
        for (String name : targets) {
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
                throw new HostRefusal(64, "'" + name + "' is not a repository name");
            }
            if (!named.add(name)) {
                throw new HostRefusal(64, "'" + name + "' is named twice");
            }
        }
        final String account =
                ProjectRecords.setting(
                        values, "account", ProjectRecords.ACCOUNT, records.conf(), 69);
        final Path ca = authority();
        final String localUser = ownUser.apply(adapter);
        final var passwd =
                runtime.run(
                        List.of(runtime.checked("/usr/bin/getent").toString(), "passwd", account),
                        new byte[0],
                        ProjectRuntime.SAFE_ENV,
                        Duration.ZERO);
        final String[] fields = passwd.output().strip().split(":", -1);
        if (passwd.exitCode() != 0
                || fields.length != 7
                || !fields[2].matches("[1-9][0-9]*")
                || !fields[5].startsWith("/")
                || fields[5].equals("/")) {
            throw new HostRefusal(
                    69, "the forge's account " + account + " has no unprivileged home");
        }
        final String tokenPath = fields[5] + "/.config/porelo-forge/api.token";
        final HostPrograms.Result read;
        try {
            read =
                    runtime.run(
                            List.of(
                                    runtime.checked("/usr/sbin/runuser").toString(),
                                    "-u",
                                    account,
                                    "--",
                                    runtime.checked("/usr/bin/env").toString(),
                                    "-C",
                                    "/",
                                    "HOME=" + fields[5],
                                    runtime.checked("/usr/bin/cat").toString(),
                                    "--",
                                    tokenPath),
                            new byte[0],
                            ProjectRuntime.SAFE_ENV,
                            runtime.limits().machines(TOKEN_READ));
        } catch (IOException ex) {
            throw new HostRefusal(66, tokenPath + " could not be read");
        }
        if (read.exitCode() != 0) {
            throw new HostRefusal(66, tokenPath + " could not be read");
        }
        final String local = read.output().replaceFirst("\\n+$", "");
        if (local.isEmpty()) {
            throw new HostRefusal(66, tokenPath + " is empty");
        }
        if (local.contains("\r") || local.contains("\n")) {
            throw new HostRefusal(69, "invalid local forge token");
        }
        err.print("Token for the central forge (not shown): ");
        err.flush();
        final char[] centralToken = centralToken(input);
        final char[] localToken = local.toCharArray();
        try {
            if (!(input == System.in && System.console() != null)) {
                err.println();
                err.flush();
            }
            if (centralToken.length == 0) {
                throw new HostRefusal(75, "no token was given");
            }
            final List<String> held;
            try (var forge = runtime.open(files.at("/run/porelo-forge/git.sock"), localToken)) {
                held = forge.repositories(project);
            } catch (LocalForge.Refusal ex) {
                throw new HostRefusal(
                        69,
                        java.util.Objects.requireNonNull(
                                ex.getMessage(), "Forge refusals have a safe diagnostic"));
            }
            final var keys = new ProjectReadKeys(files, runtime);
            final ProjectReadKeys.Manifest manifest = keys.manifest(project);
            final Map<String, String> urls = new HashMap<>();
            for (String name : targets) {
                if (!held.contains(name)) {
                    throw new HostRefusal(
                            69, name + ": the forge holds no such repository in " + project);
                }
                try {
                    urls.put(name, ProjectReadKeys.central(manifest, name));
                } catch (HostRefusal ex) {
                    if (ex.exitCode() != 69) {
                        throw ex;
                    }
                    throw new HostRefusal(
                            69,
                            "the project's read keys hold no confirmed central address for "
                                    + name);
                }
            }
            // Asked before the forge is held for a clone and before git gets a token.
            final Map<String, Lent> toCentral = new HashMap<>();
            for (String name : targets) {
                final String url =
                        java.util.Objects.requireNonNull(urls.get(name), "checked for each above");
                final String origin = ProjectAddress.parse(url).origin();
                keys.organizationOrigin(origin, project + "/" + name);
                toCentral.put(name, new Lent(centralUser.apply(origin), centralToken));
            }
            final Path scratch =
                    Files.createTempDirectory(
                            files.at("/tmp"),
                            "porelo-check-central-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            try {
                Files.setAttribute(
                        scratch, "unix:mode", 0700, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                for (String name : targets) {
                    final Path repo = scratch.resolve(name);
                    cloneHeld(records, port, project, name, repo, new Lent(localUser, localToken));
                    final List<String> localRefs = refs(name, repo, "local", "");
                    git(
                            name,
                            "central refs could not be read",
                            List.of(
                                    "-C",
                                    repo.toString(),
                                    "fetch",
                                    "--quiet",
                                    "--no-tags",
                                    urls.get(name),
                                    "+refs/*:refs/porelo-central/*"),
                            toCentral.get(name),
                            ca);
                    final List<String> centralRefs =
                            refs(name, repo, "central", "refs/porelo-central/");
                    if (!localRefs.isEmpty()) {
                        final var argv =
                                new ArrayList<>(
                                        List.of(
                                                "-C",
                                                repo.toString(),
                                                "rev-list",
                                                "--max-count=1"));
                        argv.addAll(localRefs);
                        argv.add("--not");
                        argv.addAll(centralRefs);
                        if (!git(
                                        name,
                                        "local and central commits could not be compared",
                                        argv,
                                        null,
                                        null)
                                .isBlank()) {
                            throw new HostRefusal(
                                    65, name + ": unpushed commits remain on the local forge");
                        }
                    }
                }
            } finally {
                files.removeTree(scratch);
            }
        } finally {
            Arrays.fill(centralToken, '\0');
            Arrays.fill(localToken, '\0');
        }
    }

    private static String gitPort(ProjectRecords records, Map<String, String> values) {
        return ProjectRecords.setting(values, "git_port", "[1-9][0-9]{0,4}", records.conf(), 69);
    }

    /**
     * Clones one repository from this host's forge with its token, the forge held for the clone
     * alone: while it is held no removal frees its port for another account to listen on.
     */
    private void cloneHeld(
            ProjectRecords records,
            String port,
            String project,
            String name,
            Path repo,
            Lent localToken)
            throws IOException {
        final AutoCloseable held = holdForge(name);
        try {
            // Hold first: a removal cannot replace the port between this reading and the clone.
            final String now;
            try {
                now = gitPort(records, records.values(records.conf(), 69));
            } catch (HostRefusal ex) {
                throw new HostRefusal(69, name + ": " + ex.getMessage());
            }
            if (!port.equals(now)) {
                throw new HostRefusal(
                        69,
                        name
                                + ": "
                                + records.conf()
                                + " names another git_port than when the check began");
            }
            git(
                    name,
                    "local refs could not be read",
                    List.of(
                            "clone",
                            "--quiet",
                            "--mirror",
                            "--",
                            "http://127.0.0.1:" + port + "/" + project + "/" + name + ".git",
                            repo.toString()),
                    localToken,
                    null);
        } finally {
            letGo(held);
        }
    }

    private AutoCloseable holdForge(String name) {
        final FeatureLocks.RequestOutcome outcome;
        try {
            outcome = features.forRequest(Features.FORGE);
        } catch (IOException ex) {
            throw new HostRefusal(
                    69,
                    name
                            + ": whether this host's forge is being taken out cannot be checked: "
                            + ex.getMessage());
        }
        return switch (outcome) {
            case FeatureLocks.ForRequest request -> request.lock();
            case FeatureLocks.BeingTakenOut _ ->
                    throw new HostRefusal(
                            69,
                            name
                                    + ": this host's forge is being taken out, so its token is sent"
                                    + " nowhere");
            case FeatureLocks.NotInstalled _ ->
                    throw new HostRefusal(
                            69,
                            name
                                    + ": "
                                    + features.lockFile(Features.FORGE)
                                    + " is missing, so this host's forge cannot be held; running"
                                    + " the installation again (up) makes it");
        };
    }

    private static void letGo(AutoCloseable held) {
        try {
            held.close();
        } catch (Exception ex) {
            // The descriptor is closed: the kernel let the lock go.
        }
    }

    private static char[] centralToken(InputStream input) throws IOException {
        if (input == System.in && System.console() != null) {
            final char[] value =
                    java.util.Objects.requireNonNull(System.console(), "Terminal was checked")
                            .readPassword();
            if (value == null) {
                throw new HostRefusal(75, "no token was given");
            }
            return value;
        }
        final byte[] bytes = new byte[4097];
        int size = 0;
        try {
            int next;
            while ((next = input.read()) != -1 && next != '\n') {
                if (size == 4096) {
                    throw new HostRefusal(64, "central forge token exceeds read limit");
                }
                bytes[size++] = (byte) next;
            }
            if (size == 0 && next != '\n') {
                throw new HostRefusal(75, "no token was given");
            }
            return new String(bytes, 0, size, StandardCharsets.UTF_8).toCharArray();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private Path authority() throws IOException {
        final Path conf = files.etc.resolve("forge/central-ca.conf");
        Path ca = files.at("/etc/ssl/certs/ca-certificates.crt");
        if (files.exists(conf)) {
            try {
                files.trusted(conf, false);
            } catch (HostRefusal ex) {
                throw new HostRefusal(66, conf + " is not a plain file only root can change");
            }
            final String content = files.text(conf, false).replaceFirst("\\n$", "");
            if (!content.matches("/[^\\s]+")) {
                throw new HostRefusal(65, conf + " names no single absolute CA path");
            }
            ca = Path.of(content);
        }
        try {
            ca =
                    org.fuin.porelo.wire.RootOwnedAuthority.resolve(
                            ca,
                            files.root,
                            files.owner,
                            path ->
                                    Files.readAttributes(
                                            path,
                                            "unix:uid,mode",
                                            java.nio.file.LinkOption.NOFOLLOW_LINKS));
            files.trusted(ca, false);
        } catch (HostRefusal | IOException | IllegalArgumentException ex) {
            throw new HostRefusal(
                    66, "the central forge's CA " + ca + " is not a file only root can change");
        }
        return ca;
    }

    private List<String> refs(String name, Path repo, String side, String prefix)
            throws IOException {
        final var arguments =
                new ArrayList<>(
                        List.of("-C", repo.toString(), "for-each-ref", "--format=%(objectname)"));
        if (!prefix.isEmpty()) {
            arguments.add(prefix);
        }
        final String text =
                git(name, side + " refs could not be enumerated", arguments, null, null);
        final List<String> refs = text.lines().toList();
        if (refs.stream().anyMatch(ref -> !ref.matches(ProjectRecords.COMMIT))) {
            throw new HostRefusal(69, name + ": " + side + " refs could not be enumerated");
        }
        return refs;
    }

    private String git(
            String name,
            String fault,
            List<String> arguments,
            @org.jspecify.annotations.Nullable Lent token,
            @org.jspecify.annotations.Nullable Path ca)
            throws IOException {
        final var env = new LinkedHashMap<>(ProjectRuntime.SAFE_ENV);
        env.putAll(
                Map.of(
                        "GIT_CONFIG_GLOBAL",
                        "/dev/null",
                        "GIT_CONFIG_NOSYSTEM",
                        "1",
                        "GIT_TERMINAL_PROMPT",
                        "0"));
        if (token != null) {
            final byte[] bytes =
                    (token.user() + ":" + new String(token.token()))
                            .getBytes(StandardCharsets.UTF_8);
            try {
                env.putAll(
                        Map.of(
                                "GIT_CONFIG_COUNT",
                                "2",
                                "GIT_CONFIG_KEY_0",
                                "http.extraHeader",
                                "GIT_CONFIG_VALUE_0",
                                "Authorization: Basic " + Base64.getEncoder().encodeToString(bytes),
                                "GIT_CONFIG_KEY_1",
                                "http.followRedirects",
                                "GIT_CONFIG_VALUE_1",
                                "false"));
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }
        if (ca != null) {
            env.put("GIT_SSL_CAINFO", ca.toString());
        }
        final var argv = new ArrayList<>(List.of(runtime.checked("/usr/bin/git").toString()));
        // The scratch repository is removed when the check ends; a maintenance run Git detaches
        // after a fetch
        // would still be writing into it while it is removed.
        argv.addAll(List.of("-c", "maintenance.auto=false", "-c", "gc.auto=0"));
        argv.addAll(arguments);
        final HostPrograms.Result result;
        try {
            result =
                    arguments.getFirst().equals("clone")
                            ? runtime.privateFiles(argv, new byte[0], env, Duration.ZERO)
                            : runtime.run(argv, new byte[0], env, Duration.ZERO);
        } catch (IOException ex) {
            throw new HostRefusal(69, name + ": " + fault);
        }
        if (result.exitCode() != 0) {
            throw new HostRefusal(69, name + ": " + fault);
        }
        return result.output();
    }
}
