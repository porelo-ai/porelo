package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.FollowCredential;
import org.fuin.porelo.app.model.MachineInstallation;
import org.fuin.porelo.core.net.GitCertificates;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/**
 * What this machine reaches repositories with, as it stands at one moment: two equal stamps say
 * that nothing here changed between them.
 *
 * <p>A file counts by its size, its times of change and which file it is, never by what is in it. A
 * file that is not there counts too, so that one made later is a change. Where one of them cannot
 * be looked at, or a setting of git's names a file this does not know, there is no stamp, and
 * nothing is taken for unchanged.
 */
public final class AccessStamp {

    /** The most of a git configuration read; a longer one gives no stamp. */
    private static final int MOST_OF_A_CONFIGURATION = 256 * 1024;

    /**
     * The sections of a git configuration that send git to another address or to a file or a
     * program of its own, whose change no stamp shows.
     */
    private static final Pattern ELSEWHERE =
            Pattern.compile(
                    "\\[\\s*(include|includeif|http|url|remote)\\b", Pattern.CASE_INSENSITIVE);

    /** The variables that name git or curl a configuration, a key, authorities or a repository. */
    private static final Pattern VARIABLES =
            Pattern.compile(
                    "GIT_(CONFIG|SSL|DIR|COMMON_DIR|PROXY|EXEC_PATH).*|NETRC|CURL_HOME"
                            + "|SSL_CERT_(FILE|DIR)");

    private final String scope;

    private final List<String> inputs;

    private AccessStamp(final String scope, final List<String> inputs) {
        this.scope = scope;
        this.inputs = List.copyOf(inputs);
    }

    /**
     * What the stamp looks at.
     *
     * @param paths Where the account's and the host's files lie.
     * @param knownHosts The confirmed host keys.
     * @param organization The organization's settings.
     * @param systemConfiguration Git's configuration of the whole machine.
     * @param hostVault Whether the account's vault is a share of a host's.
     * @param open Whether the vault is open, asked without moving anything in it.
     * @param agent The ssh agent named now, or {@code null}.
     * @param variables The variables git is given.
     */
    public record Parts(
            PoreloPaths paths,
            Path knownHosts,
            Path organization,
            Path systemConfiguration,
            BooleanSupplier hostVault,
            BooleanSupplier open,
            Supplier<@Nullable String> agent,
            Supplier<Map<String, String>> variables) {

        /**
         * Returns a machine's parts.
         *
         * @param context The machine.
         * @return Them.
         */
        public static Parts of(final PoreloContext context) {
            final Path vault = context.paths().vault().vaultFile();
            return new Parts(
                    context.paths(),
                    FollowCredential.knownHostsFile(context),
                    OrganizationForge.file(context),
                    AccountPaths.packaged(Path.of("/etc/gitconfig")),
                    () -> new VaultFile(vault).isHostVault(),
                    () -> context.openerWithoutMoving().isPresent(),
                    () -> context.environment().apply("SSH_AUTH_SOCK"),
                    System::getenv);
        }
    }

    /**
     * Takes it.
     *
     * @param parts What it looks at.
     * @param project The project's name.
     * @param projectFile The project's file.
     * @return It, or {@code null} where it cannot be told whether anything changes.
     */
    public static @Nullable AccessStamp of(
            final Parts parts, final String project, final Path projectFile) {
        if (parts.variables().get().entrySet().stream().anyMatch(AccessStamp::leadsElsewhere)) {
            return null;
        }
        final Path home = parts.paths().xdg().home();
        try {
            // What opens a host's vault is on another machine, where no change of it is seen.
            if (parts.hostVault().getAsBoolean()) {
                return null;
            }
            final List<String> inputs = new ArrayList<>();
            for (final Path file : files(parts, project, projectFile)) {
                inputs.add(file(file));
            }
            for (final Path configuration :
                    List.of(
                            home.resolve(".gitconfig"),
                            parts.paths().xdg().config().resolveSibling("git").resolve("config"),
                            parts.systemConfiguration())) {
                inputs.add(file(configuration));
                if (leadsElsewhere(configuration)) {
                    return null;
                }
            }
            for (final Path root : parts.paths().adapterRoots()) {
                adapters(root, inputs);
            }
            inputs.add("open " + parts.open().getAsBoolean());
            inputs.add("agent " + parts.agent().get());
            return new AccessStamp(home + "\n" + project, inputs);
        } catch (final IOException | org.fuin.porelo.vault.VaultException ex) {
            return null;
        }
    }

    private static List<Path> files(
            final Parts parts, final String project, final Path projectFile) {
        final PoreloPaths paths = parts.paths();
        final Path host = paths.hostDirectory();
        final List<Path> files = new ArrayList<>();
        files.add(paths.vault().vaultFile());
        files.add(paths.vault().credentialRegistry());
        files.add(parts.knownHosts());
        files.add(paths.projects().subtreeSources());
        files.add(projectFile);
        files.add(paths.projects().organizationProjects().resolve(project + ".json"));
        files.add(host.resolve("organization/projects").resolve(project + ".json"));
        files.add(parts.organization());
        files.add(host.resolve("forge.conf"));
        files.add(host.resolve(MachineInstallation.HOST_FILE));
        files.add(paths.caCertificates());
        files.addAll(GitCertificates.SYSTEM_BUNDLES);
        // curl sends what stands here to a host nothing is lent for.
        files.add(paths.xdg().home().resolve(".netrc"));
        return files;
    }

    /** Each installed adapter's own file, and the directory, which one added or removed changes. */
    private static void adapters(final Path root, final List<String> inputs) throws IOException {
        inputs.add(file(root));
        if (!Files.isDirectory(root)) {
            return;
        }
        final List<Path> installed;
        try (Stream<Path> each = Files.list(root)) {
            installed = each.sorted().toList();
        } catch (final java.io.UncheckedIOException ex) {
            throw new IOException(ex);
        }
        for (final Path adapter : installed) {
            inputs.add(file(adapter));
            if (Files.isDirectory(adapter)) {
                inputs.add(file(adapter.resolve(AdapterDirectory.EXECUTABLE)));
            }
        }
    }

    /** One file as it is, a link as what it leads to. */
    private static String file(final Path file) throws IOException {
        final Map<String, Object> now;
        try {
            now = Files.readAttributes(file, "unix:dev,ino,size,mode,lastModifiedTime,ctime");
        } catch (final NoSuchFileException ex) {
            return file + " none";
        }
        return file
                + " "
                + now.get("dev")
                + " "
                + now.get("ino")
                + " "
                + now.get("size")
                + " "
                + now.get("mode")
                + " "
                + now.get("lastModifiedTime")
                + " "
                + now.get("ctime");
    }

    /** Whether a variable does; one that only takes a configuration away from git does not. */
    private static boolean leadsElsewhere(final Map.Entry<String, String> variable) {
        final String name = variable.getKey();
        return VARIABLES.matcher(name).matches()
                && !name.equals("GIT_CONFIG_NOSYSTEM")
                && !(name.equals("GIT_CONFIG_GLOBAL") && variable.getValue().equals("/dev/null"));
    }

    private static boolean leadsElsewhere(final Path configuration) throws IOException {
        if (!Files.exists(configuration)) {
            return false;
        }
        try (java.io.InputStream in = Files.newInputStream(configuration)) {
            final byte[] bytes = in.readNBytes(MOST_OF_A_CONFIGURATION + 1);
            return bytes.length > MOST_OF_A_CONFIGURATION
                    || ELSEWHERE.matcher(new String(bytes, StandardCharsets.UTF_8)).find();
        }
    }

    /**
     * Tells whether another stamp is of the same account and project.
     *
     * @param other The other.
     * @return Whether it is.
     */
    boolean sameScope(final AccessStamp other) {
        return scope.equals(other.scope);
    }

    @Override
    public boolean equals(final @Nullable Object other) {
        return other instanceof AccessStamp stamp
                && scope.equals(stamp.scope)
                && inputs.equals(stamp.inputs);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(scope, inputs);
    }

    /** Never the files, whose names tell a project's. */
    @Override
    public String toString() {
        return "AccessStamp";
    }
}
