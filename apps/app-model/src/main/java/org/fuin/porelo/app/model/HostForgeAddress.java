package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/**
 * Where a host reaches a project's repositories: on its own forge, whatever the file says, so that
 * a task's work never reaches a central address past the host's push judge and nobody refiles a
 * project that was filled before it came to a machine.
 *
 * <p>The host's follow takes a repository with a {@code central} onto its forge under the last part
 * of that address, in an organization named after the project. A row with none has no copy there,
 * and a task on it is refused.
 *
 * <p>Only a machine whose installation says it is a host follows an organization. Any other may run
 * a forge too, and no project is on it: there each project stays as its file says.
 */
public final class HostForgeAddress {

    /** A name on the host's forge: no leading dot or dash, so never {@code ..} or an option. */
    private static final String SEGMENT = "[A-Za-z0-9_][A-Za-z0-9._-]*";

    private final Path forgeConf;

    private final Path hostFiles;

    private final RootOwnedFile.Attributes attributes;

    /** Constructor for this machine. */
    public HostForgeAddress() {
        this(HostForgeSettings.FILE);
    }

    /**
     * Constructor for the host locations owned by this context.
     *
     * @param context The machine.
     */
    public HostForgeAddress(final AccountContext context) {
        this(
                context.paths().hostDirectory().resolve("forge.conf"),
                context.paths().hostDirectory().resolve("organization/projects"));
    }

    /**
     * Constructor.
     *
     * @param forgeConf Where the host names its forge's port.
     */
    HostForgeAddress(final Path forgeConf) {
        this(forgeConf, OrganizationProjects.HOST_FILES);
    }

    /**
     * Constructor.
     *
     * @param forgeConf Where the host names its forge's port.
     * @param hostFiles Where the host's files of its projects are.
     */
    HostForgeAddress(final Path forgeConf, final Path hostFiles) {
        this(forgeConf, hostFiles, HostCentral.ATTRIBUTES);
    }

    /**
     * Constructor, for a test whose files are its own account's.
     *
     * @param forgeConf Where the host names its forge's port, beside its installation's record.
     * @param hostFiles Where the host's files of its projects are.
     * @param attributes Who owns the installation's record.
     */
    HostForgeAddress(
            final Path forgeConf, final Path hostFiles, final RootOwnedFile.Attributes attributes) {
        this.forgeConf = forgeConf;
        this.hostFiles = hostFiles;
        this.attributes = attributes;
    }

    /**
     * Returns a project as this machine reaches it. Where the installation's kind does not read,
     * its rows are placed as on a host, so nothing goes to a central address past a push judge.
     *
     * @param project The project as its file says.
     * @return It, with each row that has a copy on the host's forge at that copy's address.
     */
    public Project placed(final Project project) {
        final String port = port(forgeConf);
        if (port == null || !mayBeHost()) {
            return project;
        }
        final List<Repository> rows = new ArrayList<>();
        for (final Repository row : project.repositories()) {
            final String address = address(project.name(), row.central(), port);
            rows.add(address == null ? row : row.reachedAt(address));
        }
        return project.withRepositories(rows);
    }

    /**
     * Says why a task may not work on a repository on this machine.
     *
     * @param project The project.
     * @param repository The repository's name, or {@code null}.
     * @param upstream The address named for this start, or {@code null}.
     * @return Why not, or {@code null} when it may.
     */
    public @Nullable String refusal(
            final Project project,
            final @Nullable String repository,
            final @Nullable String upstream) {
        final String port = port(forgeConf);
        if (port == null || repository == null) {
            return null;
        }
        try {
            if (!host()) {
                return null;
            }
        } catch (final MachineInstallation.Unread ex) {
            return "whether this machine is a host cannot be said: " + ex.getMessage();
        }
        final Repository row =
                project.repositories().stream()
                        .filter(each -> each.name().equals(repository))
                        .findFirst()
                        .orElse(null);
        if (row == null || row.made()) {
            // One made here stands in no forge: its sources are asked each by its own address.
            return null;
        }
        final String uncarried = uncarried(project, repository);
        if (uncarried != null) {
            return uncarried;
        }
        final String address = address(project.name(), row.central(), port);
        if (address == null) {
            return "repository '"
                    + repository
                    + "' names no central address, so this host has no copy of it and a task's work"
                    + " would go past its push judge. Add 'central:' to its row in project.yml";
        }
        if (upstream != null && !upstream.isBlank() && !upstream.strip().equals(address)) {
            return "on this host a task's work goes through its own forge, "
                    + address
                    + ", and --upstream names another address";
        }
        return null;
    }

    private boolean mayBeHost() {
        try {
            return host();
        } catch (final MachineInstallation.Unread ex) {
            return true;
        }
    }

    /** The installation's record lies beside the forge's file, which a forge on any machine has. */
    private boolean host() {
        return MachineInstallation.host(
                java.util.Objects.requireNonNull(
                        forgeConf.getParent(), "the forge's file lies in the host's directory"),
                attributes);
    }

    /**
     * Says why this host does not carry a repository of a project, as its file names them: work on
     * one it does not carry has no copy on its forge to go to.
     */
    private @Nullable String uncarried(final Project project, final String repository) {
        final OrganizationProjects.Placed host;
        try {
            host = OrganizationProjects.host(hostFiles, project.name());
        } catch (final IOException ex) {
            return "this host's file of project '"
                    + project.name()
                    + "' does not read, so it cannot say whether it carries '"
                    + repository
                    + "'";
        }
        if (host == null) {
            // No file this person may read: none written, or root took the read off a locked
            // member. Either way the forge keeps no copy of it for them.
            return "this host carries no project '"
                    + project.name()
                    + "' for you, so its forge keeps no copy of '"
                    + repository
                    + "'";
        }
        if (host.repositories().isEmpty() || host.repositories().contains(repository)) {
            return null;
        }
        return "this host does not carry repository '"
                + repository
                + "' of '"
                + project.name()
                + "'; it carries "
                + String.join(", ", host.repositories());
    }

    private static @Nullable String address(
            final String project, final @Nullable String central, final String port) {
        final String copy = copyOf(project, central);
        return copy == null ? null : "http://127.0.0.1:" + port + "/" + copy + ".git";
    }

    /**
     * Returns the copy a host's forge keeps of a repository, {@code <project>/<name>}: the name is
     * the last part of its central address (or of the address it was placed at, which ends the
     * same), as the host's follow names the copy it makes.
     *
     * @param project The project's name.
     * @param central The repository's central address, or {@code null}.
     * @return The copy, or {@code null} when the address names no usable repository.
     */
    public static @Nullable String copyOf(final String project, final @Nullable String central) {
        if (central == null) {
            return null;
        }
        final String stripped = central.strip().replaceAll("/+$", "").replaceAll("\\.git$", "");
        final String name =
                stripped.substring(
                        Math.max(stripped.lastIndexOf('/'), stripped.lastIndexOf(':')) + 1);
        return name.matches(SEGMENT) ? project + "/" + name : null;
    }

    /**
     * Reads the forge's git port.
     *
     * @param forgeConf The host's file.
     * @return It, or {@code null} on a machine without a forge.
     */
    static @Nullable String port(final Path forgeConf) {
        final List<String> lines;
        try {
            lines = Files.readAllLines(forgeConf);
        } catch (IOException ex) {
            return null;
        }
        for (final String line : lines) {
            if (line.startsWith("git_port=")) {
                final String value = line.substring("git_port=".length()).strip();
                return value.matches("[1-9][0-9]{0,4}") ? value : null;
            }
        }
        return null;
    }
}
